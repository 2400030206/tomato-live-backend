package in.tomato.live.tracking;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import in.tomato.live.order.OrderStatus;
import in.tomato.live.rider.Coordinates;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TrackingSnapshot(UUID orderId, OrderStatus status, boolean paid, UUID riderId, Coordinates location,
                               Instant lastSeenAt, @Schema(example = "2.1", nullable = true) Double remainingDistanceKm,
                               @Schema(example = "7", nullable = true) Integer etaMinutes,
                               @Schema(example = "IN_TRANSIT") String etaBasis,
                               boolean locationStale, DelayService.Delay delay, Instant updatedAt) {

    public boolean terminal() {
        return status == OrderStatus.DELIVERED || status == OrderStatus.CANCELLED;
    }
}
