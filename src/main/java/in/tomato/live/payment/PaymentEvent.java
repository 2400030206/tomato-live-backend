package in.tomato.live.payment;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.util.UUID;

public record PaymentEvent(
        @Schema(example = "evt_42") @NotNull @Pattern(regexp = "[!-~]{1,128}") String id,
        @Schema(allowableValues = "payment.succeeded")
        @NotNull @Pattern(regexp = "payment\\.succeeded") String type,
        @NotNull @Valid Data data) {

    public record Data(
            @JsonProperty("order_id") @NotNull UUID orderId,
            @Schema(example = "150.00", description = "Exact order total in the same units")
            @NotNull @Positive @Digits(integer = 12, fraction = 2) BigDecimal amount) {}
}
