package in.tomato.live.admin;

import in.tomato.live.dispatch.SurgeService;
import in.tomato.live.tracking.DelayService;
import in.tomato.live.tracking.TrackingService;
import in.tomato.live.tracking.TrackingStreams;
import io.micrometer.core.instrument.MeterRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/admin")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "200", description = "Current operational metrics", useReturnTypeSchema = true)
@ApiResponse(responseCode = "401", description = "Missing or invalid JWT")
@ApiResponse(responseCode = "403", description = "ADMIN role required")
@RequiredArgsConstructor
public class AdminController {
    private final JdbcTemplate jdbc;
    private final TrackingService tracking;
    private final TrackingStreams streams;
    private final SurgeService surge;
    private final MeterRegistry metrics;

    @GetMapping("/dashboard")
    @Operation(summary = "ADMIN order and delivery totals", description = "Shared database counts plus instance-local metrics")
    public Map<String, Object> dashboard() {
        var response = new LinkedHashMap<>(jdbc.queryForMap("""
                SELECT count(*) AS total_orders,
                    count(*) FILTER (WHERE status IN ('PLACED','ACCEPTED')) AS pending_orders,
                    count(*) FILTER (WHERE status = 'READY') AS ready_orders,
                    count(*) FILTER (WHERE status = 'PICKED_UP') AS active_deliveries,
                    count(*) FILTER (WHERE status = 'DELIVERED') AS delivered_orders,
                    count(*) FILTER (WHERE status = 'CANCELLED') AS cancelled_orders
                FROM orders
                """));
        var demand = surge.measure();
        response.put("online_riders", demand.onlineRiders());
        response.put("offline_riders", demand.offlineRiders());
        response.put("available_capacity", demand.availableCapacity());
        response.put("surge_level", demand.surgeLevel());
        response.put("dispatch", dispatch());
        response.put("instance", local());
        return response;
    }

    @GetMapping("/dispatch/stats")
    @Operation(summary = "ADMIN assignment and delivery performance", description = "Durations in seconds, null without observations")
    public Map<String, Object> dispatch() {
        return jdbc.queryForMap("""
                SELECT count(*) FILTER (WHERE state = 'PENDING' AND expires_at > statement_timestamp()) AS active_offers,
                    count(*) FILTER (WHERE state = 'EXPIRED' OR (state = 'PENDING' AND expires_at <= statement_timestamp())) AS expired_offers,
                    count(*) FILTER (WHERE state = 'ACCEPTED') AS active_assignments,
                    count(batch_partner_order_id) AS successful_batch_pairs,
                    (SELECT avg(extract(epoch FROM first_offer - h.changed_at))
                       FROM (SELECT order_id, min(offered_at) first_offer FROM delivery_offers GROUP BY order_id) firsts
                       JOIN order_status_history h ON h.order_id = firsts.order_id AND h.status = 'READY') AS avg_dispatch_seconds,
                    (SELECT avg(extract(epoch FROM d.changed_at - p.changed_at)) FROM order_status_history p
                       JOIN order_status_history d ON d.order_id = p.order_id AND d.status = 'DELIVERED'
                       WHERE p.status = 'PICKED_UP') AS avg_delivery_seconds
                FROM delivery_offers
                """);
    }

    @GetMapping("/delays")
    @Operation(summary = "ADMIN live delay classifications", description = "One primary reason per open order. "
            + "Unknown and on-time orders do not contribute to total_delayed_orders.")
    public Map<String, Long> delays() {
        var counts = tracking.delayCounts();
        Map<String, Long> result = new LinkedHashMap<>();
        long delayed = 0;
        for (var reason : DelayService.Reason.values()) {
            long count = counts.getOrDefault(reason, 0L);
            result.put(reason.name().toLowerCase(Locale.ROOT), count);
            if (reason != DelayService.Reason.NO_DELAY && reason != DelayService.Reason.UNKNOWN) delayed += count;
        }
        result.put("total_delayed_orders", delayed);
        return result;
    }

    @GetMapping("/surge")
    @Operation(summary = "ADMIN current demand and free slots", description = "A null ratio means no available capacity")
    public SurgeService.Demand surge() {
        return surge.measure();
    }

    @GetMapping("/tracking/stats")
    @Operation(summary = "ADMIN instance-local tracking, model and throttling counters")
    public Map<String, Object> local() {
        var configured = metrics.find("tomato.ai.configured").gauge();
        return Map.of("scope", "instance", "active_sse_connections", streams.size(),
                "ai_configured", configured != null && configured.value() == 1,
                "ai_requests", count("tomato.ai.requests"), "ai_fallbacks", count("tomato.ai.fallbacks"),
                "ai_successes", count("tomato.ai.success"), "ai_tool_invocations", count("tomato.ai.tools"),
                "rate_limited_requests", count("tomato.limits.rejected"),
                "limiter_unavailable", count("tomato.limits.unavailable"));
    }

    private long count(String name) {
        return (long) metrics.find(name).counters().stream().mapToDouble(c -> c.count()).sum();
    }
}
