package in.tomato.live.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class SupportController {
    private final SupportService service;

    public record Question(@JsonProperty("order_id") @NotNull @Schema(description = "Your checkout UUID") UUID order,
                           @NotBlank @Size(max = 500) @Schema(example = "Why is my order late?") String question) {}

    @PostMapping("/api/support/ask")
    @Operation(summary = "Ask Tomato Support Agent about your own order",
            description = "Customer only. AI_TOOL_CALL requires a verified tool call. GROUNDED_FALLBACK uses the "
                    + "same authorized order facts when the model is unavailable or returns an unsupported answer.")
    @ApiResponse(responseCode = "200", description = "Verified order facts and answer", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Missing order or invalid question")
    @ApiResponse(responseCode = "401", description = "Invalid JWT")
    @ApiResponse(responseCode = "403", description = "Only the ordering customer may ask")
    @ApiResponse(responseCode = "404", description = "Unknown order")
    @ApiResponse(responseCode = "429", description = "Too many questions")
    public SupportService.Answer ask(@Valid @RequestBody Question question, @AuthenticationPrincipal Jwt jwt) {
        var context = service.authorize(UUID.fromString(jwt.getSubject()), question.order());
        return service.answer(context, question.question());
    }
}
