package in.tomato.live.order;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderResponse(UUID id, OrderStatus status, BigDecimal total, boolean paid,
                            @JsonProperty("customer_id") UUID customerId,
                            @JsonProperty("restaurant_id") UUID restaurantId,
                            @JsonProperty("delivery_address") String deliveryAddress,
                            List<CreateOrderRequest.Item> items, List<Change> history) {
    public record Change(OrderStatus status, @JsonProperty("changed_by") UUID changedBy,
                         @JsonProperty("changed_at") Instant changedAt) {
    }
}
