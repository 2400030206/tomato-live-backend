package in.tomato.live.eta;

import in.tomato.live.order.OrderStatus;
import in.tomato.live.rider.Coordinates;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

@Service
public class EtaService {
    private final double speed;
    private final double roadFactor;
    private final int prep;
    private final int pickup;
    private final int delivery;

    public EtaService(@Value("${tomato.eta.speed}") double speed,
                      @Value("${tomato.eta.road-factor}") double roadFactor,
                      @Value("${tomato.eta.preparation}") int prep,
                      @Value("${tomato.eta.pickup}") int pickup,
                      @Value("${tomato.eta.delivery}") int delivery) {
        if (!(speed > 0) || !Double.isFinite(speed) || !(roadFactor >= 1) || !Double.isFinite(roadFactor)
                || prep < 0 || pickup < 0 || delivery < 0) {
            throw new IllegalArgumentException("Invalid ETA configuration");
        }
        this.speed = speed;
        this.roadFactor = roadFactor;
        this.prep = prep;
        this.pickup = pickup;
        this.delivery = delivery;
    }

    public record Estimate(Double distanceKm, Integer minutes, String basis) {}
    public record Journey(OrderStatus status, boolean paid, Instant accepted, Coordinates restaurant,
                          Coordinates destination, Coordinates rider, boolean stale) {}

    public static double haversine(Coordinates a, Coordinates b) {
        check(a);
        check(b);
        double lat = Math.toRadians(b.lat() - a.lat()) / 2;
        double lng = Math.toRadians(b.lng() - a.lng()) / 2;
        double h = Math.pow(Math.sin(lat), 2) + Math.cos(Math.toRadians(a.lat()))
                * Math.cos(Math.toRadians(b.lat())) * Math.pow(Math.sin(lng), 2);
        return 12742 * Math.asin(Math.sqrt(Math.clamp(h, 0, 1)));
    }

    private static void check(Coordinates p) {
        if (p == null || p.lat() == null || p.lng() == null ||
                !(Math.abs(p.lat()) <= 90 && Math.abs(p.lng()) <= 180)) {
            throw new IllegalArgumentException("Invalid geographic point");
        }
    }

    public double roadKm(Coordinates a, Coordinates b) {
        return haversine(a, b) * roadFactor;
    }

    public double minutes(double roadKm, int pickups, int drops) {
        return roadKm * 60 / speed + pickup * pickups + delivery * drops;
    }

    public int preparationMinutes() {
        return prep;
    }

    public Estimate estimate(Journey trip, Instant now) {
        var state = trip.status();
        if (state == OrderStatus.CANCELLED) return unavailable("CANCELLED");
        if (state == OrderStatus.DELIVERED) return new Estimate(0.0, 0, "DELIVERED");
        if (state == OrderStatus.PLACED) return unavailable(trip.paid() ? "AWAITING_RESTAURANT" : "PAYMENT_PENDING");
        if (trip.stale()) return unavailable("STALE_RIDER");
        if (trip.destination() == null) return unavailable("MISSING_DESTINATION");
        if (state == OrderStatus.PICKED_UP) {
            if (trip.rider() == null) return unavailable("NO_RIDER_POSITION");
            double km = roadKm(trip.rider(), trip.destination());
            return calculated(km, minutes(km, 0, 1), "IN_TRANSIT");
        }
        if (trip.restaurant() == null) return unavailable("MISSING_PICKUP");
        double km = roadKm(trip.restaurant(), trip.destination());
        if (state == OrderStatus.ACCEPTED) {
            if (trip.accepted() == null) return unavailable("MISSING_ACCEPTANCE_TIME");
            double remaining = Math.max(0, prep - Duration.between(trip.accepted(), now).toSeconds() / 60.0);
            return calculated(km, remaining + minutes(km, 1, 1), "PARTIAL_PREPARATION_AND_DELIVERY");
        }
        if (trip.rider() != null) km += roadKm(trip.rider(), trip.restaurant());
        return calculated(km, minutes(km, 1, 1), trip.rider() == null ? "PARTIAL_AWAITING_RIDER" : "TO_PICKUP");
    }

    public Estimate calculated(double km, double minutes, String basis) {
        return new Estimate(Math.round(km * 1000) / 1000.0, (int) Math.ceil(Math.max(0, minutes)), basis);
    }

    private Estimate unavailable(String reason) {
        return new Estimate(null, null, reason);
    }
}
