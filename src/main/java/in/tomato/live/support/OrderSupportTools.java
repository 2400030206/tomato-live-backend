package in.tomato.live.support;

import dev.langchain4j.agent.tool.Tool;
import in.tomato.live.tracking.TrackingSnapshot;
import io.micrometer.core.instrument.MeterRegistry;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// One instance per question. The model cannot supply identifiers or choose another order.
public final class OrderSupportTools {
    public record Step(String status, Instant at) {}
    public record Context(UUID customer, UUID owner, UUID order, TrackingSnapshot facts, List<Step> timeline) {
        public Context {
            timeline = List.copyOf(timeline);
        }
    }

    private final Context context;
    private final MeterRegistry metrics;
    private final List<String> invoked = new ArrayList<>();

    public OrderSupportTools(Context context, MeterRegistry metrics) {
        this.context = context;
        this.metrics = metrics;
    }

    private TrackingSnapshot read(String name) {
        if (!context.customer().equals(context.owner()) || !context.order().equals(context.facts().orderId())) {
            throw new SecurityException("Unauthorized tool context");
        }
        invoked.add(name);
        metrics.counter("tomato.ai.tools", "tool", name).increment();
        return context.facts();
    }

    public List<String> invoked() {
        return List.copyOf(invoked);
    }

    @Tool("Current order status, including restaurant acceptance, readiness, pickup and delivery")
    public Map<String, Object> getOrderStatus() {
        return Map.of("status", read("getOrderStatus").status());
    }

    @Tool("Whether the payment was verified")
    public Map<String, Object> getPaymentStatus() {
        return Map.of("verified", read("getPaymentStatus").paid());
    }

    @Tool("Where is the delivery partner? Return position freshness and remaining road distance without exact GPS")
    public Map<String, Object> getRiderLocation() {
        var s = read("getRiderLocation");
        return Map.of("available", s.location() != null, "stale", s.locationStale(),
                "last_seen_at", value(s.lastSeenAt()), "remaining_distance_km", value(s.remainingDistanceKm()));
    }

    @Tool("Estimated delivery time in minutes and the basis or reason for an unavailable estimate")
    public Map<String, Object> getEstimatedDeliveryTime() {
        var s = read("getEstimatedDeliveryTime");
        return Map.of("eta_minutes", value(s.etaMinutes()), "basis", s.etaBasis());
    }

    @Tool("Why the order is late or the delivery partner is not moving, using verified evidence only")
    public Map<String, Object> getDelayReason() {
        var delay = read("getDelayReason").delay();
        return Map.of("reason", delay.reason(), "evidence", delay.evidence(), "minutes", value(delay.minutes()));
    }

    @Tool("Order timeline with status changes and timestamps")
    public List<Step> getOrderTimeline() {
        read("getOrderTimeline");
        return context.timeline();
    }

    @Tool("Whether a delivery rider is currently assigned")
    public Map<String, Object> getDeliveryAssignment() {
        return Map.of("assigned", read("getDeliveryAssignment").riderId() != null);
    }

    private Object value(Object value) {
        return value == null ? "unavailable" : value;
    }
}
