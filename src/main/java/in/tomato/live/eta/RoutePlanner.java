package in.tomato.live.eta;

import in.tomato.live.order.OrderStatus;
import in.tomato.live.rider.Coordinates;
import in.tomato.live.tracking.OrderFacts;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class RoutePlanner {
    public enum Decision { ORDINARY, PAIR, INCOMPATIBLE }
    private final EtaService eta;
    private final boolean enabled;
    private final int maximum;
    private final double pickupKm;
    private final double dropKm;
    private final double extraKm;
    private final int extraMinutes;

    public RoutePlanner(EtaService eta, @Value("${BATCHING_ENABLED:true}") boolean enabled,
                        @Value("${BATCH_MAX_ORDERS:2}") int maximum,
                        @Value("${BATCH_MAX_PICKUP_DISTANCE_KM:1.5}") double pickupKm,
                        @Value("${BATCH_MAX_DROPOFF_DISTANCE_KM:3}") double dropKm,
                        @Value("${BATCH_MAX_EXTRA_DISTANCE_KM:2}") double extraKm,
                        @Value("${BATCH_MAX_EXTRA_MINUTES:8}") int extraMinutes) {
        this.eta = eta;
        this.enabled = enabled;
        this.maximum = Math.clamp(maximum, 1, 2);
        this.pickupKm = pickupKm;
        this.dropKm = dropKm;
        this.extraKm = extraKm;
        this.extraMinutes = extraMinutes;
    }

    private record Stop(UUID order, Coordinates point, boolean pickup) {}
    private record Path(double km, double minutes) {}
    private record Option(Path first, Path second) {
        double distance() { return Math.max(first.km(), second.km()); }
    }

    public Decision assess(Coordinates rider, OrderFacts incoming, List<OrderFacts> workload, Instant now) {
        if (workload.isEmpty() || !enabled) return Decision.ORDINARY;
        if (!routable(incoming)) {
            // An ordinary order cannot be added to a confirmed pair, even with spare capacity.
            return workload.stream().anyMatch(a -> a.batchPartner() != null
                    && workload.stream().anyMatch(b -> b.id().equals(a.batchPartner())))
                    ? Decision.INCOMPATIBLE : Decision.ORDINARY;
        }
        if (workload.size() >= maximum) return Decision.INCOMPATIBLE;
        var first = workload.getFirst();
        // Missing coordinates preserve ordinary capacity-based dispatch, never a fabricated route.
        if (!routable(first)) return Decision.ORDINARY;
        if (rider == null || incoming.status() != OrderStatus.READY ||
                (first.status() != OrderStatus.READY && first.status() != OrderStatus.PICKED_UP)
                || EtaService.haversine(first.pickup(), incoming.pickup()) > pickupKm
                || (first.status() == OrderStatus.PICKED_UP
                    && EtaService.haversine(rider, incoming.pickup()) > pickupKm)
                || EtaService.haversine(first.destination(), incoming.destination()) > dropKm) {
            return Decision.INCOMPATIBLE;
        }
        // Opposite directions can pass the proximity test on very short trips.
        if (opposite(first, incoming)) return Decision.INCOMPATIBLE;
        boolean compatible = options(rider, first, incoming).stream().anyMatch(o ->
                withinBudget(o.first(), rider, first, now) && withinBudget(o.second(), rider, incoming, now));
        return compatible ? Decision.PAIR : Decision.INCOMPATIBLE;
    }

    private boolean opposite(OrderFacts a, OrderFacts b) {
        double longitudeScale = Math.cos(Math.toRadians(a.pickup().lat()));
        double ax = (a.destination().lng() - a.pickup().lng()) * longitudeScale;
        double bx = (b.destination().lng() - b.pickup().lng()) * longitudeScale;
        double ay = a.destination().lat() - a.pickup().lat();
        double by = b.destination().lat() - b.pickup().lat();
        return ax * bx + ay * by < 0;
    }

    private boolean routable(OrderFacts order) {
        return order.pickup() != null && order.destination() != null;
    }

    private boolean withinBudget(Path path, Coordinates rider, OrderFacts o, Instant now) {
        Path direct = travel(rider, stops(o), o.id());
        return path.km() - direct.km() <= extraKm && path.minutes() - direct.minutes() <= extraMinutes
                && (o.deadline() == null || !now.plusSeconds((long) Math.ceil(path.minutes() * 60))
                        .isAfter(o.deadline().plusSeconds(extraMinutes * 60L)));
    }

    public Optional<EtaService.Estimate> pairedEta(Coordinates rider, OrderFacts own, OrderFacts other, Instant now) {
        if (rider == null || !routable(own) || !routable(other)) return Optional.empty();
        // Stable ordering ensures two independent snapshots choose the same route even on ties.
        boolean first = own.id().compareTo(other.id()) < 0;
        var a = first ? own : other;
        var b = first ? other : own;
        return options(rider, a, b).stream()
                .min(Comparator.comparing((Option o) ->
                        !withinBudget(o.first(), rider, a, now) || !withinBudget(o.second(), rider, b, now))
                        .thenComparingDouble(Option::distance)
                        .thenComparingDouble(o -> o.first().minutes() + o.second().minutes()))
                .map(o -> first ? o.first() : o.second())
                .map(p -> eta.calculated(p.km(), p.minutes(), "BATCH_ROUTE"));
    }

    private List<Stop> stops(OrderFacts order) {
        var drop = new Stop(order.id(), order.destination(), false);
        if (order.status() == OrderStatus.PICKED_UP) return List.of(drop);
        return List.of(new Stop(order.id(), order.pickup(), true), drop);
    }

    private List<Option> options(Coordinates rider, OrderFacts first, OrderFacts second) {
        var paths = new ArrayList<List<Stop>>();
        interleave(stops(first), stops(second), new ArrayList<>(), paths);
        return paths.stream().map(path -> new Option(travel(rider, path, first.id()),
                travel(rider, path, second.id()))).toList();
    }

    // At most six interleavings of two ordered pickup/drop pairs.
    private void interleave(List<Stop> a, List<Stop> b, List<Stop> path, List<List<Stop>> options) {
        if (a.isEmpty() && b.isEmpty()) {
            options.add(List.copyOf(path));
            return;
        }
        if (!a.isEmpty()) {
            path.add(a.getFirst());
            interleave(a.subList(1, a.size()), b, path, options);
            path.removeLast();
        }
        if (!b.isEmpty()) {
            path.add(b.getFirst());
            interleave(a, b.subList(1, b.size()), path, options);
            path.removeLast();
        }
    }

    private Path travel(Coordinates from, List<Stop> stops, UUID until) {
        double km = 0;
        int pickups = 0;
        int drops = 0;
        for (var stop : stops) {
            km += eta.roadKm(from, stop.point());
            from = stop.point();
            if (stop.pickup()) pickups++;
            else if (stop.order().equals(until)) {
                return new Path(km, eta.minutes(km, pickups, drops + 1));
            } else drops++;
        }
        throw new IllegalArgumentException("Missing route destination");
    }
}
