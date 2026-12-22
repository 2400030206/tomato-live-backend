package in.tomato.live;

import in.tomato.live.account.Role;
import in.tomato.live.account.UserAccount;
import in.tomato.live.security.TokenService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties = {"ENABLE_EVAL_HOOKS=false", "tomato.payment-webhook-secret="})
class AuthenticationTest extends ApiTest {
    private static final String REGISTER = "/api/auth/register";
    private static final String LOGIN = "/api/auth/login";
    private static final String ME = "/api/auth/me";

    @Autowired PasswordEncoder passwords;
    @Autowired JwtEncoder encoder;
    @Autowired TokenService tokens;

    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"CUSTOMER", "RESTAURANT", "RIDER"})
    void publicRolesCanRegisterAndLoginButCannotAccessAdmin(Role role) throws Exception {
        String password = randomValue();
        String email = randomValue() + "@example.test";
        var registration = postJson(REGISTER, Map.of("name", "Test", "email", email.toUpperCase(),
                "role", role, "password", password))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value(role.name()))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
        var registered = body(registration);
        var account = accounts.findByEmail(email).orElseThrow();
        assertThat(registered.get("id").asText()).isEqualTo(account.getId().toString());
        assertThat(passwords.matches(password, account.getPasswordHash())).isTrue();
        assertThat(profiles.existsById(account.getId())).isEqualTo(role == Role.RIDER);

        var login = body(postJson(LOGIN, Map.of("email", email, "password", password))
                .andExpect(status().isOk()));
        assertThat(login.get("token")).isNotEqualTo(registered.get("token"));
        for (var response : List.of(registered, login)) {
            String bearer = "Bearer " + response.get("token").asText();
            mvc.perform(get(ME).header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(account.getId().toString()))
                    .andExpect(jsonPath("$.role").value(role.name()));
            mvc.perform(get(ADMIN).header("Authorization", bearer))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.status").value(403));
        }
    }

    @Test
    void onlyPrivatelyProvisionedAdminCanUseAdminRoute() throws Exception {
        var admin = new UserAccount("Admin", randomValue() + "@example.test",
                passwords.encode(randomValue()), Role.ADMIN);
        accounts.saveAndFlush(admin);
        mvc.perform(get(ADMIN).header("Authorization", "Bearer " + tokens.issue(admin)))
                .andExpect(status().isOk());
        postJson(REGISTER, Map.of("name", "Test", "email", randomValue() + "@example.test",
                "role", "ADMIN", "password", randomValue()))
                .andExpect(status().isForbidden());
    }

    @Test
    void loginDoesNotRevealWhetherEmailExists() throws Exception {
        String email = randomValue() + "@example.test";
        postJson(REGISTER, Map.of("name", "Test", "email", email, "role", "RIDER", "password", randomValue()))
                .andExpect(status().isCreated());
        for (String address : new String[]{email, randomValue() + "@example.test"}) {
            postJson(LOGIN, Map.of("email", address, "password", randomValue()))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.detail").value("Invalid email or password"));
        }
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void duplicateEmailIsCaseInsensitiveAndDoesNotLogCredentials(CapturedOutput output) throws Exception {
        String password = randomValue();
        var request = Map.of("name", "Test", "email", randomValue() + "@example.test",
                "password", password, "role", "CUSTOMER");
        postJson(REGISTER, request).andExpect(status().isCreated());
        var duplicate = new HashMap<>(request);
        duplicate.put("email", request.get("email").toUpperCase());
        postJson(REGISTER, duplicate).andExpect(status().isConflict());
        assertThat(output.getAll().contains(password)).as("logged password").isFalse();
        var bcrypt = Pattern.compile("\\$2[aby]\\$\\d{2}\\$");
        assertThat(bcrypt.matcher(output.getAll()).find()).as("logged BCrypt hash").isFalse();
    }

    @Test
    void validationDoesNotEchoCredentials() throws Exception {
        String tooShort = randomValue().substring(0, 6);
        var failure = postJson(REGISTER, Map.of("name", "", "email", "invalid",
                "password", tooShort, "role", "RIDER"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors.email").exists())
                .andExpect(jsonPath("$.errors.name").exists())
                .andExpect(jsonPath("$.errors.password").exists());
        assertThat(body(failure).toString()).doesNotContain(tooShort);
        postJson(REGISTER, Map.of("name", "Test", "email", randomValue() + "@example.test",
                "password", "é".repeat(40), "role", "RIDER")).andExpect(status().isBadRequest());
        postJson(REGISTER, Map.of("role", 3)).andExpect(status().isBadRequest());
    }

    @Test
    void missingMalformedAndModifiedTokensAreRejected() throws Exception {
        mvc.perform(get(ME)).andExpect(status().isUnauthorized()).andExpect(header().string("WWW-Authenticate", "Bearer"));
        mvc.perform(get(ME).header("Authorization", "Bearer " + randomValue()))
                .andExpect(status().isUnauthorized());

        String valid = tokens.issue(accounts.save(UserAccount.evaluationActor(Role.CUSTOMER)));
        int signature = valid.lastIndexOf('.') + 1;
        String modified = valid.substring(0, signature) + (valid.charAt(signature) == 'a' ? 'b' : 'a')
                + valid.substring(signature + 1);
        mvc.perform(get(ME).header("Authorization", "Bearer " + modified)).andExpect(status().isUnauthorized());
    }

    @Test
    void expiredOrIncorrectlyIssuedTokensAreRejected() throws Exception {
        assertRejected("tomato-live", "ADMIN", Instant.now().minusSeconds(30));
        assertRejected("other-issuer", "ADMIN", Instant.now().plusSeconds(300));
        assertRejected("tomato-live", "UNKNOWN", Instant.now().plusSeconds(300));
    }

    private void assertRejected(String issuer, String role, Instant expiration) throws Exception {
        JwtClaimsSet claims = JwtClaimsSet.builder().subject(UUID.randomUUID().toString())
                .issuer(issuer).issuedAt(Instant.now().minusSeconds(120))
                .expiresAt(expiration).claim("role", role).build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        mvc.perform(get(ME).header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void swaggerUiAndApiDefinitionArePublic() throws Exception {
        mvc.perform(get("/docs")).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/swagger-ui/index.html"));
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/auth/me'].get").exists())
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"));
    }

    @Test
    void missingWebhookKeyDisablesPayments() throws Exception {
        postJson("/api/payments/webhook", Map.of()).andExpect(status().isServiceUnavailable());
    }

    @Test
    void disabledActorHookIsUnavailableAndUndocumented() throws Exception {
        var request = Map.of("riders", 1, "restaurants", 1, "customers", 1, "rider_capacity", 2,
                "near", Map.of("lat", 17.385, "lng", 78.4867));
        postJson("/api/eval/actors", request).andExpect(status().isNotFound());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/eval/actors']").doesNotExist());
    }
}
