package in.tomato.live.tracking;

import in.tomato.live.eta.EtaService;
import in.tomato.live.eta.RoutePlanner;
import in.tomato.live.order.OrderStatus;
import in.tomato.live.rider.Coordinates;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class TrackingService {
    private final JdbcTemplate jdbc;
    private final EtaService eta;
    private final DelayService delays;
    private final RoutePlanner routes;

    private static final String SELECT = """
            SELECT o.id, o.customer_id, o.status, o.delivery_latitude, o.delivery_longitude,
                   o.expected_delivery_at, o.unmatched_since, a.pickup_latitude, a.pickup_longitude,
                   p.order_id IS NOT NULL AS paid, f.rider_id, f.accepted_at, r.latitude, r.longitude,
                   r.last_seen_at, r.online, f.batch_partner_order_id, current_state.changed_at, prep.changed_at AS prep_time,
                   ready.changed_at AS ready_time,
                   (SELECT min(x.expires_at) FROM delivery_offers x
                       WHERE x.order_id = o.id AND x.state = 'EXPIRED') AS expired,
                   EXISTS(SELECT 1 FROM delivery_offers x
                       WHERE x.order_id = o.id AND x.state = 'PENDING') AS pending
            FROM orders o JOIN user_accounts a ON a.id = o.restaurant_id
            LEFT JOIN payment_events p ON p.order_id = o.id
            LEFT JOIN delivery_offers f ON f.order_id = o.id AND f.state = 'ACCEPTED'
            LEFT JOIN rider_profiles r ON r.id = f.rider_id
            LEFT JOIN order_status_history current_state ON current_state.order_id = o.id AND current_state.status = o.status
            LEFT JOIN order_status_history prep ON prep.order_id = o.id AND prep.status = 'ACCEPTED'
            LEFT JOIN order_status_history ready ON ready.order_id = o.id AND ready.status = 'READY'
            """;

    private static final RowMapper<OrderFacts> ROW = (rs, n) -> new OrderFacts(
            rs.getObject("id", UUID.class), rs.getObject("customer_id", UUID.class),
            OrderStatus.valueOf(rs.getString("status")), rs.getBoolean("paid"),
            point(rs, "pickup_"), point(rs, "delivery_"), rs.getObject("rider_id", UUID.class),
            point(rs, ""), instant(rs, "last_seen_at"), rs.getBoolean("online"), instant(rs, "changed_at"),
            instant(rs, "prep_time"), instant(rs, "ready_time"), instant(rs, "accepted_at"),
            instant(rs, "expected_delivery_at"), instant(rs, "unmatched_since"), instant(rs, "expired"),
            rs.getBoolean("pending"), rs.getObject("batch_partner_order_id", UUID.class));

    private static Coordinates point(ResultSet rs, String prefix) throws SQLException {
        var lat = rs.getObject(prefix + "latitude", Double.class);
        var lng = rs.getObject(prefix + "longitude", Double.class);
        return lat == null || lng == null ? null : new Coordinates(lat, lng);
    }

    private static Instant instant(ResultSet rs, String name) throws SQLException {
        Timestamp value = rs.getTimestamp(name);
        return value == null ? null : value.toInstant();
    }

    public OrderFacts facts(UUID order) {
        return jdbc.query(SELECT + " WHERE o.id = ?", ROW, order).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
    }

    public List<OrderFacts> activeFor(UUID rider) {
        return jdbc.query(SELECT + " WHERE f.rider_id = ?", ROW, rider);
    }

    public List<UUID> activeIds(UUID rider) {
        return jdbc.query("SELECT order_id FROM delivery_offers WHERE rider_id = ? AND state = 'ACCEPTED'",
                (rs, n) -> rs.getObject(1, UUID.class), rider);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TrackingSnapshot owned(UUID order, UUID customer) {
        var facts = facts(order);
        if (!facts.customer().equals(customer)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This order belongs to another customer");
        }
        return snapshot(facts);
    }

    TrackingSnapshot snapshot(OrderFacts facts) {
        Instant now = Instant.now();
        var estimate = eta.estimate(facts.journey(now), now);
        boolean stale = facts.stale(now);
        if (facts.rider() != null && !stale) {
            var companion = activeFor(facts.rider()).stream()
                    .filter(other -> other.id().equals(facts.batchPartner()) || facts.id().equals(other.batchPartner()))
                    .findFirst();
            if (companion.isPresent()) {
                estimate = routes.pairedEta(facts.position(), facts, companion.get(), now).orElse(estimate);
            }
        }
        return new TrackingSnapshot(facts.id(), facts.status(), facts.paid(), facts.rider(),
                stale ? null : facts.position(), facts.seen(), estimate.distanceKm(), estimate.minutes(),
                estimate.basis(), stale, delays.classify(facts, now), now);
    }

    // Called under the order lock. Movement must never push an original deadline forward.
    public void captureDeadline(UUID id) {
        var order = facts(id);
        if (order.deadline() != null) return;
        Instant now = Instant.now();
        var estimate = eta.estimate(order.journey(now), now);
        if (estimate.minutes() != null) {
            jdbc.update("UPDATE orders SET expected_delivery_at = ? WHERE id = ? AND expected_delivery_at IS NULL",
                    Timestamp.from(now.plusSeconds(estimate.minutes() * 60L)), id);
        }
    }

    public Map<DelayService.Reason, Long> delayCounts() {
        Instant now = Instant.now();
        try (var rows = jdbc.queryForStream(SELECT + " WHERE o.status NOT IN ('DELIVERED','CANCELLED')", ROW)) {
            return rows.collect(Collectors.groupingBy(o -> delays.classify(o, now).reason(), Collectors.counting()));
        }
    }
}
