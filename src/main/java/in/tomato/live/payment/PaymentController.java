package in.tomato.live.payment;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Validator;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.UUID;

@RestController
public class PaymentController {
    private static final int MAX_BODY_BYTES = 16 * 1024;
    private final WebhookVerifier verifier;
    private final PaymentService payments;
    private final ObjectReader reader;
    private final Validator validator;

    PaymentController(WebhookVerifier verifier, PaymentService payments, ObjectMapper mapper, Validator validator) {
        this.verifier = verifier;
        this.payments = payments;
        this.validator = validator;
        reader = mapper.readerFor(PaymentEvent.class)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    public record Receipt(UUID id, boolean paid) {}

    @PostMapping(path = "/api/payments/webhook", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Record a signed payment.succeeded event",
            description = "Sign the Unix timestamp, a period and the exact body bytes with HMAC-SHA256. "
                    + "Allow up to 300 seconds of clock skew. Only PLACED orders can be paid.",
            requestBody = @RequestBody(required = true, content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = PaymentEvent.class))))
    @ApiResponse(responseCode = "200", description = "Payment recorded for the returned order ID", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Invalid event or incorrect amount")
    @ApiResponse(responseCode = "401", description = "Missing, invalid or expired signature")
    @ApiResponse(responseCode = "404", description = "Unknown order")
    @ApiResponse(responseCode = "409", description = "Duplicate event, already paid or no longer payable")
    @ApiResponse(responseCode = "413", description = "Body exceeds 16 KiB")
    @ApiResponse(responseCode = "503", description = "No webhook key configured")
    public Receipt receive(HttpServletRequest request,
            @Parameter(required = true, description = "t=<Unix seconds>,v1=<64 hexadecimal digits>")
            @RequestHeader(value = "X-Signature", required = false) String signature) throws IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Payment event too large");
        }
        var signedAt = verifier.verify(signature, body);
        PaymentEvent event;
        try {
            event = reader.readValue(body);
        } catch (IOException ex) {
            throw invalidEvent();
        }
        if (event == null || !validator.validate(event).isEmpty()) {
            throw invalidEvent();
        }
        payments.recordSuccess(event, signedAt);
        return new Receipt(event.data().orderId(), true);
    }

    private static ResponseStatusException invalidEvent() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid payment event");
    }
}
