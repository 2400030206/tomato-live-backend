package in.tomato.live;

import com.fasterxml.jackson.databind.JsonNode;
import in.tomato.live.account.Role;
import in.tomato.live.order.OrderService;
import in.tomato.live.order.OrderStatus;
import in.tomato.live.rider.RiderGeoIndex;
import in.tomato.live.rider.RiderLocationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(parallel = true)
@TestPropertySource(properties = {"tomato.dispatch.workers-enabled=true", "ENABLE_EVAL_HOOKS=true"})
@DirtiesContext
class DispatchIntegrationTest extends CheckoutApiTest {
    private static final String GEO = "tomato:{riders}:geo";
    private static final String SEEN = "tomato:{riders}:seen";
    private static final String QUEUE = "tomato.dispatch";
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

    @Test
    void readyRollsBackWithItsEventAndDispatchOnlyRunsOnTheQueue() throws Exception {
        Actor near = rider(1, 17.386);
        Actor far = rider(1, 17.401);
        UUID id = accepted();
        transactions.executeWithoutResult(tx -> {
            orders.change(id, new OrderService.Actor(restaurant.id(), restaurant.role()), OrderStatus.READY);
            assertThat(count("SELECT count(*) FROM dispatch_outbox WHERE order_id = ?", id)).isOne();
            tx.setRollbackOnly();
        });
        read(customer, id).andExpect(jsonPath("$.status").value("ACCEPTED"));
        assertThat(count("SELECT count(*) FROM dispatch_outbox WHERE order_id = ?", id)).isZero();
        var listener = listeners.getListenerContainer("dispatch");
        listener.stop();
        long event;
        try {
            change(restaurant, id, "READY").andExpect(status().isOk());
            await().until(() -> count("SELECT count(*) FROM dispatch_outbox WHERE published_at IS NOT NULL") == 1);
            assertThat(count("SELECT count(*) FROM delivery_offers")).isZero();
            event = jdbc.queryForObject("SELECT event_id FROM dispatch_outbox WHERE order_id = ?", Long.class, id);
            for (int i = 0; i < 20; i++) {
                rabbit.convertAndSend(QUEUE, Long.toString(event));
            }
        } finally {
            listener.start();
        }

        long offer = offeredTo(near, id);
        assertThat(offers(far)).isEmpty();
        assertThat(count("SELECT count(*) FROM delivery_offers WHERE order_id = ?", id)).isOne();
        accept(far, offer).andExpect(status().isNotFound());
        assertThat(race(24, i -> accept(near, offer))).containsOnly(200, 409).containsOnlyOnce(200);
        rabbit.convertAndSend(QUEUE, Long.toString(event));
        assertThat(offers(near)).isEmpty();
        assertThat(occupied(near)).isOne();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO delivery_offers (order_id, rider_id, offered_at, expires_at, state)
                SELECT order_id, ?, offered_at, expires_at, 'PENDING' FROM delivery_offers WHERE id = ?
                """, far.id(), offer)).isInstanceOf(DataIntegrityViolationException.class);

        change(restaurant, id, "PICKED_UP").andExpect(status().isOk());
        assertThat(occupied(near)).isOne();
        assertThat(race(12, i -> change(restaurant, id, "DELIVERED"))).containsOnly(200, 409).containsOnlyOnce(200);
        assertThat(occupied(near)).isZero();
        assertThat(count("SELECT count(*) FROM delivery_offers WHERE state = 'DELIVERED'")).isOne();
    }

    @Test
    void concurrentReadyOrdersReserveOnlyAvailableSlotsAndRetryAfterDelivery() throws Exception {
        Actor rider = rider(2, 17.385);
        var ids = new ArrayList<UUID>();
        for (int i = 0; i < 8; i++) {
            ids.add(accepted());
        }
        assertThat(race(ids.size(), i -> change(restaurant, ids.get(i), "READY"))).containsOnly(200);
        await().until(() -> occupied(rider) == 2);
        var pending = offers(rider);
        assertThat(pending.size()).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM dispatch_outbox")).isEqualTo(6);
        assertThat(race(2, i -> accept(rider, pending.get(i).get("offer_id").asLong()))).containsOnly(200);
        assertThat(offers(rider)).isEmpty();
        assertThat(occupied(rider)).isEqualTo(2);
        var first = UUID.fromString(pending.get(0).get("order_id").asText());
        change(restaurant, first, "PICKED_UP").andExpect(status().isOk());
        assertThat(race(10, i -> change(restaurant, first, "DELIVERED"))).containsOnly(200, 409).containsOnlyOnce(200);
        await().untilAsserted(() -> assertThat(offers(rider).size()).isOne());
        assertThat(occupied(rider)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM dispatch_outbox")).isEqualTo(5);
        assertThatThrownBy(() -> jdbc.update("UPDATE rider_profiles SET occupied = 3 WHERE id = ?", rider.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aRequestThatWaitsPastTheDeadlineLosesToAutomaticReassignment() throws Exception {
        Actor first = rider(1, 17.385);
        Actor next = rider(1, 17.39);
        UUID order = ready();
        long offer = offeredTo(first, order);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor();
             var blocker = jdbc.getDataSource().getConnection()) {
            blocker.setAutoCommit(false);
            try (var lock = blocker.prepareStatement("SELECT pg_backend_pid() FROM orders WHERE id = ? FOR UPDATE")) {
                lock.setObject(1, order);
                var result = lock.executeQuery();
                result.next();
                int pid = result.getInt(1);
                var response = executor.submit(() -> accept(first, offer).andReturn().getResponse().getStatus());
                await().until(() -> count("""
                        SELECT count(*) FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))
                        """, pid) > 0);
                assertThat(count("SELECT count(*) FROM delivery_offers WHERE expires_at > clock_timestamp()")).isOne();
                await().atMost(Duration.ofSeconds(35)).until(() ->
                        count("SELECT count(*) FROM delivery_offers WHERE expires_at <= clock_timestamp()") == 1);
                assertThat(offers(first)).isEmpty();
                blocker.commit();
                assertThat(response.get(5, TimeUnit.SECONDS)).isEqualTo(409);
            }
        }
        long replacement = offeredTo(next, order);
        assertThat(occupied(first)).isZero();
        accept(first, offer).andExpect(status().isConflict());
        accept(next, replacement).andExpect(status().isOk());
        assertThat(count("SELECT count(*) FROM delivery_offers WHERE state = 'EXPIRED'")).isOne();
    }

    @Test
    void restaurantPickupAndEvaluationNearTakePriorityOverTheDefaultPoint() throws Exception {
        var point = Map.of("lat", 12.9716, "lng", 77.5946);
        var actors = body(postJson("/api/eval/actors", Map.of("customers", 0, "riders", 1, "restaurants", 1,
                "near", point, "rider_capacity", 2)).andExpect(status().isOk()));
        var rider = track(actors.at("/riders/0"), Role.RIDER);
        var evaluation = track(actors.at("/restaurants/0"), Role.RESTAURANT);
        var registration = body(postJson("/api/auth/register", Map.of("role", "RESTAURANT", "name", "Test",
                "email", randomValue() + "@example.test", "password", randomValue(), "pickup", point))
                .andExpect(status().isCreated()));
        var registered = track(registration, Role.RESTAURANT);
        var atDefault = rider(1, 17.385);
        for (Actor owner : List.of(evaluation, registered)) {
            restaurant = owner;
            request = Map.of("restaurant_id", owner.id(), "total", 150);
            UUID order = ready();
            long offer = offeredTo(rider, order);
            assertThat(offers(atDefault)).isEmpty();
            accept(rider, offer).andExpect(status().isOk());
            change(owner, order, "PICKED_UP").andExpect(status().isOk());
            change(owner, order, "DELIVERED").andExpect(status().isOk());
        }
    }

    private Actor track(JsonNode account, Role role) {
        return track(UUID.fromString(account.get("id").asText()), account.get("token").asText(), role);
    }

    @Test
    void expiredOfferSurvivesWorkerDowntimeAndWaitsForANewEligibleRider() throws Exception {
        Actor first = rider(1, 17.385);
        UUID order = ready();
        long expired = offeredTo(first, order);
        var listener = listeners.getListenerContainer("dispatch");
        listener.stop();
        try {
            // Recreate persisted state on restart with a deadline already in the past.
            jdbc.update("""
                    UPDATE delivery_offers SET offered_at = offered_at - INTERVAL '31 seconds',
                      expires_at = expires_at - INTERVAL '31 seconds' WHERE id = ?
                    """, expired);
            await().until(() -> occupied(first) == 0);
            assertThat(count("SELECT count(*) FROM dispatch_outbox WHERE order_id = ?", order)).isOne();
        } finally {
            listener.start();
        }
        await().until(() -> count("SELECT count(*) FROM dispatch_outbox WHERE available_at > clock_timestamp() "
                + "AND attempts = 0") == 1);
        accept(first, expired).andExpect(status().isConflict());
        var next = rider(1, 17.4);
        long replacement = offeredTo(next, order);
        assertThat(replacement).isNotEqualTo(expired);
        assertThat(offers(first)).isEmpty();
    }

    @Test
    void offlineRidersAreExcludedEvenBeforeIndexCleanupAndCannotAccept() throws Exception {
        Actor close = rider(1, 17.385);
        Actor available = rider(1, 17.39);
        age(close);
        long offer = offeredTo(available, ready());
        assertThat(offers(close)).isEmpty();
        age(available);
        accept(available, offer).andExpect(status().isConflict());
        assertThat(offers(available)).isEmpty();
        await().untilAsserted(() -> {
            assertThat(count("SELECT count(*) FROM rider_profiles WHERE online OR latitude IS NOT NULL")).isZero();
            assertThat(redis.opsForZSet().score(GEO, close.id().toString())).isNull();
            assertThat(redis.opsForZSet().score(SEEN, available.id().toString())).isNull();
        });
        ping(available, 17.39);
        accept(available, offer).andExpect(status().isOk());
    }

    @Test
    void endpointsValidateOwnershipAndCoordinatesAndRecoverLostGeoData() throws Exception {
        Actor rider = rider(1, 17.39);
        Actor other = rider(1, 17.4);
        var base = "/api/riders/" + rider.id();
        mvc.perform(get(base + "/offers")).andExpect(status().isUnauthorized());
        for (Actor actor : List.of(other, customer, restaurant)) {
            mvc.perform(get(base + "/offers").header("Authorization", actor.bearer())).andExpect(status().isForbidden());
            mvc.perform(post(base + "/offers/1/accept").header("Authorization", actor.bearer()))
                    .andExpect(status().isForbidden());
            report(actor, base, Map.of("lat", 12, "lng", 77)).andExpect(status().isForbidden());
        }
        for (var bad : List.of(Map.of(), Map.of("lat", 0), Map.of("lat", 86, "lng", 12),
                Map.of("lat", -91, "lng", 0), Map.of("lat", 10, "lng", 181), Map.of("lat", 0, "lng", -181),
                Map.of("lat", "NaN", "lng", 1))) {
            report(rider, base, bad).andExpect(status().isBadRequest());
        }
        assertThat(geo.nearest(17.385, 78.4867)).containsSubsequence(rider.id(), other.id());
        ping(other, 17.385);
        // An old callback arriving after a new GPS update must not move the marker back.
        geo.update(new RiderLocationService.Updates(List.of(
                new RiderLocationService.Fix(other.id(), 17.4, 78.4867, Instant.EPOCH))));
        assertThat(geo.nearest(17.385, 78.4867)).containsSubsequence(other.id(), rider.id());
        redis.delete(List.of(GEO, SEEN));
        locations.rebuild();
        assertThat(geo.nearest(17.385, 78.4867)).containsSubsequence(other.id(), rider.id());
        UUID order = ready();
        long offer = offeredTo(other, order);
        change(restaurant, order, "PICKED_UP").andExpect(status().isOk());
        accept(other, offer).andExpect(status().isConflict());
        assertThat(occupied(other)).isZero();
        var spec = body(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())).get("paths");
        assertThat(spec.has("/api/riders/{id}/location")).isTrue();
        assertThat(spec.has("/api/riders/{id}/offers")).isTrue();
        assertThat(spec.has("/api/riders/{id}/offers/{offerId}/accept")).isTrue();
    }

    @Test
    void unconsumedConfirmedEventIsRepublishedAndPoisonMessageGoesToDeadLetterQueue() throws Exception {
        Actor rider = rider(1, 17.385);
        var listener = listeners.getListenerContainer("dispatch");
        listener.stop();
        UUID id;
        try {
            id = ready();
            await().until(() -> count("SELECT count(*) FROM dispatch_outbox WHERE published_at IS NOT NULL") == 1);
            assertThat(rabbit.receive(QUEUE, 2000)).isNotNull();
            // Simulate restart after the broker lost a confirmed message and its SQL lease elapsed.
            jdbc.update("UPDATE dispatch_outbox SET available_at = clock_timestamp() WHERE order_id = ?", id);
            await().until(() -> count("SELECT count(*) FROM dispatch_outbox WHERE attempts >= 2") == 1);
        } finally {
            listener.start();
        }
        offeredTo(rider, id);
        rabbit.convertAndSend(QUEUE, "malformed");
        var dead = rabbit.receive(QUEUE + ".dead", 10000);
        assertThat(dead).isNotNull();
        assertThat(dead.getBody()).isEqualTo("malformed".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        assertThat(dead.getMessageProperties().getXDeathHeader()).isNotEmpty();
    }

    private int count(String query, Object... args) {
        return jdbc.queryForObject(query, Integer.class, args);
    }

    private int occupied(Actor rider) {
        return count("SELECT occupied FROM rider_profiles WHERE id = ?", rider.id());
    }

    private Actor rider(int capacity, double latitude) throws Exception {
        var rider = actor(Role.RIDER);
        jdbc.update("INSERT INTO rider_profiles (id, capacity) VALUES (?, ?)", rider.id(), capacity);
        ping(rider, latitude);
        return rider;
    }

    private void age(Actor rider) {
        jdbc.update("UPDATE rider_profiles SET last_seen_at = clock_timestamp() - INTERVAL '60 seconds' WHERE id = ?",
                rider.id());
        redis.opsForZSet().add(SEEN, rider.id().toString(), 1);
    }

    private void ping(Actor rider, double latitude) throws Exception {
        report(rider, "/api/riders/" + rider.id(), Map.of("lat", latitude, "lng", 78.4867))
                .andExpect(status().isOk()).andExpect(jsonPath("$.last_seen_at").exists());
    }

    private ResultActions report(Actor actor, String base, Object coordinates) throws Exception {
        return mvc.perform(post(base + "/location").header("Authorization", actor.bearer())
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(coordinates)));
    }

    private UUID accepted() throws Exception {
        var order = placed();
        pay(order);
        change(restaurant, order, "ACCEPTED").andExpect(status().isOk());
        return order;
    }

    private UUID ready() throws Exception {
        var order = accepted();
        change(restaurant, order, "READY").andExpect(status().isOk());
        return order;
    }

    private long offeredTo(Actor rider, UUID order) throws Exception {
        await().until(() -> occupied(rider) == 1);
        var items = offers(rider);
        assertThat(items.size()).isOne();
        assertThat(items.get(0).size()).isEqualTo(2);
        assertThat(items.get(0).get("order_id").asText()).isEqualTo(order.toString());
        assertThat(items.get(0).get("offer_id").isIntegralNumber()).isTrue();
        return items.get(0).get("offer_id").asLong();
    }

    private JsonNode offers(Actor rider) throws Exception {
        var result = body(mvc.perform(get("/api/riders/{id}/offers", rider.id()).header("Authorization", rider.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.offers").isArray()));
        assertThat(result.size()).isOne();
        return result.get("offers");
    }

    private ResultActions accept(Actor rider, long offer) throws Exception {
        return mvc.perform(post("/api/riders/{id}/offers/{offer}/accept", rider.id(), offer)
                .header("Authorization", rider.bearer()));
    }
}
