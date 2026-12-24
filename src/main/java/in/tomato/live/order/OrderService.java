package in.tomato.live.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import in.tomato.live.account.Role;
import in.tomato.live.account.UserAccountRepository;
import in.tomato.live.dispatch.DispatchService;
import in.tomato.live.tracking.TrackingNotice;
import in.tomato.live.tracking.TrackingService;
import org.springframework.context.ApplicationEventPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
@RequiredArgsConstructor
public class OrderService {
    private final OrderRepository orders;
    private final UserAccountRepository accounts;
    private final ObjectMapper mapper;
    private final DispatchService dispatch;
    private final TrackingService tracking;
    private final ApplicationEventPublisher events;

    public record Placement(OrderResponse order, boolean created) {}

    public record Actor(UUID id, Role role) {
        void requireOwner(OrderRepository.Order order) {
            boolean owns = switch (role) {
                case CUSTOMER -> id.equals(order.customerId());
                case RESTAURANT -> id.equals(order.restaurantId());
                default -> false;
            };
            if (!owns) {
                throw new ResponseStatusException(FORBIDDEN, "This order belongs to another account");
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Placement place(UUID customer, String key, CreateOrderRequest input) {
        if (!key.matches("[!-~&&[^,]]{1,128}")) {
            throw new ResponseStatusException(BAD_REQUEST, "Invalid Idempotency-Key");
        }
        CreateOrderRequest request = input.normalized();
        String fingerprint = fingerprint(request);
        if (!accounts.existsByIdAndRole(request.restaurantId(), Role.RESTAURANT)) {
            throw new ResponseStatusException(BAD_REQUEST, "Unknown restaurant");
        }

        // The unique index arbitrates races. A new statement sees the winner's committed row.
        boolean created = orders.insert(UUID.randomUUID(), customer, key, fingerprint, request);
        var order = orders.lockByKey(customer, key);
        if (!order.fingerprint().equals(fingerprint)) {
            throw new ResponseStatusException(CONFLICT, "Idempotency-Key already used with a different order");
        }
        return new Placement(orders.response(order), created);
    }

    private String fingerprint(CreateOrderRequest request) {
        try {
            byte[] bytes = mapper.writeValueAsBytes(request);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException | JsonProcessingException ex) {
            throw new IllegalStateException("Cannot fingerprint order", ex);
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OrderResponse get(UUID id, Actor actor) {
        var order = orders.find(id);
        actor.requireOwner(order);
        return orders.response(order);
    }

    @Transactional
    public OrderResponse change(UUID id, Actor actor, OrderStatus next) {
        var order = orders.lock(id);
        boolean delivering = next == OrderStatus.PICKED_UP || next == OrderStatus.DELIVERED;
        UUID rider = delivering || next == OrderStatus.CANCELLED ? tracking.facts(id).rider() : null;
        boolean assigned = delivering && actor.role() == Role.RIDER && actor.id().equals(rider);
        if (!assigned) actor.requireOwner(order);
        if (!assigned && next != OrderStatus.CANCELLED && actor.role() != Role.RESTAURANT) {
            throw new ResponseStatusException(FORBIDDEN, "Only the owning restaurant can advance this order");
        }
        boolean batchCancellation = next == OrderStatus.CANCELLED && order.status() == OrderStatus.READY
                && rider != null && dispatch.lockBatchMember(id);
        if (!batchCancellation && !order.status().allows(next)) {
            throw new ResponseStatusException(CONFLICT, "Cannot change " + order.status() + " to " + next);
        }
        if (next == OrderStatus.ACCEPTED && !orders.isPaid(id)) {
            throw new ResponseStatusException(CONFLICT, "Successful payment required before acceptance");
        }
        orders.changeStatus(id, next, actor.id());
        dispatch.statusChanged(id, next);
        if (next == OrderStatus.ACCEPTED || next == OrderStatus.PICKED_UP) tracking.captureDeadline(id);
        events.publishEvent(new TrackingNotice(id, rider, switch (next) {
            case PICKED_UP -> TrackingNotice.Type.ORDER_PICKED_UP;
            case DELIVERED -> TrackingNotice.Type.ORDER_DELIVERED;
            case CANCELLED -> TrackingNotice.Type.ORDER_CANCELLED;
            default -> TrackingNotice.Type.ORDER_STATUS_CHANGED;
        }));
        return orders.response(orders.find(id));
    }
}
