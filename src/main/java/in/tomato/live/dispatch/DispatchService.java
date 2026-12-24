package in.tomato.live.dispatch;

import com.fasterxml.jackson.annotation.JsonProperty;
import in.tomato.live.order.OrderRepository;
import in.tomato.live.order.OrderStatus;
import in.tomato.live.rider.RiderGeoIndex;
import in.tomato.live.tracking.TrackingNotice;
import in.tomato.live.tracking.TrackingService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Service
public class DispatchService {
    private final OrderRepository orders;
    private final OfferRepository offers;
    private final DispatchOutbox outbox;
    private final RiderGeoIndex geo;
    private final ApplicationEventPublisher events;
    private final TrackingService tracking;
    private final SurgeService surge;
    private final double defaultLat;
    private final double defaultLng;

    DispatchService(OrderRepository orders, OfferRepository offers, DispatchOutbox outbox, RiderGeoIndex geo,
                    ApplicationEventPublisher events, TrackingService tracking, SurgeService surge,
                    @Value("${tomato.dispatch.pickup-latitude}") double defaultLat,
                    @Value("${tomato.dispatch.pickup-longitude}") double defaultLng) {
        this.orders = orders;
        this.offers = offers;
        this.outbox = outbox;
        this.geo = geo;
        this.events = events;
        this.tracking = tracking;
        this.surge = surge;
        this.defaultLat = defaultLat;
        this.defaultLng = defaultLng;
    }

    public record Offer(@JsonProperty("offer_id") long offerId, @JsonProperty("order_id") UUID orderId) {}

    // OrderService already owns the order lock. READY only records work in this transaction.
    @Transactional(propagation = Propagation.MANDATORY)
    public void statusChanged(UUID order, OrderStatus next) {
        switch (next) {
            case READY -> outbox.enqueue(order);
            case PICKED_UP -> {
                outbox.discard(order);
                offers.release(order, "PENDING", "WITHDRAWN");
                offers.lockAssignedRider(order);
            }
            case DELIVERED -> offers.release(order, "ACCEPTED", "DELIVERED");
            case CANCELLED -> offers.release(order, "ACCEPTED", "WITHDRAWN");
            default -> { }
        }
    }

    @Transactional
    public void consume(long event) {
        var id = outbox.orderFor(event);
        if (id.isEmpty()) {
            return;
        }
        var order = orders.lock(id.get());
        if (!outbox.consume(event) || order.status() != OrderStatus.READY || offers.hasActiveOffer(order.id())) {
            return;
        }
        var point = offers.pickup(order.restaurantId(), defaultLat, defaultLng);
        if (!offers.reserveNearest(order.id(), geo.nearest(point.latitude(), point.longitude()))) {
            outbox.retryLater(order.id(), surge.retryMillis(point));
        } else {
            outbox.matched(order.id());
        }
    }

    @Transactional
    public boolean expireOne() {
        var order = offers.lockNextExpiredOrder();
        if (order.isEmpty()) {
            return false;
        }
        if (offers.release(order.get(), "PENDING", "EXPIRED")) {
            outbox.enqueue(order.get());
        }
        return true;
    }

    public List<Offer> pending(UUID rider) {
        return offers.pending(rider);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockBatchMember(UUID order) {
        return offers.lockBatchMember(order);
    }

    @Transactional
    public Offer accept(UUID rider, long offer) {
        var id = offers.orderFor(rider, offer)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "Offer not found"));
        if (orders.lock(id).status() != OrderStatus.READY || !offers.accept(rider, offer, id)) {
            throw new ResponseStatusException(CONFLICT, "Offer no longer available or rider offline");
        }
        tracking.captureDeadline(id);
        events.publishEvent(new TrackingNotice(id, rider, TrackingNotice.Type.RIDER_ASSIGNED));
        return new Offer(offer, id);
    }
}
