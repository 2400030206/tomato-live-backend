package in.tomato.live.tracking;

import in.tomato.live.eta.EtaService;
import in.tomato.live.order.OrderStatus;
import in.tomato.live.rider.Coordinates;

import java.time.Instant;
import java.util.UUID;

// Private query result. Neither pickup nor destination is included in the public snapshot.
public record OrderFacts(UUID id, UUID customer, OrderStatus status, boolean paid,
                         Coordinates pickup, Coordinates destination, UUID rider, Coordinates position,
                         Instant seen, boolean online, Instant changed, Instant accepted, Instant ready,
                         Instant assigned, Instant deadline, Instant unmatched, Instant expired, boolean pending,
                         UUID batchPartner) {
    public boolean stale(Instant now) {
        return rider != null && (!online || position == null || seen == null || !seen.isAfter(now.minusSeconds(60)));
    }

    public EtaService.Journey journey(Instant now) {
        return new EtaService.Journey(status, paid, accepted, pickup, destination, position, stale(now));
    }
}
