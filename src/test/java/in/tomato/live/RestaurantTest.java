package in.tomato.live;

import in.tomato.live.account.Role;
import in.tomato.live.account.UserAccount;
import in.tomato.live.security.TokenService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties = {"ENABLE_EVAL_HOOKS=false", "tomato.payment-webhook-secret="})
class RestaurantTest extends ApiTest {
    private static final String RESTAURANTS = "/api/restaurants";
    private static final String SEARCH = RESTAURANTS + "/search";

    @Autowired TokenService tokens;

    private String customerToken() {
        return "Bearer " + tokens.issue(accounts.save(UserAccount.evaluationActor(Role.CUSTOMER)));
    }

    @Test
    void customersSeeOnlyRestaurantIdsAndNamesInNameOrder() throws Exception {
        var registered = body(postJson("/api/auth/register", Map.of("name", "Paradise Biryani",
                "email", randomValue() + "@example.test", "password", randomValue(), "role", "RESTAURANT"))
                .andExpect(status().isCreated()));
        var evaluation = accounts.save(UserAccount.evaluationActor(Role.RESTAURANT));
        accounts.save(UserAccount.evaluationActor(Role.RIDER));
        var token = customerToken();

        var results = body(mvc.perform(get(RESTAURANTS).header("Authorization", token))
                .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(evaluation.getId().toString()))
                .andExpect(jsonPath("$[0].name").value(evaluation.getName()))
                .andExpect(jsonPath("$[1].id").value(registered.get("id").asText()))
                .andExpect(jsonPath("$[1].name").value("Paradise Biryani")));
        for (var restaurant : results) {
            assertThat(restaurant.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder("id", "name");
        }
    }

    @Test
    void listingAlwaysReturnsAllRestaurantsAlphabetically() throws Exception {
        accounts.save(new UserAccount("Zest", null, null, Role.RESTAURANT));
        accounts.save(new UserAccount("apple cafe", null, null, Role.RESTAURANT));
        accounts.save(new UserAccount("Paradise Biryani", null, null, Role.RESTAURANT));
        var token = customerToken();
        var all = body(mvc.perform(get(RESTAURANTS).header("Authorization", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].name").value("apple cafe"))
                .andExpect(jsonPath("$[1].name").value("Paradise Biryani"))
                .andExpect(jsonPath("$[2].name").value("Zest")));
        var withOldFilter = body(mvc.perform(get(RESTAURANTS).param("name", "Paradise").header("Authorization", token))
                .andExpect(status().isOk()));
        assertThat(withOldFilter).isEqualTo(all);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t ", "\u2003"})
    void searchRejectsMissingOrBlankNames(String name) throws Exception {
        var request = get(SEARCH).header("Authorization", customerToken());
        if (name != null) {
            request.param("name", name);
        }
        mvc.perform(request)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400));
    }

    @ParameterizedTest
    @ValueSource(strings = {"paradise", "PARADISE", "radis", "  rAdIsE  ", "\u2003Paradise\u2003"})
    void searchReturnsAllMatchingRestaurantsInAlphabeticalOrder(String name) throws Exception {
        accounts.save(new UserAccount("Paradise Biryani", null, null, Role.RESTAURANT));
        accounts.save(new UserAccount("a taste of Paradise", null, null, Role.RESTAURANT));
        accounts.save(new UserAccount("Other Cafe", null, null, Role.RESTAURANT));
        accounts.save(new UserAccount("Paradise Biryani", null, null, Role.CUSTOMER));
        accounts.save(new UserAccount("Paradise Rider", null, null, Role.RIDER));
        accounts.save(new UserAccount("Paradise Admin", randomValue() + "@example.test", randomValue(), Role.ADMIN));

        mvc.perform(get(SEARCH).param("name", name).header("Authorization", customerToken()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].name").value("a taste of Paradise"))
                .andExpect(jsonPath("$[1].name").value("Paradise Biryani"));
    }

    @Test
    void restaurantsWithTheSameNameRemainDistinctWhenPlacingAnOrder() throws Exception {
        var first = accounts.save(new UserAccount("Paradise", null, null, Role.RESTAURANT));
        var second = accounts.save(new UserAccount("Paradise", null, null, Role.RESTAURANT));
        var token = customerToken();
        var matches = body(mvc.perform(get(SEARCH).param("name", "Paradise").header("Authorization", token))
                .andExpect(status().isOk()));
        assertThat(matches).extracting(row -> row.get("id").asText())
                .containsExactlyInAnyOrder(first.getId().toString(), second.getId().toString());

        var selectedId = matches.get(1).get("id").asText();
        mvc.perform(post("/api/orders").header("Authorization", token).header("Idempotency-Key", randomValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("restaurant_id", selectedId, "total", 150))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.restaurant_id").value(selectedId));
    }

    @Test
    void searchTreatsSqlWildcardsLiterally() throws Exception {
        accounts.save(new UserAccount("100%_Fresh", null, null, Role.RESTAURANT));
        accounts.save(new UserAccount("Other Cafe", null, null, Role.RESTAURANT));
        mvc.perform(get(SEARCH).param("name", "%_").header("Authorization", customerToken()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("100%_Fresh"));
    }

    @Test
    void noRestaurantsOrNoMatchesReturnAnEmptyArray() throws Exception {
        var token = customerToken();
        mvc.perform(get(RESTAURANTS).header("Authorization", token))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        accounts.save(new UserAccount("Other Cafe", null, null, Role.RESTAURANT));
        mvc.perform(get(SEARCH).param("name", "paradise").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @ParameterizedTest
    @ValueSource(strings = {RESTAURANTS, SEARCH})
    void requiresAnAuthenticatedCustomer(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).param("name", "Paradise").header("Authorization", "Bearer " + randomValue()))
                .andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, mode = EnumSource.Mode.EXCLUDE, names = "CUSTOMER")
    void otherRolesCannotListOrSearch(Role role) throws Exception {
        var account = accounts.save(new UserAccount("Other", randomValue() + "@example.test", randomValue(), role));
        var token = "Bearer " + tokens.issue(account);
        mvc.perform(get(RESTAURANTS).header("Authorization", token)).andExpect(status().isForbidden());
        mvc.perform(get(SEARCH).param("name", "Paradise").header("Authorization", token))
                .andExpect(status().isForbidden());
    }

    @Test
    void swaggerDescribesBothOperationsAndOnlyTheTwoPublicFields() throws Exception {
        var spec = body(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()));
        var listing = spec.path("paths").path(RESTAURANTS).path("get");
        assertThat(listing.path("parameters").size()).isZero();
        var search = spec.path("paths").path(SEARCH).path("get");
        assertThat(search.path("parameters").size()).isOne();
        assertThat(search.at("/parameters/0/name").asText()).isEqualTo("name");
        assertThat(search.at("/parameters/0/in").asText()).isEqualTo("query");
        assertThat(search.at("/parameters/0/required").asBoolean()).isTrue();
        assertThat(search.at("/responses/400").isObject()).isTrue();
        for (var path : List.of(RESTAURANTS, SEARCH)) {
            var operation = spec.path("paths").path(path).path("get");
            assertThat(operation.at("/tags/0").asText()).isEqualTo("restaurant-controller");
            assertThat(operation.at("/security/0/bearerAuth").isArray()).isTrue();
            var response = operation.at("/responses/200/content/application~1json");
            assertThat(response.at("/schema/type").asText()).isEqualTo("array");
            assertThat(response.at("/schema/items/$ref").asText()).isEqualTo("#/components/schemas/RestaurantResponse");
            assertThat(response.at("/examples/Restaurants/value/0/name").asText()).isEqualTo("Paradise Biryani");
            assertThat(operation.at("/responses/401").isObject()).isTrue();
            assertThat(operation.at("/responses/403").isObject()).isTrue();
        }
        var properties = spec.at("/components/schemas/RestaurantResponse/properties");
        assertThat(properties.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder("id", "name");
        assertThat(properties.at("/id/format").asText()).isEqualTo("uuid");
    }
}
