package in.tomato.live.evaluation;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record ActorRequest(
        @NotNull @Min(0) @Max(1000) Integer riders,
        @NotNull @Min(0) @Max(1000) Integer restaurants,
        @NotNull @Min(0) @Max(1000) Integer customers,
        @Valid @NotNull Location near,
        @JsonProperty("rider_capacity") @NotNull @Min(1) Integer riderCapacity) {

    public record Location(
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }
}
