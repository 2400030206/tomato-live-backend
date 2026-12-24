package in.tomato.live.tracking;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import in.tomato.live.eta.EtaService;
import in.tomato.live.order.OrderStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

@Service
public class DelayService {
    public enum Reason {
        NO_DELAY, PAYMENT_PENDING, RESTAURANT_DELAY, RIDER_UNAVAILABLE, RIDER_ACCEPTANCE_DELAY,
        RIDER_OFFLINE, PICKUP_DELAY, DELIVERY_DELAY, UNKNOWN
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Delay(Reason reason, String evidence, Long minutes, OrderStatus status, Instant updatedAt) {}

    private final EtaService eta;
    private final int pickupLimit;

    public DelayService(EtaService eta, @Value("${tomato.eta.pickup-deadline}") int pickupLimit) {
        if (pickupLimit <= 0) throw new IllegalArgumentException("Invalid pickup deadline");
        this.eta = eta;
        this.pickupLimit = pickupLimit;
    }

    public Delay classify(OrderFacts order, Instant now) {
        return switch (order.status()) {
            case DELIVERED, CANCELLED -> normal(order, now);
            case PLACED -> order.paid() ? normal(order, now)
                    : delay(order, now, Reason.PAYMENT_PENDING, "No verified payment", order.changed());
            case ACCEPTED -> overdue(order, now, order.accepted(), eta.preparationMinutes(),
                    Reason.RESTAURANT_DELAY, "Preparation window exceeded");
            case READY, PICKED_UP -> delivery(order, now);
        };
    }

    private Delay delivery(OrderFacts o, Instant now) {
        if (o.stale(now)) return delay(o, now, Reason.RIDER_OFFLINE, "No fresh position from the assigned rider",
                o.seen() == null ? null : o.seen().plusSeconds(60));
        if (o.status() == OrderStatus.PICKED_UP) {
            return overdue(o, now, o.deadline(), 0, Reason.DELIVERY_DELAY, "Original delivery estimate exceeded");
        }
        if (o.rider() != null) {
            return overdue(o, now, o.assigned(), pickupLimit, Reason.PICKUP_DELAY, "Pickup window exceeded");
        }
        if (o.expired() != null) return delay(o, now, Reason.RIDER_ACCEPTANCE_DELAY, "An offer expired", o.expired());
        if (o.unmatched() != null && !o.pending()) {
            return delay(o, now, Reason.RIDER_UNAVAILABLE, "Last dispatch found no eligible rider", o.unmatched());
        }
        return normal(o, now);
    }

    private Delay overdue(OrderFacts o, Instant now, Instant start, int minutes, Reason reason, String evidence) {
        if (start == null) return delay(o, now, Reason.UNKNOWN, "No reliable deadline", null);
        Instant due = start.plusSeconds(minutes * 60L);
        return now.isAfter(due) ? delay(o, now, reason, evidence, due) : normal(o, now);
    }

    private Delay normal(OrderFacts o, Instant now) {
        return delay(o, now, Reason.NO_DELAY, "No delay threshold crossed", now);
    }

    private Delay delay(OrderFacts o, Instant now, Reason reason, String evidence, Instant since) {
        Long minutes = since == null ? null : Math.max(0, Duration.between(since, now).toMinutes());
        return new Delay(reason, evidence, minutes, o.status(), now);
    }
}
