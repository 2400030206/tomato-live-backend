package in.tomato.live.dispatch;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class SurgeService {
    public enum Level { NORMAL, HIGH, CRITICAL }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Area(double latitude, double longitude, long pendingOrders) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Demand(Level surgeLevel, long pendingOrders, long availableCapacity, Double surgeRatio,
                         long onlineRiders, long offlineRiders, long activeAssignments, long reservedOffers,
                         Double avgAcceptanceSeconds, double oldestWaitSeconds, List<Area> busiestAreas) {}

    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final double high;
    private final double critical;

    public SurgeService(JdbcTemplate jdbc, @Value("${SURGE_ENABLED:true}") boolean enabled,
                        @Value("${SURGE_HIGH_THRESHOLD:1.0}") double high,
                        @Value("${SURGE_CRITICAL_THRESHOLD:2.0}") double critical) {
        if (!(high > 0 && critical > high)) throw new IllegalArgumentException("Invalid demand thresholds");
        this.jdbc = jdbc;
        this.enabled = enabled;
        this.high = high;
        this.critical = critical;
    }

    public Level level(long pending, long slots) {
        if (pending == 0) return Level.NORMAL;
        if (slots == 0) return Level.CRITICAL;
        double ratio = (double) pending / slots;
        if (ratio >= critical) return Level.CRITICAL;
        return ratio >= high ? Level.HIGH : Level.NORMAL;
    }

    private static final String WAITING = """
            FROM orders o JOIN order_status_history h ON h.order_id = o.id AND h.status = 'READY'
            JOIN user_accounts a ON a.id = o.restaurant_id
            WHERE o.status = 'READY' AND NOT EXISTS
                (SELECT 1 FROM delivery_offers f WHERE f.order_id = o.id AND f.state = 'ACCEPTED')
            """;

    public Demand measure() {
        var areas = jdbc.query("""
                SELECT floor(a.pickup_latitude * 10) / 10, floor(a.pickup_longitude * 10) / 10, count(*)
                """ + WAITING + """
                AND a.pickup_latitude IS NOT NULL GROUP BY 1,2 ORDER BY 3 DESC,1,2 LIMIT 5
                """, (rs, n) -> new Area(rs.getDouble(1), rs.getDouble(2), rs.getLong(3)));
        return jdbc.queryForObject("""
                WITH demand AS (SELECT count(*) pending,
                    coalesce(extract(epoch FROM statement_timestamp() - min(h.changed_at)), 0) waiting
                """ + WAITING + """
                ), supply AS (
                    SELECT count(*) total, count(*) FILTER (WHERE fresh) online_count,
                        coalesce(sum(capacity - occupied) FILTER (WHERE fresh), 0) slots
                    FROM (SELECT *, online AND last_seen_at > statement_timestamp() - INTERVAL '60 seconds' fresh
                          FROM rider_profiles) r
                ), workload AS (
                    SELECT count(*) FILTER (WHERE state = 'ACCEPTED') assigned,
                           count(*) FILTER (WHERE state = 'PENDING') reserved,
                           CAST(avg(extract(epoch FROM accepted_at - offered_at))
                              FILTER (WHERE accepted_at > statement_timestamp() - INTERVAL '1 hour') AS DOUBLE PRECISION) latency
                    FROM delivery_offers WHERE state IN ('ACCEPTED','PENDING')
                        OR accepted_at > statement_timestamp() - INTERVAL '1 hour'
                )
                SELECT * FROM demand CROSS JOIN supply CROSS JOIN workload
                """, (rs, n) -> {
            long pending = rs.getLong("pending");
            long slots = rs.getLong("slots");
            long online = rs.getLong("online_count");
            return new Demand(level(pending, slots), pending, slots,
                    slots == 0 ? null : (double) pending / slots, online, rs.getLong("total") - online,
                    rs.getLong("assigned"), rs.getLong("reserved"), rs.getObject("latency", Double.class),
                    rs.getDouble("waiting"), areas);
        });
    }

    private volatile Demand recent;
    private volatile long expires;

    // Only retry timing uses the cached view. The order and rider locks still decide every assignment.
    synchronized int retryMillis(OfferRepository.Pickup point) {
        if (!enabled) return 2000;
        if (recent == null || System.nanoTime() >= expires) {
            recent = measure();
            expires = System.nanoTime() + 2_000_000_000L;
        }
        if (recent.availableCapacity() == 0) return 2000;
        if (recent.surgeLevel() == Level.NORMAL) return 2000;
        boolean hotspot = recent.busiestAreas().stream().anyMatch(a -> a.pendingOrders() >= 2
                && a.latitude() == Math.floor(point.latitude() * 10) / 10
                && a.longitude() == Math.floor(point.longitude() * 10) / 10);
        boolean slow = recent.avgAcceptanceSeconds() != null && recent.avgAcceptanceSeconds() > 15;
        return recent.surgeLevel() == Level.CRITICAL || hotspot || slow || recent.oldestWaitSeconds() > 30 ? 750 : 1200;
    }
}
