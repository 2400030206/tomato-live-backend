package in.tomato.live.rider;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Component
@Slf4j
public class RiderGeoIndex {
    private static final List<String> KEYS = List.of("tomato:{riders}:geo", "tomato:{riders}:seen");
    private static final int BATCH = 500;
    // Compare the committed timestamp before moving a marker. Delayed callbacks and
    // recovery scans cannot overwrite a more recent position.
    private static final RedisScript<Long> UPSERT = RedisScript.of("""
            for i = 1, #ARGV, 4 do
                local previous = redis.call('ZSCORE', KEYS[2], ARGV[i])
                if not previous or tonumber(previous) <= tonumber(ARGV[i+1]) then
                    redis.call('GEOADD', KEYS[1], ARGV[i+2], ARGV[i+3], ARGV[i])
                    redis.call('ZADD', KEYS[2], ARGV[i+1], ARGV[i])
                end
            end
            return #ARGV / 4
            """, Long.class);
    private static final RedisScript<Long> REMOVE = RedisScript.of("""
            local ids = redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', ARGV[1], 'LIMIT', 0, ARGV[2])
            if #ids > 0 then
                redis.call('ZREM', KEYS[1], unpack(ids))
                redis.call('ZREM', KEYS[2], unpack(ids))
            end
            return #ids
            """, Long.class);

    private final StringRedisTemplate redis;
    private final double radiusKm;

    public RiderGeoIndex(StringRedisTemplate redis, @Value("${DISPATCH_RADIUS_KM:20100}") double radiusKm) {
        if (!Double.isFinite(radiusKm) || radiusKm <= 0) throw new IllegalArgumentException("Invalid search radius");
        this.redis = redis;
        this.radiusKm = radiusKm;
    }

    @TransactionalEventListener
    public void update(RiderLocationService.Updates updates) {
        var fixes = updates.fixes();
        try {
            for (int offset = 0; offset < fixes.size(); offset += BATCH) {
                var arguments = new ArrayList<String>();
                for (var fix : fixes.subList(offset, Math.min(fixes.size(), offset + BATCH))) {
                    arguments.add(fix.rider().toString());
                    arguments.add(micros(fix.seenAt()));
                    arguments.add(Double.toString(fix.longitude()));
                    arguments.add(Double.toString(geoLatitude(fix.latitude())));
                }
                redis.execute(UPSERT, KEYS, arguments.toArray());
            }
        } catch (DataAccessException e) {
            log.warn("Rider locations committed. Redis refresh will retry on the next scan ({})",
                    e.getClass().getSimpleName());
        }
    }

    void removeThrough(Instant cutoff) {
        while (Long.valueOf(BATCH).equals(redis.execute(REMOVE, KEYS, micros(cutoff), Integer.toString(BATCH)))) {
            // Bound each atomic script so live heartbeats can interleave with cleanup.
        }
    }

    public List<UUID> nearest(double latitude, double longitude) {
        // The configured search radius never expands under load.
        var result = redis.opsForGeo().search(KEYS.getFirst(),
                GeoReference.fromCoordinate(longitude, geoLatitude(latitude)),
                new Distance(radiusKm, Metrics.KILOMETERS), GeoSearchCommandArgs.newGeoSearchArgs().sortAscending());
        return result.getContent().stream().map(hit -> UUID.fromString(hit.getContent().getName())).toList();
    }

    private static String micros(Instant time) {
        return Long.toString(time.getEpochSecond() * 1_000_000 + time.getNano() / 1_000);
    }

    private static double geoLatitude(double latitude) {
        // The original evaluation API also accepts points beyond the Mercator limits.
        return Math.clamp(latitude, -85.05112878, 85.05112878);
    }
}
