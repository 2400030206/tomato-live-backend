package in.tomato.live.rider;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

// Redis GEO uses the Web Mercator latitude range.
public record Coordinates(
        @JsonAlias("latitude") @NotNull @DecimalMin("-85.05112878") @DecimalMax("85.05112878") Double lat,
        @JsonAlias("longitude") @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
}
