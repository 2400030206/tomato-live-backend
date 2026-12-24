package in.tomato.live.payment;

import in.tomato.live.order.OrderRepository;
import in.tomato.live.order.OrderStatus;
import in.tomato.live.tracking.TrackingNotice;
import org.springframework.context.ApplicationEventPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.Instant;

@Service
@RequiredArgsConstructor
class PaymentService {
    private final OrderRepository orders;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    @Transactional
    public void recordSuccess(PaymentEvent event, Instant signedAt) {
        var data = event.data();
        var order = orders.lock(data.orderId());
        if (order.status() != OrderStatus.PLACED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order is no longer payable");
        }
        if (order.total().compareTo(data.amount()) != 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Payment amount must match the order total");
        }
        // The event itself is the payment record. Both IDs are unique independently.
        int inserted = jdbc.update("""
                INSERT INTO payment_events (event_id, order_id, amount, signed_at)
                VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, event.id(), order.id(), data.amount(), Timestamp.from(signedAt));
        if (inserted == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Event already processed or order already paid");
        }
        events.publishEvent(TrackingNotice.order(order.id(), TrackingNotice.Type.ORDER_STATUS_CHANGED));
    }
}
