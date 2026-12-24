package in.tomato.live.tracking;

import java.util.UUID;

// Only identifiers cross Pub/Sub. Subscribers read the authoritative record for their own streams.
public record TrackingNotice(UUID order, UUID rider, Type type) {
    public enum Type {
        ORDER_SNAPSHOT, ORDER_STATUS_CHANGED, RIDER_ASSIGNED, RIDER_LOCATION_UPDATED,
        ETA_UPDATED, RIDER_LOCATION_STALE, ORDER_PICKED_UP, ORDER_DELIVERED, ORDER_CANCELLED, HEARTBEAT
    }

    public static TrackingNotice order(UUID id, Type type) {
        return new TrackingNotice(id, null, type);
    }

    public static TrackingNotice rider(UUID id, Type type) {
        return new TrackingNotice(null, id, type);
    }
}
