package in.tomato.live;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PaymentWebhookTest extends CheckoutApiTest {
    @Test
    void validPaymentDoesNotAutomaticallyAcceptAndReplaysAreRejected() throws Exception {
        var id = placed();
        var eventId = randomValue();
        String payload = event(id, eventId, "150.0");
        String header = sign(payload, Instant.now().getEpochSecond());
        webhook(payload, header).andExpect(status().isOk()).andExpect(jsonPath("$.paid").value(true))
                .andExpect(jsonPath("$.id").value(id.toString()));
        webhook(payload, header).andExpect(status().isConflict());
        signed(event(id, eventId, "150")).andExpect(status().isConflict());
        signed(event(id, randomValue(), "150")).andExpect(status().isConflict());
        var second = placed();
        signed(event(second, eventId, "150")).andExpect(status().isConflict());
        read(customer, second).andExpect(jsonPath("$.paid").value(false));
        read(restaurant, id).andExpect(jsonPath("$.paid").value(true))
                .andExpect(jsonPath("$.status").value("PLACED")).andExpect(jsonPath("$.history.length()").value(1));
        change(restaurant, id, "ACCEPTED").andExpect(status().isOk());
    }

    @Test
    void verifiesTheOriginalBytesAndTheTimestampBeforeParsing() throws Exception {
        var id = placed();
        String payload = event(id, randomValue(), "150.00");
        long now = Instant.now().getEpochSecond();
        String header = sign(payload, now);
        webhook(payload.strip(), header).andExpect(status().isUnauthorized());
        webhook(payload.replace("150.00", "150.01"), header).andExpect(status().isUnauthorized());
        webhook(payload, sign(payload, now - 1).replace("t=" + (now - 1), "t=" + now))
                .andExpect(status().isUnauthorized());
        webhook("not json", header).andExpect(status().isUnauthorized());
        webhook(payload, "t=" + now + ",v1=" + "0".repeat(64)).andExpect(status().isUnauthorized());
        read(customer, id).andExpect(jsonPath("$.paid").value(false));
        webhook(payload, header).andExpect(status().isOk());
    }

    @Test
    void missingMalformedExpiredAndFutureSignaturesCannotPay() throws Exception {
        var id = placed();
        var payload = event(id, randomValue(), "150");
        long now = Instant.now().getEpochSecond();
        var valid = sign(payload, now);
        mvc.perform(post(WEBHOOK).contentType(APPLICATION_JSON).content(payload))
                .andExpect(status().isUnauthorized());
        for (String bad : List.of("", "garbage", "t=0,v1=xyz", valid + "," + valid,
                valid.replace("t=" + now, "t=999999999999999999999"), valid.replace("v1=", "v0="),
                sign(payload, now - 301), sign(payload, now + 600))) {
            webhook(payload, bad).andExpect(status().isUnauthorized());
        }
        read(customer, id).andExpect(jsonPath("$.paid").value(false));
        change(restaurant, id, "ACCEPTED").andExpect(status().isConflict());
    }

    @Test
    void invalidSignedEventsCannotSetPaidOrConsumeAnEventId() throws Exception {
        var id = placed();
        var eventId = randomValue();
        String valid = event(id, eventId, "150");
        for (String invalid : List.of("null", "{", "{}", valid + "{}", valid.replace("succeeded", "failed"),
                valid.replace(eventId, " "), valid.replace(id.toString(), "abc"),
                valid.replace("\"amount\"", "\"amount\":1,\"amount\""))) {
            signed(invalid).andExpect(status().isBadRequest());
        }
        for (String amount : List.of("null", "-150", "0", "149.99", "150.01", "150.001", "1000000000000")) {
            signed(event(id, eventId, amount)).andExpect(status().isBadRequest());
        }
        signed(" ".repeat(16385)).andExpect(status().isPayloadTooLarge());
        signed(event(UUID.randomUUID(), eventId, "150")).andExpect(status().isNotFound());
        read(customer, id).andExpect(jsonPath("$.paid").value(false));
        signed(valid).andExpect(status().isOk());
    }

    @Test
    void swaggerDescribesBothAuthenticationMethodsAndTheJsonEvent() throws Exception {
        var spec = body(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()));
        var paths = spec.path("paths");
        var place = paths.path(ORDERS).path("post");
        assertThat(place.at("/parameters/0/name").asText()).isEqualTo("Idempotency-Key");
        assertThat(place.at("/security/0/bearerAuth").isArray()).isTrue();
        assertThat(place.at("/responses/201/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/OrderResponse");
        assertThat(paths.path(ORDERS + "/{id}").has("get")).isTrue();
        assertThat(paths.path(ORDERS + "/{id}/status").has("post")).isTrue();
        var hook = paths.path(WEBHOOK).path("post");
        assertThat(hook.at("/parameters/0/name").asText()).isEqualTo("X-Signature");
        assertThat(hook.at("/parameters/0/required").asBoolean()).isTrue();
        assertThat(hook.at("/requestBody/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/PaymentEvent");
        assertThat(hook.has("security")).isFalse();
        assertThat(hook.at("/responses/409/content/application~1problem+json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/ProblemDetail");
        assertThat(spec.at("/components/schemas/ProblemDetail/properties/detail").isObject()).isTrue();
    }
}
