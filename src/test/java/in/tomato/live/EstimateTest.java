package in.tomato.live;

import in.tomato.live.eta.EtaService;
import in.tomato.live.order.OrderStatus;
import in.tomato.live.rider.Coordinates;
import in.tomato.live.tracking.DelayService;
import in.tomato.live.tracking.OrderFacts;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static in.tomato.live.order.OrderStatus.*;
import static in.tomato.live.tracking.DelayService.Reason.*;
import static org.assertj.core.api.Assertions.*;

class EstimateTest {
    private final EtaService eta = new EtaService(25, 1.3, 15, 2, 1);
    private final DelayService delays = new DelayService(eta, 10);
    private final Instant now = Instant.parse("2026-01-01T02:00:00Z");
    private final Coordinates point = new Coordinates(0.0, 0.0);
    private final Coordinates destination = new Coordinates(0.01, 0.0);

    @Test
    void distanceAndConfiguration() {
        assertThat(EtaService.haversine(point, point)).isZero();
        assertThat(EtaService.haversine(point, new Coordinates(1.0, 0.0))).isCloseTo(111.195, within(0.01));
        assertThatThrownBy(() -> EtaService.haversine(point, new Coordinates(100.0, 0.0)))
                .isInstanceOf(IllegalArgumentException.class);
        for (int speed : new int[]{-1, 0}) {
            assertThatThrownBy(() -> new EtaService(speed, 1.3, 15, 2, 1)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void everyStageHandlesIncompleteAndStaleData() {
        assertThat(estimate(PLACED, point, destination, false).minutes()).isNull();
        assertThat(estimate(ACCEPTED, null, destination, false).minutes()).isEqualTo(12);
        assertThat(estimate(READY, null, destination, false).basis()).contains("PARTIAL");
        assertThat(estimate(READY, point, destination, false).minutes()).isEqualTo(7);
        assertThat(estimate(PICKED_UP, point, destination, false).minutes()).isEqualTo(5);
        assertThat(estimate(PICKED_UP, point, null, false).minutes()).isNull();
        assertThat(estimate(PICKED_UP, null, destination, false).minutes()).isNull();
        assertThat(estimate(PICKED_UP, point, destination, true).minutes()).isNull();
        assertThat(estimate(DELIVERED, null, null, false).minutes()).isZero();
        assertThat(estimate(CANCELLED, null, destination, false).minutes()).isNull();
    }

    private EtaService.Estimate estimate(OrderStatus status, Coordinates rider, Coordinates drop, boolean stale) {
        return eta.estimate(new EtaService.Journey(status, false, now.minusSeconds(600), point, drop, rider, stale), now);
    }

    @Test
    void delaysUseOriginalDeadlineAndExplicitEvidence() {
        assertThat(reason(ACCEPTED, false, false, false, false)).isEqualTo(RESTAURANT_DELAY);
        assertThat(reason(READY, false, false, true, false)).isEqualTo(RIDER_UNAVAILABLE);
        assertThat(reason(READY, false, false, true, true)).isEqualTo(RIDER_ACCEPTANCE_DELAY);
        assertThat(reason(READY, true, true, true, true)).isEqualTo(RIDER_OFFLINE);
        assertThat(reason(READY, true, false, true, true)).isEqualTo(PICKUP_DELAY);
        assertThat(reason(PICKED_UP, true, false, false, false)).isEqualTo(DELIVERY_DELAY);
        assertThat(reason(DELIVERED, true, true, true, true)).isEqualTo(NO_DELAY);
    }

    private DelayService.Reason reason(OrderStatus status, boolean assigned, boolean stale, boolean unmatched, boolean expired) {
        var old = now.minusSeconds(1800);
        var facts = new OrderFacts(UUID.randomUUID(), UUID.randomUUID(), status, true, point, destination,
                assigned ? UUID.randomUUID() : null, point, stale ? now.minusSeconds(60) : now, true, old,
                old, old, assigned ? old : null, old, unmatched ? old : null, expired ? old : null, false, null);
        return delays.classify(facts, now).reason();
    }
}
