package in.tomato.live.restaurant;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

public record RestaurantResponse(
        @Schema(description = "Use this UUID as restaurant_id when placing an order") UUID id,
        @Schema(example = "Paradise Biryani") String name) {
}
