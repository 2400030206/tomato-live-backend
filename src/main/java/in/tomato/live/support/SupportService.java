package in.tomato.live.support;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import in.tomato.live.order.OrderStatus;
import in.tomato.live.tracking.DelayService;
import in.tomato.live.tracking.TrackingService;
import in.tomato.live.tracking.TrackingSnapshot;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class SupportService {
    private final TrackingService tracking;
    private final JdbcTemplate jdbc;
    private final TomatoSupportAgent agent;

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Answer(UUID orderId, @Schema(example = "Has my payment succeeded?") String question,
                         @Schema(example = "Your payment has been verified.") String answer,
                         OrderStatus status, @Schema(nullable = true) Integer etaMinutes,
                         DelayService.Reason delayReason,
                         @Schema(allowableValues = {"AI_TOOL_CALL", "GROUNDED_FALLBACK"}) String responseSource) {}

    private record HistoryRow(UUID owner, OrderSupportTools.Step step) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OrderSupportTools.Context authorize(UUID customer, UUID order) {
        var snapshot = tracking.owned(order, customer);
        var timeline = jdbc.query("""
                SELECT h.status, h.changed_at, o.customer_id FROM order_status_history h
                JOIN orders o ON o.id = h.order_id WHERE h.order_id = ? AND o.customer_id = ?
                ORDER BY h.sequence_no
                """, (rs, n) -> new HistoryRow(rs.getObject("customer_id", UUID.class),
                    new OrderSupportTools.Step(rs.getString("status"), rs.getTimestamp("changed_at").toInstant())),
                order, customer);
        if (timeline.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order history unavailable");
        return new OrderSupportTools.Context(customer, timeline.getFirst().owner(), order, snapshot,
                timeline.stream().map(HistoryRow::step).toList());
    }

    // Network work runs outside the read transaction. Facts stay pinned to the authorized snapshot.
    public Answer answer(OrderSupportTools.Context context, String question) {
        var s = context.facts();
        var topic = agent.choose(context, question);
        String selected = topic.orElseGet(() -> intent(question.toLowerCase(Locale.ROOT)));
        String message = render(selected, context);
        return new Answer(s.orderId(), question, message, s.status(), s.etaMinutes(), s.delay().reason(),
                topic.isPresent() ? "AI_TOOL_CALL" : "GROUNDED_FALLBACK");
    }

    private String intent(String question) {
        if (question.contains("timeline") || question.contains("history")) return "getOrderTimeline";
        if (question.contains("pay") || question.contains("paid") || question.contains("చెల్లి")) return "getPaymentStatus";
        if (question.contains("late") || question.contains("delay") || question.contains("moving")
                || question.contains("why") || question.contains("ఆలస్యం")) return "getDelayReason";
        if (question.contains("assigned")) return "getDeliveryAssignment";
        if (question.contains("rider") || question.contains("partner")) return "getRiderLocation";
        if (question.contains("when") || question.contains("eta") || question.contains("ఎప్పుడు")) {
            return "getEstimatedDeliveryTime";
        }
        return "getOrderStatus";
    }

    private String render(String tool, OrderSupportTools.Context context) {
        var s = context.facts();
        String status = switch (s.status()) {
            case PLACED -> s.paid() ? "Payment is verified. The restaurant has not yet accepted."
                    : "Your order is placed and payment is pending.";
            case ACCEPTED -> "The restaurant accepted your order.";
            case READY -> "Your food is ready. " + assignment(s);
            case PICKED_UP -> "Your order has been picked up.";
            case DELIVERED -> "Your order was delivered.";
            case CANCELLED -> "Your order was cancelled.";
        };
        return switch (tool) {
            case "getPaymentStatus" -> s.paid() ? "Your payment has been verified." : "No payment has been verified.";
            case "getDeliveryAssignment" -> assignment(s);
            case "getDelayReason" -> status + " " + s.delay().evidence() + ".";
            case "getOrderTimeline" -> context.timeline().stream().map(step -> step.status() + " at " + step.at())
                    .collect(Collectors.joining(", "));
            case "getRiderLocation" -> status + " " + (s.locationStale() ? "The last position is stale."
                    : s.location() == null ? "There is no current rider position."
                    : "The last position was reported at " + s.lastSeenAt() + ".") + eta(s);
            default -> status + eta(s);
        };
    }

    private String assignment(TrackingSnapshot s) {
        return s.riderId() == null ? "No rider is currently assigned." : "A delivery rider is assigned.";
    }

    private String eta(TrackingSnapshot s) {
        if (s.terminal()) return "";
        if (s.etaMinutes() == null) return " A delivery estimate is currently unavailable.";
        String prefix = s.etaBasis().startsWith("PARTIAL") ? " Partial estimate excluding rider arrival" : " Estimated time";
        return prefix + " is about " + s.etaMinutes() + " minutes.";
    }
}
