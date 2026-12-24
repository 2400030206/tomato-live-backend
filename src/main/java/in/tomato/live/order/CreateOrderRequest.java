package in.tomato.live.order;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import in.tomato.live.rider.Coordinates;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Schema(description = "Supply a positive total or item lines. If both are present the totals must match.")
public record CreateOrderRequest(
        @JsonProperty("restaurant_id") @NotNull UUID restaurantId,
        @Schema(example = "150.00") @Positive @Digits(integer = 12, fraction = 2) BigDecimal total,
        @Size(min = 1, max = 100) List<@Valid @NotNull Item> items,
        @JsonProperty("delivery_address") @Size(max = 500) @Pattern(regexp = "[^\\x00]*") String deliveryAddress,
        @JsonProperty("delivery_location") @JsonInclude(JsonInclude.Include.NON_NULL)
        @Valid Coordinates deliveryLocation) {

    public record Item(@Schema(example = "Dosa") @NotBlank @Size(max = 120) @Pattern(regexp = "[^\\x00]*") String name,
                       @Schema(example = "2") @NotNull @Min(1) @Max(1000) Integer quantity,
                       @Schema(example = "75.00") @JsonProperty("unit_price") @NotNull @Positive
                       @Digits(integer = 12, fraction = 2) BigDecimal unitPrice) {
    }

    CreateOrderRequest normalized() {
        if (items == null && total == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply items or a total");
        }
        BigDecimal amount = total;
        List<Item> lines = List.of();
        if (items != null) {
            lines = items.stream().map(i -> new Item(i.name(), i.quantity(), i.unitPrice().setScale(2))).toList();
            amount = lines.stream().map(i -> i.unitPrice().multiply(BigDecimal.valueOf(i.quantity())))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (amount.precision() > 14 || (total != null && amount.compareTo(total) != 0)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid order total for the supplied items");
            }
        }
        return new CreateOrderRequest(restaurantId, amount.setScale(2), lines, deliveryAddress, deliveryLocation);
    }
}
