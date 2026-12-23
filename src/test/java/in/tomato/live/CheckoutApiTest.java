package in.tomato.live;

import in.tomato.live.account.Role;
import in.tomato.live.account.UserAccount;
import in.tomato.live.security.TokenService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Requests must see committed data and finish their own transactions, including on worker threads.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = "ENABLE_EVAL_HOOKS=false")
abstract class CheckoutApiTest extends ApiTest {
    static final String ORDERS = "/api/orders";
    static final String WEBHOOK = "/api/payments/webhook";
    private static final String SECRET = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void paymentSettings(DynamicPropertyRegistry properties) {
        properties.add("PAYMENT_WEBHOOK_SECRET", () -> SECRET);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired TokenService tokens;
    private final List<Actor> actors = new ArrayList<>();
    Actor customer;
    Actor restaurant;
    Map<String, Object> request;

    record Actor(UUID id, String bearer, Role role) {}

    @FunctionalInterface
    interface Request {
        ResultActions send(int index) throws Exception;
    }

    List<Integer> race(int count, Request request) throws Exception {
        var barrier = new CyclicBarrier(count);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<Future<Integer>>();
            for (int i = 0; i < count; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    barrier.await(15, TimeUnit.SECONDS);
                    return request.send(index).andReturn().getResponse().getStatus();
                }));
            }
            var statuses = new ArrayList<Integer>();
            for (var future : futures) {
                statuses.add(future.get(30, TimeUnit.SECONDS));
            }
            return statuses;
        }
    }

    Actor actor(Role role) {
        var account = accounts.saveAndFlush(UserAccount.evaluationActor(role));
        return track(account.getId(), tokens.issue(account), role);
    }

    Actor track(UUID id, String token, Role role) {
        var actor = new Actor(id, "Bearer " + token, role);
        actors.add(actor);
        return actor;
    }

    @BeforeEach
    void setup() {
        customer = actor(Role.CUSTOMER);
        restaurant = actor(Role.RESTAURANT);
        request = Map.of("restaurant_id", restaurant.id(), "delivery_address", "Gate 2",
                "items", List.of(Map.of("name", "Dosa", "quantity", 2, "unit_price", 75)));
    }

    @AfterEach
    void cleanup() {
        for (Actor actor : actors) {
            if (actor.role() == Role.CUSTOMER) {
                for (String table : List.of("payment_events", "order_status_history", "order_items")) {
                    jdbc.update("DELETE FROM " + table + " WHERE order_id IN (SELECT id FROM orders WHERE customer_id = ?)",
                            actor.id());
                }
                jdbc.update("DELETE FROM orders WHERE customer_id = ?", actor.id());
            }
        }
        actors.forEach(actor -> accounts.deleteById(actor.id()));
    }

    ResultActions place(Actor actor, String key, Object order) throws Exception {
        return mvc.perform(post(ORDERS).header("Authorization", actor.bearer())
                .header("Idempotency-Key", key).contentType(APPLICATION_JSON).content(json.writeValueAsBytes(order)));
    }

    UUID placed() throws Exception {
        return UUID.fromString(body(place(customer, randomValue(), request)
                .andExpect(status().isCreated())).get("id").asText());
    }

    ResultActions read(Actor actor, UUID id) throws Exception {
        return mvc.perform(get(ORDERS + "/" + id).header("Authorization", actor.bearer()));
    }

    ResultActions change(Actor actor, UUID id, String next) throws Exception {
        return mvc.perform(post(ORDERS + "/" + id + "/status").header("Authorization", actor.bearer())
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(Map.of("status", next))));
    }

    String event(UUID order, String eventId, String amount) {
        return """
                {"id":"%s","type":"payment.succeeded","data":{"order_id":"%s","amount":%s}}
                """.formatted(eventId, order, amount);
    }

    String sign(String payload, long timestamp) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal((timestamp + "." + payload).getBytes(UTF_8));
        return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(digest);
    }

    ResultActions webhook(String payload, String header) throws Exception {
        return mvc.perform(post(WEBHOOK).header("X-Signature", header)
                .contentType(APPLICATION_JSON).content(payload.getBytes(UTF_8)));
    }

    ResultActions signed(String payload) throws Exception {
        return webhook(payload, sign(payload, Instant.now().getEpochSecond()));
    }

    void pay(UUID id) throws Exception {
        signed(event(id, randomValue(), "150.00")).andExpect(status().isOk());
    }
}
