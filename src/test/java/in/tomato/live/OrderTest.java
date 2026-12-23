package in.tomato.live;

import in.tomato.live.account.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class OrderTest extends CheckoutApiTest {
    @Test
    void shortFingerprintsCannotBeSilentlyPadded() throws Exception {
        UUID order = placed();
        assertThatThrownBy(() -> jdbc.update("UPDATE orders SET request_fingerprint = ? WHERE id = ?",
                "a".repeat(63), order)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT request_fingerprint FROM orders WHERE id = ?", String.class, order))
                .matches("[0-9a-f]{64}");
    }

    @Test
    void duplicateRetriesReturnTheSameOrderAndChangedPayloadsConflict() throws Exception {
        var key = randomValue();
        var original = body(place(customer, key, request).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PLACED")).andExpect(jsonPath("$.paid").value(false))
                .andExpect(jsonPath("$.total").value(150.0)).andExpect(jsonPath("$.history.length()").value(1))
                .andExpect(jsonPath("$.history[0].changed_by").value(customer.id().toString())));
        var same = Map.of("items", List.of(Map.of("unit_price", 75.0, "quantity", 2, "name", "Dosa")),
                "restaurant_id", restaurant.id(), "delivery_address", "Gate 2", "total", 150);
        assertThat(body(place(customer, key, same).andExpect(status().isOk())
                .andExpect(header().doesNotExist("Location")))).isEqualTo(original);
        var changed = new HashMap<>(request);
        changed.put("delivery_address", "Gate 1");
        place(customer, key, changed).andExpect(status().isConflict());
        place(customer, key, Map.of("restaurant_id", restaurant.id(), "total", 151))
                .andExpect(status().isConflict());
        var another = body(place(actor(Role.CUSTOMER), key, request).andExpect(status().isCreated()));
        assertThat(another.get("id")).isNotEqualTo(original.get("id"));
        assertThat(body(place(customer, key, request))).isEqualTo(original);
    }

    @Test
    void invalidRequestCannotReserveAKey() throws Exception {
        var key = randomValue();
        mvc.perform(post(ORDERS).header("Authorization", customer.bearer())
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(request)))
                .andExpect(status().isBadRequest());
        for (String badKey : List.of("", " ", "a,b", "x".repeat(129))) {
            place(customer, badKey, request).andExpect(status().isBadRequest());
        }
        for (Object invalid : List.of(
                Map.of("restaurant_id", customer.id(), "total", 150),
                Map.of("restaurant_id", restaurant.id()),
                Map.of("restaurant_id", restaurant.id(), "items", List.of()),
                Map.of("restaurant_id", restaurant.id(), "total", -1),
                Map.of("restaurant_id", restaurant.id(), "total", 1.111),
                Map.of("restaurant_id", restaurant.id(), "items", request.get("items"), "total", 100),
                Map.of("restaurant_id", restaurant.id(), "items",
                        List.of(Map.of("name", "Dosa", "quantity", 0, "unit_price", 75))))) {
            place(customer, key, invalid).andExpect(status().isBadRequest());
        }
        place(customer, key, Map.of("restaurant_id", restaurant.id(), "total", 2.55))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.total").value(2.55));
    }

    @Test
    void unexpectedOrAmbiguousOrderFieldsAreRejectedBeforeFingerprinting() throws Exception {
        var key = randomValue();
        String order = json.writeValueAsString(request);
        for (String invalid : List.of(order + "{}", order.replace("\"quantity\":2", "\"quantity\":1,\"quantity\":2"),
                order.replace("Gate 2", "Gate\\u00002"), order.replace("\"items\"", "\"paid\":true,\"items\""))) {
            mvc.perform(post(ORDERS).header("Authorization", customer.bearer()).header("Idempotency-Key", key)
                    .contentType(APPLICATION_JSON).content(invalid)).andExpect(status().isBadRequest());
        }
        place(customer, key, request).andExpect(status().isCreated());
    }

    @Test
    void jwtRoleAndOrderOwnershipAreRequired() throws Exception {
        var id = placed();
        mvc.perform(get(ORDERS + "/" + id)).andExpect(status().isUnauthorized());
        postJson(ORDERS, request).andExpect(status().isUnauthorized());
        place(restaurant, randomValue(), request).andExpect(status().isForbidden());
        for (var outsider : List.of(actor(Role.CUSTOMER), actor(Role.RESTAURANT), actor(Role.RIDER))) {
            read(outsider, id).andExpect(status().isForbidden());
            change(outsider, id, "CANCELLED").andExpect(status().isForbidden());
            change(outsider, id, "ACCEPTED").andExpect(status().isForbidden());
        }
        read(customer, UUID.randomUUID()).andExpect(status().isNotFound());
        change(customer, id, "ACCEPTED").andExpect(status().isForbidden());
        read(restaurant, id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PLACED"));
    }

    @Test
    void onlyTheRestaurantCanAdvanceAPaidOrderInSequence() throws Exception {
        UUID id = placed();
        change(restaurant, id, "SENT").andExpect(status().isBadRequest());
        change(restaurant, id, "ACCEPTED").andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Successful payment required before acceptance"));
        pay(id);
        change(restaurant, id, "READY").andExpect(status().isConflict());
        change(customer, id, "ACCEPTED").andExpect(status().isForbidden());
        var path = List.of("PLACED", "ACCEPTED", "READY", "PICKED_UP", "DELIVERED");
        for (String next : path.subList(1, path.size())) {
            change(restaurant, id, next).andExpect(status().isOk()).andExpect(jsonPath("$.status").value(next));
            change(restaurant, id, next).andExpect(status().isConflict());
            change(restaurant, id, "PLACED").andExpect(status().isConflict());
            if (!next.equals("ACCEPTED")) {
                change(customer, id, "CANCELLED").andExpect(status().isConflict());
            }
        }
        var result = read(customer, id).andExpect(status().isOk()).andExpect(jsonPath("$.paid").value(true))
                .andExpect(jsonPath("$.history[4].changed_by").value(restaurant.id().toString()))
                .andExpect(jsonPath("$.history[4].changed_at").exists());
        assertThat(body(result).get("history")).extracting(entry -> entry.get("status").asText())
                .containsExactlyElementsOf(path);
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"CUSTOMER", "RESTAURANT"})
    void eitherOwnerMayCancelBeforeReadyAndCancelledIsFinal(Role role) throws Exception {
        var owner = role == Role.CUSTOMER ? customer : restaurant;
        UUID before = placed();
        change(owner, before, "CANCELLED").andExpect(status().isOk());
        signed(event(before, randomValue(), "150")).andExpect(status().isConflict());
        UUID after = placed();
        pay(after);
        change(restaurant, after, "ACCEPTED").andExpect(status().isOk());
        change(owner, after, "CANCELLED").andExpect(status().isOk())
                .andExpect(jsonPath("$.history[2].changed_by").value(owner.id().toString()))
                .andExpect(jsonPath("$.paid").value(true));
        for (UUID id : List.of(before, after)) {
            change(restaurant, id, "ACCEPTED").andExpect(status().isConflict());
            change(owner, id, "CANCELLED").andExpect(status().isConflict());
            read(customer, id).andExpect(jsonPath("$.status").value("CANCELLED"));
        }
    }
}
