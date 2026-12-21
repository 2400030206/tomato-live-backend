package in.tomato.live;

import com.fasterxml.jackson.databind.JsonNode;
import in.tomato.live.account.Role;
import in.tomato.live.evaluation.EvaluationController;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.context.TestPropertySource;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties = "ENABLE_EVAL_HOOKS=true")
class EvaluationTest extends ApiTest {
    private static final String ACTORS = "/api/eval/actors";

    @Test
    void actorHookIsOptIn() {
        new ApplicationContextRunner().withUserConfiguration(EvaluationController.class)
                .run(context -> assertThat(context).doesNotHaveBean(EvaluationController.class));
    }

    @Test
    void enabledActorHookDocumentsTheExpectedRequestFields() throws Exception {
        var spec = body(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/eval/actors'].post").exists()));
        var request = spec.at("/components/schemas/ActorRequest");
        assertThat(request.path("properties").properties()).extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("riders", "restaurants", "customers", "near", "rider_capacity");
        assertThat(request.at("/properties/rider_capacity/type").asText()).isEqualTo("integer");
    }

    @Test
    void createsExactlyTheRequestedActorsAndAcceptsAllReturnedTokens() throws Exception {
        var request = Map.of("riders", 2, "restaurants", 1, "customers", 3, "rider_capacity", 2,
                "near", Map.of("lat", 17.385, "lng", 78.4867));
        var response = body(postJson(ACTORS, request).andExpect(status().isOk()));
        assertThat(response.size()).isEqualTo(3);
        var ids = new HashSet<UUID>();
        verifyGroup(response.get("riders"), Role.RIDER, 2, ids);
        verifyGroup(response.get("restaurants"), Role.RESTAURANT, 1, ids);
        verifyGroup(response.get("customers"), Role.CUSTOMER, 3, ids);
    }

    private void verifyGroup(JsonNode actors, Role role, int count, Set<UUID> ids) throws Exception {
        assertThat(actors.isArray()).isTrue();
        assertThat(actors.size()).isEqualTo(count);
        for (var actor : actors) {
            UUID id = UUID.fromString(actor.get("id").asText());
            assertThat(ids.add(id)).isTrue();
            assertThat(actor.size()).isEqualTo(role == Role.RIDER ? 3 : 2);
            var account = accounts.findById(id).orElseThrow();
            assertThat(account.getEmail()).isNull();
            assertThat(account.getPasswordHash()).isNull();
            assertThat(account.getRole()).isEqualTo(role);
            if (role == Role.RIDER) {
                assertThat(actor.get("capacity").intValue()).isEqualTo(2);
                var rider = profiles.findById(id).orElseThrow();
                assertThat(rider.isOnline()).isTrue();
                assertThat(rider.getCapacity()).isEqualTo(2);
                assertThat(rider.getLatitude()).isEqualTo(17.385);
                assertThat(rider.getLongitude()).isEqualTo(78.4867);
            }

            String bearer = "Bearer " + actor.get("token").asText();
            mvc.perform(get("/api/auth/me").header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(id.toString()))
                    .andExpect(jsonPath("$.role").value(role.name()));
            mvc.perform(get(ADMIN).header("Authorization", bearer))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void zeroCountsReturnEmptyArrays() throws Exception {
        var request = Map.of("riders", 0, "restaurants", 0, "customers", 1, "rider_capacity", 1,
                "near", Map.of("lat", 0, "lng", 0));
        postJson(ACTORS, request).andExpect(status().isOk())
                .andExpect(jsonPath("$.riders").isEmpty())
                .andExpect(jsonPath("$.restaurants").isEmpty())
                .andExpect(jsonPath("$.customers.length()").value(1));
    }

    @Test
    void invalidBatchesAreRejectedBeforeWritingAccounts() throws Exception {
        long before = accounts.count();
        postJson(ACTORS, Map.of("riders", -1, "restaurants", 1001, "customers", 1, "rider_capacity", 0,
                "near", Map.of("lat", -91, "lng", 181)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.riders").exists())
                .andExpect(jsonPath("$.errors.restaurants").exists())
                .andExpect(jsonPath("$.errors.riderCapacity").exists())
                .andExpect(jsonPath("$.errors['near.lat']").exists())
                .andExpect(jsonPath("$.errors['near.lng']").exists());
        postJson(ACTORS, Map.of("riders", 1.5, "restaurants", 0, "customers", 1, "rider_capacity", 1,
                "near", Map.of("lat", 0, "lng", 0))).andExpect(status().isBadRequest());
        postJson(ACTORS, Map.of()).andExpect(status().isBadRequest());
        assertThat(accounts.count()).isEqualTo(before);
    }
}
