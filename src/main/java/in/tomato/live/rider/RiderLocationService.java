package in.tomato.live.rider;

import in.tomato.live.tracking.TrackingNotice;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RiderLocationService {
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;
    private final RiderGeoIndex index;

    public record Fix(UUID rider, double latitude, double longitude, Instant seenAt) {}
    public record Updates(List<Fix> fixes) {}

    @Transactional
    public Instant report(UUID rider, Coordinates point) {
        var seenAt = jdbc.query("""
                UPDATE rider_profiles
                SET latitude = ?, longitude = ?, online = TRUE, last_seen_at = clock_timestamp()
                WHERE id = ? RETURNING last_seen_at
                """, (rs, row) -> rs.getTimestamp(1).toInstant(), point.lat(), point.lng(), rider)
                .stream().findFirst().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.NOT_FOUND, "Rider not found"));
        events.publishEvent(new Updates(List.of(new Fix(rider, point.lat(), point.lng(), seenAt))));
        events.publishEvent(TrackingNotice.rider(rider, TrackingNotice.Type.RIDER_LOCATION_UPDATED));
        return seenAt;
    }

    @Transactional
    public void removeStale() {
        Timestamp cutoff = jdbc.queryForObject("SELECT clock_timestamp() - INTERVAL '60 seconds'", Timestamp.class);
        var expired = jdbc.query("""
                UPDATE rider_profiles SET online = FALSE, latitude = NULL, longitude = NULL
                WHERE online AND last_seen_at <= ? RETURNING id
                """, (rs, n) -> rs.getObject(1, UUID.class), cutoff);
        expired.forEach(id -> events.publishEvent(TrackingNotice.rider(id, TrackingNotice.Type.RIDER_LOCATION_STALE)));
        events.publishEvent(new Cleanup(cutoff.toInstant()));
    }

    record Cleanup(Instant cutoff) {}

    @TransactionalEventListener
    public void cleanIndex(Cleanup event) {
        index.removeThrough(event.cutoff());
    }

    // Recover from Redis restarts and a crash between the heartbeat commit and GEOADD.
    public void rebuild() {
        var fixes = jdbc.query("""
                SELECT id, latitude, longitude, last_seen_at FROM rider_profiles
                WHERE online AND last_seen_at > clock_timestamp() - INTERVAL '60 seconds'
                """, (rs, row) -> new Fix(rs.getObject(1, UUID.class), rs.getDouble(2), rs.getDouble(3),
                rs.getTimestamp(4).toInstant()));
        index.update(new Updates(fixes));
    }
}
