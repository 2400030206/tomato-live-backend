package in.tomato.live;

import com.fasterxml.jackson.databind.JsonNode;
import in.tomato.live.account.Role;
import in.tomato.live.order.OrderService;
import in.tomato.live.rider.RiderGeoIndex;
import in.tomato.live.rider.RiderLocationService;
import org.junit.jupiter.api.AfterEach;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(parallel = true)
@TestPropertySource(properties = {"tomato.dispatch.workers-enabled=true", "ENABLE_EVAL_HOOKS=true"})
@DirtiesContext
abstract class DeliveryApiTest extends CheckoutApiTest {
    static final String GEO = "tomato:{riders}:geo";
    static final String SEEN = "tomato:{riders}:seen";
    static final String QUEUE = "tomato.dispatch";
    private static final String REDIS_KEY = UUID.randomUUID().toString();
    @Container static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withPassword(UUID.randomUUID().toString());
    @Container static final GenericContainer<?> redisServer = new GenericContainer<>("redis:7-alpine")
            .withCommand("redis-server", "--requirepass", REDIS_KEY).withExposedPorts(6379);
    @Container static final RabbitMQContainer broker = new RabbitMQContainer("rabbitmq:4-alpine")
            .withAdminUser("dispatch").withAdminPassword(UUID.randomUUID().toString());

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry props) {
        props.add("spring.datasource.url", postgres::getJdbcUrl);
        props.add("spring.datasource.username", postgres::getUsername);
        props.add("spring.datasource.password", postgres::getPassword);
        props.add("spring.data.redis.host", redisServer::getHost);
        props.add("spring.data.redis.port", redisServer::getFirstMappedPort);
        props.add("spring.data.redis.password", () -> REDIS_KEY);
        props.add("spring.rabbitmq.host", broker::getHost);
        props.add("spring.rabbitmq.port", broker::getAmqpPort);
        props.add("spring.rabbitmq.username", broker::getAdminUsername);
        props.add("spring.rabbitmq.password", broker::getAdminPassword);
    }

    @Autowired RabbitListenerEndpointRegistry listeners;
    @Autowired RabbitTemplate rabbit;
    @Autowired StringRedisTemplate redis;
    @Autowired RiderGeoIndex geo;
    @Autowired RiderLocationService locations;
    @Autowired OrderService orders;
    @Autowired TransactionTemplate transactions;

    @AfterEach
    void verifyCommittedInvariants() {
        assertThat(count("""
                SELECT count(*) FROM rider_profiles r
                WHERE occupied < 0 OR occupied > capacity OR occupied <> (
                    SELECT count(*) FROM delivery_offers f
                    WHERE f.rider_id = r.id AND f.state IN ('PENDING','ACCEPTED'))
                """)).isZero();
        assertThat(count("""
                SELECT count(*) FROM orders o WHERE
                  (SELECT count(*) FROM delivery_offers f
                      WHERE f.order_id = o.id AND f.state IN ('PENDING','ACCEPTED')) > 1
                  OR (o.status = 'READY' AND
                      (SELECT count(*) FROM dispatch_outbox b WHERE b.order_id = o.id) +
                      (SELECT count(*) FROM delivery_offers f WHERE f.order_id = o.id
                        AND f.state IN ('PENDING','ACCEPTED')) <> 1)
                  OR (o.status <> 'READY' AND EXISTS
                      (SELECT 1 FROM dispatch_outbox b WHERE b.order_id = o.id))
                """)).isZero();
        assertThat(count("""
                SELECT count(*) FROM delivery_offers f JOIN orders o ON o.id = f.order_id
                WHERE expires_at - offered_at <> INTERVAL '30 seconds'
                    OR accepted_at >= expires_at
                    OR (f.state = 'PENDING' AND o.status <> 'READY')
                    OR (f.state = 'ACCEPTED' AND o.status NOT IN ('READY', 'PICKED_UP'))
                    OR (f.state = 'DELIVERED' AND o.status <> 'DELIVERED')
                """)).isZero();
    }

    int count(String query, Object... args) {
        return jdbc.queryForObject(query, Integer.class, args);
    }

    int occupied(Actor rider) {
        return count("SELECT occupied FROM rider_profiles WHERE id = ?", rider.id());
    }

    Actor rider(int capacity, double latitude) throws Exception {
        var rider = actor(Role.RIDER);
        jdbc.update("INSERT INTO rider_profiles (id, capacity) VALUES (?, ?)", rider.id(), capacity);
        ping(rider, latitude);
        return rider;
    }

    void age(Actor rider) {
        jdbc.update("UPDATE rider_profiles SET last_seen_at = clock_timestamp() - INTERVAL '60 seconds' WHERE id = ?",
                rider.id());
        redis.opsForZSet().add(SEEN, rider.id().toString(), 1);
    }

    void ping(Actor rider, double latitude) throws Exception {
        report(rider, "/api/riders/" + rider.id(), Map.of("lat", latitude, "lng", 78.4867))
                .andExpect(status().isOk()).andExpect(jsonPath("$.last_seen_at").exists());
    }

    ResultActions report(Actor actor, String base, Object coordinates) throws Exception {
        return mvc.perform(post(base + "/location").header("Authorization", actor.bearer())
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(coordinates)));
    }

    UUID accepted() throws Exception {
        var order = placed();
        pay(order);
        change(restaurant, order, "ACCEPTED").andExpect(status().isOk());
        return order;
    }

    UUID ready() throws Exception {
        var order = accepted();
        change(restaurant, order, "READY").andExpect(status().isOk());
        return order;
    }

    long offeredTo(Actor rider, UUID order) throws Exception {
        await().until(() -> occupied(rider) == 1);
        var items = offers(rider);
        assertThat(items.size()).isOne();
        assertThat(items.get(0).size()).isEqualTo(2);
        assertThat(items.get(0).get("order_id").asText()).isEqualTo(order.toString());
        assertThat(items.get(0).get("offer_id").isIntegralNumber()).isTrue();
        return items.get(0).get("offer_id").asLong();
    }

    JsonNode offers(Actor rider) throws Exception {
        var result = body(mvc.perform(get("/api/riders/{id}/offers", rider.id()).header("Authorization", rider.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.offers").isArray()));
        assertThat(result.size()).isOne();
        return result.get("offers");
    }

    ResultActions accept(Actor rider, long offer) throws Exception {
        return mvc.perform(post("/api/riders/{id}/offers/{offer}/accept", rider.id(), offer)
                .header("Authorization", rider.bearer()));
    }
}
