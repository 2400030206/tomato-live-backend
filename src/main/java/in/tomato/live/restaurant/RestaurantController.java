package in.tomato.live.restaurant;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping(path = "/api/restaurants", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
@Tag(name = "restaurant-controller", description = "Use a CUSTOMER JWT to find a restaurant for an order.")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "200", description = "Restaurants in alphabetical order, with UUIDs breaking ties",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                array = @ArraySchema(schema = @Schema(implementation = RestaurantResponse.class)),
                examples = {
                        @ExampleObject(name = "Restaurants", value = """
                                [{"id":"a01f4c82-7208-432c-950e-32f5604d3c90","name":"Paradise Biryani"}]
                                """),
                        @ExampleObject(name = "No results", value = "[]")
                }))
@ApiResponse(responseCode = "401", description = "Missing or invalid bearer token")
@ApiResponse(responseCode = "403", description = "A CUSTOMER token is required")
public class RestaurantController {
    private final RestaurantService restaurants;

    @GetMapping
    @Operation(summary = "Display all restaurants",
            description = "Lists all restaurant IDs and names alphabetically. Use the selected ID as "
                    + "restaurant_id in POST /api/orders.")
    public List<RestaurantResponse> listAllRestaurants() {
        return restaurants.listAll();
    }

    @GetMapping("/search")
    @Operation(summary = "Search restaurants by name",
            description = "Matches any part of the name, ignoring case and surrounding whitespace. "
                    + "No matches return HTTP 200 with an empty array.")
    @ApiResponse(responseCode = "400", description = "The name parameter is missing or blank")
    public List<RestaurantResponse> searchRestaurants(
            @Parameter(description = "Full or partial restaurant name. Must contain a non-whitespace character.",
                    example = "Paradise", schema = @Schema(minLength = 1))
            @RequestParam("name") String name) {
        return restaurants.searchByName(name);
    }
}
