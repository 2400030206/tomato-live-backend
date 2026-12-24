package in.tomato.live.order;

import in.tomato.live.account.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping(path = "/api/orders", produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class OrderController {
    private final OrderService orders;

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Place an order as a customer",
            description = "Send restaurant_id and items or total. A retry with the same key and normalized "
                    + "payload returns the current order, including any subsequent status changes.")
    @ApiResponse(responseCode = "201", description = "Order created", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", description = "Matching retry", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Invalid key, restaurant, items or total")
    @ApiResponse(responseCode = "401", description = "Missing or invalid bearer token")
    @ApiResponse(responseCode = "403", description = "Customer token required")
    @ApiResponse(responseCode = "409", description = "Key reused for a different order")
    public ResponseEntity<OrderResponse> place(@AuthenticationPrincipal Jwt jwt,
            @Parameter(example = "checkout-42", description = "1 to 128 visible ASCII characters excluding comma")
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody CreateOrderRequest request) {
        var result = orders.place(UUID.fromString(jwt.getSubject()), key, request);
        if (result.created()) {
            return ResponseEntity.created(URI.create("/api/orders/" + result.order().id())).body(result.order());
        }
        return ResponseEntity.ok(result.order());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Read your order, payment flag and status history",
            description = "Only the ordering customer and the named restaurant can read the order.")
    @ApiResponse(responseCode = "200", description = "Current order", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "Missing or invalid bearer token")
    @ApiResponse(responseCode = "403", description = "Wrong owner or role")
    @ApiResponse(responseCode = "404", description = "Unknown order")
    public OrderResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return orders.get(id, actor(jwt));
    }

    public record StatusRequest(@Schema(example = "ACCEPTED") @NotNull OrderStatus status) {}

    @PostMapping(path = "/{id}/status", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Advance or cancel an order",
            description = "The restaurant advances a paid order one step at a time from PLACED to ACCEPTED, "
                    + "READY, PICKED_UP and DELIVERED. READY queues asynchronous dispatch. "
                    + "The assigned rider may record pickup and delivery. Either owner can cancel PLACED, "
                    + "ACCEPTED or an uncollected member of a confirmed two-order batch.")
    @ApiResponse(responseCode = "200", description = "Updated order", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Invalid status")
    @ApiResponse(responseCode = "401", description = "Missing or invalid bearer token")
    @ApiResponse(responseCode = "403", description = "Wrong owner or role")
    @ApiResponse(responseCode = "404", description = "Unknown order")
    @ApiResponse(responseCode = "409", description = "Illegal transition or unpaid acceptance")
    public OrderResponse change(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
                                @Valid @RequestBody StatusRequest request) {
        return orders.change(id, actor(jwt), request.status());
    }

    private static OrderService.Actor actor(Jwt jwt) {
        return new OrderService.Actor(UUID.fromString(jwt.getSubject()), Role.valueOf(jwt.getClaimAsString("role")));
    }
}
