package in.tomato.live.dispatch;

import in.tomato.live.eta.RoutePlanner;
import in.tomato.live.rider.Coordinates;
import in.tomato.live.tracking.OrderFacts;
import in.tomato.live.tracking.TrackingService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
class OfferRepository {
    private final JdbcTemplate jdbc;
    private final TrackingService tracking;
    private final RoutePlanner routes;

    record Pickup(double latitude, double longitude) {}

    Pickup pickup(UUID restaurant, double defaultLat, double defaultLng) {
        return jdbc.queryForObject("""
                SELECT COALESCE(pickup_latitude, ?), COALESCE(pickup_longitude, ?)
                FROM user_accounts WHERE id = ?
                """, (rs, row) -> new Pickup(rs.getDouble(1), rs.getDouble(2)), defaultLat, defaultLng, restaurant);
    }

    boolean hasActiveOffer(UUID order) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM delivery_offers
                    WHERE order_id = ? AND state IN ('PENDING', 'ACCEPTED'))
                """, Boolean.class, order));
    }

    boolean reserveNearest(UUID order, List<UUID> nearest) {
        if (nearest.isEmpty()) {
            return false;
        }
        // Preserve Redis distance order. Recheck each candidate under the rider lock.
        var riders = jdbc.query("""
                SELECT r.id
                FROM unnest(CAST(? AS uuid[])) WITH ORDINALITY AS candidate(id, distance_rank)
                JOIN rider_profiles r ON r.id = candidate.id
                WHERE r.online AND r.last_seen_at > statement_timestamp() - INTERVAL '60 seconds'
                  AND r.occupied < r.capacity
                  AND NOT EXISTS (SELECT 1 FROM delivery_offers f WHERE f.order_id = ? AND f.rider_id = r.id)
                ORDER BY candidate.distance_rank
                """, (rs, row) -> rs.getObject(1, UUID.class), new SqlArrayValue("uuid", nearest.toArray()), order);
        if (riders.isEmpty()) {
            return false;
        }
        OrderFacts incoming = tracking.facts(order);
        return Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) connection -> {
            for (var rider : riders) {
                var point = connection.setSavepoint();
                var positions = jdbc.query("""
                        SELECT latitude, longitude FROM rider_profiles
                        WHERE id = ? AND online AND occupied < capacity
                        AND last_seen_at > clock_timestamp() - INTERVAL '60 seconds' FOR UPDATE SKIP LOCKED
                        """, (rs, n) -> new Coordinates(rs.getDouble(1), rs.getDouble(2)), rider);
                if (!positions.isEmpty() && decision(rider, positions.getFirst(), incoming) != RoutePlanner.Decision.INCOMPATIBLE
                        && reserve(order, rider)) {
                    connection.releaseSavepoint(point);
                    return true;
                }
                // Release the rejected rider before attempting a different one.
                connection.rollback(point);
                connection.releaseSavepoint(point);
            }
            return false;
        }));
    }

    private RoutePlanner.Decision decision(UUID rider, Coordinates position, OrderFacts incoming) {
        var workload = jdbc.query("""
                SELECT order_id FROM delivery_offers WHERE rider_id = ? AND order_id <> ?
                AND state IN ('PENDING', 'ACCEPTED') ORDER BY id
                """, (rs, n) -> rs.getObject(1, UUID.class), rider, incoming.id());
        return routes.assess(position, incoming, workload.stream().map(tracking::facts).toList(), Instant.now());
    }

    private boolean reserve(UUID order, UUID rider) {
        // Both the freshness check and the 30-second window use the instant of reservation.
        return jdbc.update("""
                WITH stamp AS (SELECT clock_timestamp() AS t),
                reserved AS (
                    UPDATE rider_profiles SET occupied = occupied + 1 FROM stamp
                    WHERE id = ? AND occupied < capacity AND online
                      AND last_seen_at > stamp.t - INTERVAL '60 seconds'
                    RETURNING id, stamp.t
                )
                INSERT INTO delivery_offers (order_id, rider_id, state, offered_at, expires_at)
                SELECT ?, id, 'PENDING', t, t + INTERVAL '30 seconds' FROM reserved
                """, rider, order) == 1;
    }

    List<DispatchService.Offer> pending(UUID rider) {
        return jdbc.query("""
                SELECT f.id, f.order_id FROM delivery_offers f
                JOIN rider_profiles r ON r.id = f.rider_id
                JOIN orders o ON o.id = f.order_id
                WHERE r.id = ? AND r.online AND r.last_seen_at > statement_timestamp() - INTERVAL '60 seconds'
                  AND f.state = 'PENDING' AND f.expires_at > statement_timestamp() AND o.status = 'READY'
                ORDER BY f.expires_at, f.id
                """, (rs, row) -> new DispatchService.Offer(rs.getLong(1), rs.getObject(2, UUID.class)), rider);
    }

    Optional<UUID> orderFor(UUID rider, long offer) {
        return jdbc.query("SELECT order_id FROM delivery_offers WHERE id = ? AND rider_id = ?",
                (rs, row) -> rs.getObject(1, UUID.class), offer, rider).stream().findFirst();
    }

    boolean accept(UUID rider, long offer, UUID order) {
        var state = jdbc.queryForObject("SELECT state FROM delivery_offers WHERE id = ? FOR UPDATE",
                String.class, offer);
        if (!"PENDING".equals(state)) {
            return false;
        }
        var position = jdbc.queryForObject("SELECT latitude, longitude FROM rider_profiles WHERE id = ? FOR UPDATE",
                (rs, n) -> new Coordinates(rs.getObject(1, Double.class), rs.getObject(2, Double.class)), rider);
        if (position == null || position.lat() == null || position.lng() == null) return false;
        var choice = decision(rider, position, tracking.facts(order));
        if (choice == RoutePlanner.Decision.INCOMPATIBLE) return false;
        // CURRENT_TIMESTAMP is fixed at transaction start. Sample the clock *after* all lock waits.
        return jdbc.update("""
                WITH stamp AS (SELECT clock_timestamp() AS t)
                UPDATE delivery_offers f SET state = 'ACCEPTED', accepted_at = stamp.t,
                    batch_partner_order_id = (SELECT other.order_id FROM delivery_offers other
                        WHERE ? AND other.rider_id = f.rider_id AND other.state = 'ACCEPTED')
                FROM rider_profiles r, stamp
                WHERE f.id = ? AND f.state = 'PENDING' AND f.expires_at > stamp.t
                  AND f.rider_id = r.id AND r.id = ? AND r.online AND r.occupied BETWEEN 1 AND r.capacity
                  AND r.last_seen_at > stamp.t - INTERVAL '60 seconds'
                """, choice == RoutePlanner.Decision.PAIR, offer, rider) == 1;
    }

    void lockAssignedRider(UUID order) {
        jdbc.query("""
                SELECT id FROM rider_profiles WHERE id = (
                    SELECT rider_id FROM delivery_offers WHERE order_id = ? AND state = 'ACCEPTED'
                ) FOR UPDATE
                """, (rs, n) -> rs.getObject(1, UUID.class), order);
    }

    boolean lockBatchMember(UUID order) {
        lockAssignedRider(order);
        // Re-read after the lock wait. The companion may have been delivered or cancelled.
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM delivery_offers f
                    JOIN delivery_offers other ON other.rider_id = f.rider_id
                    WHERE f.order_id = ? AND f.state = 'ACCEPTED' AND other.state = 'ACCEPTED'
                    AND (other.batch_partner_order_id = f.order_id OR f.batch_partner_order_id = other.order_id))
                """, Boolean.class, order));
    }

    Optional<UUID> lockNextExpiredOrder() {
        return jdbc.query("""
                SELECT o.id FROM delivery_offers f JOIN orders o ON o.id = f.order_id
                WHERE f.state = 'PENDING' AND f.expires_at <= statement_timestamp() AND o.status = 'READY'
                ORDER BY f.expires_at, f.id LIMIT 1 FOR UPDATE OF o SKIP LOCKED
                """, (rs, row) -> rs.getObject(1, UUID.class)).stream().findFirst();
    }

    // Caller holds the order lock. Only a successful state transition frees a slot.
    boolean release(UUID order, String expected, String next) {
        String due = "EXPIRED".equals(next) ? " AND expires_at <= statement_timestamp()" : "";
        var riders = jdbc.query("SELECT rider_id FROM delivery_offers WHERE order_id = ? AND state = ?"
                + due + " FOR UPDATE", (rs, row) -> rs.getObject(1, UUID.class), order, expected);
        if (riders.isEmpty()) {
            return false;
        }
        String audit = "WITHDRAWN".equals(next) && "ACCEPTED".equals(expected)
                ? ", withdrawn_acceptance_at = accepted_at, accepted_at = NULL" : "";
        if (jdbc.update("UPDATE delivery_offers SET state = ?" + audit + " WHERE order_id = ? AND state = ?",
                next, order, expected) != 1 ||
                jdbc.update("UPDATE rider_profiles SET occupied = occupied - 1 WHERE id = ? AND occupied > 0",
                        riders.getFirst()) != 1) {
            throw new IllegalStateException("Inconsistent delivery reservation");
        }
        return true;
    }
}
