package in.tomato.live.tracking;

import in.tomato.live.limits.RateLimits;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

@RestController
@RequestMapping("/api/orders/{id}")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Invalid order UUID")
@ApiResponse(responseCode = "401", description = "A valid JWT is required")
@ApiResponse(responseCode = "403", description = "Only the ordering customer may track this order")
@ApiResponse(responseCode = "404", description = "Unknown order")
@RequiredArgsConstructor
public class TrackingController {
    private final TrackingService tracking;
    private final TrackingStreams streams;
    private final RateLimits limits;

    @GetMapping(value = "/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Follow your order over SSE", description = "Customer only. Connect with curl -N. "
            + "Each connection receives a current snapshot, live updates and a final event at delivery or cancellation.")
    @ApiResponse(responseCode = "200", description = "Server-sent events", content = @Content(
            mediaType = MediaType.TEXT_EVENT_STREAM_VALUE, schema = @Schema(type = "string"),
            examples = @ExampleObject(value = "id:1\nevent:ORDER_SNAPSHOT\ndata:{\"order_id\":\"7fa8381b-bdea-4c10-8858-4fc00d07b4fe\",\"status\":\"PLACED\",\"eta_minutes\":null}\n\n")))
    @ApiResponse(responseCode = "503", description = "Tracking initialization failed. Reconnect to get the latest snapshot")
    @ApiResponse(responseCode = "429", description = "Connection limit reached. See Retry-After")
    public SseEmitter stream(@Parameter(description = "Order UUID returned by checkout") @PathVariable UUID id,
                             @AuthenticationPrincipal Jwt jwt, HttpServletResponse response) {
        UUID customer = UUID.fromString(jwt.getSubject());
        tracking.owned(id, customer);
        return streams.open(id, customer, limits.lease(customer, response));
    }

    @GetMapping("/tracking")
    @Operation(summary = "Get your latest tracking snapshot", description = "Customer only. A null ETA means "
            + "there is insufficient information or the order is cancelled. See eta_basis for the reason.")
    @ApiResponse(responseCode = "200", description = "Current order, rider freshness and ETA", useReturnTypeSchema = true)
    public TrackingSnapshot snapshot(@Parameter(description = "Order UUID returned by checkout") @PathVariable UUID id,
                                     @AuthenticationPrincipal Jwt jwt) {
        return tracking.owned(id, UUID.fromString(jwt.getSubject()));
    }
}
