package in.tomato.live.rider;

import com.fasterxml.jackson.annotation.JsonProperty;
import in.tomato.live.dispatch.DispatchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping(path = "/api/riders/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "401", description = "Missing or invalid bearer token")
@ApiResponse(responseCode = "403", description = "Only the named rider can perform this operation")
@RequiredArgsConstructor
public class RiderController {
    private final RiderLocationService locations;
    private final DispatchService dispatch;

    public record Heartbeat(@JsonProperty("last_seen_at") Instant lastSeenAt) {}
    public record Offers(List<DispatchService.Offer> offers) {}

    @PostMapping(path = "/location", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Report the rider's current coordinates every five seconds")
    @ApiResponse(responseCode = "200", description = "Heartbeat recorded", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Missing or invalid coordinates")
    public Heartbeat report(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
                            @Valid @RequestBody Coordinates location) {
        verifyOwner(id, jwt);
        return new Heartbeat(locations.report(id, location));
    }

    @GetMapping("/offers")
    @Operation(summary = "List the rider's pending, unexpired delivery offers")
    @ApiResponse(responseCode = "200", description = "Available offers", useReturnTypeSchema = true)
    public Offers offers(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        verifyOwner(id, jwt);
        return new Offers(dispatch.pending(id));
    }

    @PostMapping("/offers/{offerId}/accept")
    @Operation(summary = "Accept before the 30-second deadline while online")
    @ApiResponse(responseCode = "200", description = "Assigned delivery", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "404", description = "Offer does not belong to this rider")
    @ApiResponse(responseCode = "409", description = "Expired, unavailable or offline")
    public DispatchService.Offer accept(@PathVariable UUID id, @PathVariable long offerId,
                                        @AuthenticationPrincipal Jwt jwt) {
        verifyOwner(id, jwt);
        return dispatch.accept(id, offerId);
    }

    private static void verifyOwner(UUID rider, Jwt jwt) {
        if (!rider.toString().equals(jwt.getSubject())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Rider identity does not match");
        }
    }
}
