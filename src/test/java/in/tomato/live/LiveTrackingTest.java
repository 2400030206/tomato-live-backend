package in.tomato.live;

import com.fasterxml.jackson.databind.JsonNode;
import in.tomato.live.account.Role;
import in.tomato.live.tracking.TrackingStreams;
import jakarta.servlet.AsyncEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.sql.Timestamp;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.MediaType.TEXT_EVENT_STREAM;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"tomato.sse.heartbeat-seconds=1", "RATE_LIMIT_ENABLED=true",
        "RATE_LIMIT_SUPPORT=3", "RATE_LIMIT_CONNECTIONS=2"})
class LiveTrackingTest extends DeliveryApiTest {
    @Autowired TrackingStreams streams;
    @LocalServerPort int port;

    private String path(UUID id) {
        return "/api/orders/" + id + "/track";
    }

    MvcResult connect(Actor owner, UUID id) throws Exception {
        return mvc.perform(get(path(id)).accept(TEXT_EVENT_STREAM).header("Authorization", owner.bearer()))
                .andExpect(status().isOk()).andExpect(request().asyncStarted())
                .andExpect(content().contentTypeCompatibleWith(TEXT_EVENT_STREAM)).andReturn();
    }

    JsonNode snapshot(Actor owner, UUID id) throws Exception {
        return body(mvc.perform(get(path(id) + "ing").header("Authorization", owner.bearer()))
                .andExpect(status().isOk()));
    }

    void event(MvcResult connection, String name) {
        await().untilAsserted(() -> assertThat(connection.getResponse().getContentAsString()).contains("event:" + name));
    }

    void route(double lat) {
        jdbc.update("UPDATE user_accounts SET pickup_latitude = 17.385, pickup_longitude = 78.4867 WHERE id = ?",
                restaurant.id());
        request = Map.of("restaurant_id", restaurant.id(), "total", 150, "delivery_address", "Private Gate",
                "delivery_location", Map.of("lat", lat, "lng", 78.4867));
    }

    @Test
    @Timeout(30)
    void realHttpStreamFlushesInitialAndTerminalFrames() throws Exception {
        var order = placed();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path(order)))
                .timeout(Duration.ofSeconds(10)).header("Authorization", customer.bearer())
                .header("Accept", "text/event-stream").build();
        try (var http = HttpClient.newHttpClient()) {
            var response = http.send(request, HttpResponse.BodyHandlers.ofLines());
            try (var lines = response.body()) {
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/event-stream");
                var iterator = lines.iterator();
                assertThat(iterator.next()).startsWith("id:");
                assertThat(iterator.next()).isEqualTo("event:ORDER_SNAPSHOT");
                assertThat(iterator.next()).startsWith("data:").contains(order.toString(), "PLACED");
                assertThat(iterator.next()).isEmpty();
                change(customer, order, "CANCELLED").andExpect(status().isOk());
                var tail = new java.util.ArrayList<String>();
                iterator.forEachRemaining(tail::add);
                assertThat(tail).contains("event:ORDER_CANCELLED").anyMatch(line -> line.contains("CANCELLED") && line.startsWith("data:"));
            }
        }
        await().until(() -> streams.size() == 0);
    }

    @Test
    void enforcesOwnershipAndDoesNotLeakForeignUpdates() throws Exception {
        var other = actor(Role.CUSTOMER);
        var id = placed();
        mvc.perform(get(path(id))).andExpect(status().isUnauthorized());
        mvc.perform(get(path(id)).header("Authorization", "Bearer invalid")).andExpect(status().isUnauthorized());
        for (var outsider : new Actor[]{other, restaurant, actor(Role.RIDER)}) {
            mvc.perform(get(path(id)).accept(TEXT_EVENT_STREAM).header("Authorization", outsider.bearer()))
                    .andExpect(status().isForbidden());
            mvc.perform(get(path(id) + "ing").header("Authorization", outsider.bearer())).andExpect(status().isForbidden());
        }
        assertThat(streams.size()).isZero();
        var own = connect(customer, id);
        var second = UUID.fromString(body(place(other, randomValue(), request)).get("id").asText());
        var foreign = connect(other, second);
        change(other, second, "CANCELLED").andExpect(status().isOk());
        event(foreign, "ORDER_CANCELLED");
        event(own, "HEARTBEAT");
        assertThat(own.getResponse().getContentAsString()).doesNotContain(second.toString(), "CANCELLED");
        var async = (MockAsyncContext) own.getRequest().getAsyncContext();
        for (var listener : async.getListeners()) {
            listener.onError(new AsyncEvent(async, new IOException("client disconnected")));
        }
        await().until(() -> streams.size() == 0);
        var reconnect = connect(other, second);
        event(reconnect, "ORDER_SNAPSHOT");
        event(reconnect, "ORDER_CANCELLED");
        assertThat(streams.size()).isZero();
    }

    @Test
    void sameCustomerSeesAssignmentMovementStalenessRecoveryAndDeliveryOnBothStreams() throws Exception {
        route(17.44);
        var rider = rider(1, 17.386);
        var id = placed();
        var first = connect(customer, id);
        var second = connect(customer, id);
        assertThat(streams.size()).isEqualTo(2);
        event(first, "ORDER_SNAPSHOT");
        assertThat(first.getResponse().getContentAsString()).contains("id:", "data:", id.toString(), "PAYMENT_PENDING");
        pay(id);
        change(restaurant, id, "ACCEPTED").andExpect(status().isOk());
        event(first, "ORDER_STATUS_CHANGED");
        Timestamp deadline = deadline(id);
        assertThat(deadline).isNotNull();
        change(restaurant, id, "READY").andExpect(status().isOk());
        accept(rider, offeredTo(rider, id)).andExpect(status().isOk());
        event(first, "RIDER_ASSIGNED");
        event(second, "RIDER_ASSIGNED");
        change(restaurant, id, "PICKED_UP").andExpect(status().isOk());
        event(first, "ORDER_PICKED_UP");
        int initial = snapshot(customer, id).get("eta_minutes").asInt();
        ping(rider, 17.42);
        for (var stream : new MvcResult[]{first, second}) {
            event(stream, "RIDER_LOCATION_UPDATED");
            event(stream, "ETA_UPDATED");
            await().untilAsserted(() -> assertThat(stream.getResponse().getContentAsString()).contains("17.42")
                    .doesNotContain("Private Gate"));
        }
        assertThat(snapshot(customer, id).get("eta_minutes").asInt()).isPositive().isLessThan(initial);
        assertThat(deadline(id)).isEqualTo(deadline);
        age(rider);
        event(second, "RIDER_LOCATION_STALE");
        var stale = snapshot(customer, id);
        assertThat(stale.get("location_stale").asBoolean()).isTrue();
        assertThat(stale.get("location").isNull()).isTrue();
        assertThat(stale.get("eta_minutes").isNull()).isTrue();
        assertThat(stale.at("/delay/reason").asText()).isEqualTo("RIDER_OFFLINE");
        ping(rider, 17.439);
        assertThat(snapshot(customer, id).get("location_stale").asBoolean()).isFalse();
        change(restaurant, id, "DELIVERED").andExpect(status().isOk());
        event(first, "ORDER_DELIVERED");
        event(second, "ORDER_DELIVERED");
        await().until(() -> streams.size() == 0);
        assertThat(snapshot(customer, id).get("eta_minutes").asInt()).isZero();
    }

    private UUID createFor(Actor buyer, double latitude) throws Exception {
        route(latitude);
        UUID id = UUID.fromString(body(place(buyer, randomValue(), request).andExpect(status().isCreated())).get("id").asText());
        pay(id);
        change(restaurant, id, "ACCEPTED").andExpect(status().isOk());
        change(restaurant, id, "READY").andExpect(status().isOk());
        return id;
    }

    private long awaitOffer(Actor rider, UUID id) {
        await().until(() -> count("SELECT count(*) FROM delivery_offers WHERE rider_id = ? AND order_id = ? AND state = 'PENDING'",
                rider.id(), id) == 1);
        return jdbc.queryForObject("SELECT id FROM delivery_offers WHERE rider_id = ? AND order_id = ?",
                Long.class, rider.id(), id);
    }

    @Test
    void twoConcurrentAcceptsCreateOneCompatiblePairWithIndependentPrivateDeliveries() throws Exception {
        var rider = rider(3, 17.385);
        var other = actor(Role.CUSTOMER);
        UUID a = createFor(customer, 17.405);
        long offerA = awaitOffer(rider, a);
        UUID b = createFor(other, 17.415);
        long offerB = awaitOffer(rider, b);
        assertThat(race(2, i -> accept(rider, i == 0 ? offerA : offerB))).containsOnly(200);
        assertThat(occupied(rider)).isEqualTo(2);
        var own = snapshot(customer, a);
        var second = snapshot(other, b);
        assertThat(own.get("eta_basis").asText()).isEqualTo("BATCH_ROUTE");
        assertThat(own.get("eta_minutes").asInt()).isLessThan(second.get("eta_minutes").asInt());
        assertThat(own.toString()).doesNotContain(b.toString(), other.id().toString(), "Private Gate", "17.415");
        mvc.perform(get(path(b)).header("Authorization", customer.bearer())).andExpect(status().isForbidden());
        UUID c = createFor(customer, 17.41);
        await().until(() -> count("SELECT count(*) FROM orders WHERE id = ? AND unmatched_since IS NOT NULL", c) == 1);
        assertThat(occupied(rider)).isEqualTo(2);
        change(restaurant, c, "PICKED_UP").andExpect(status().isOk());
        change(actor(Role.RIDER), a, "PICKED_UP").andExpect(status().isForbidden());
        change(rider, a, "PICKED_UP").andExpect(status().isOk());
        change(rider, a, "DELIVERED").andExpect(status().isOk());
        assertThat(occupied(rider)).isOne();
        assertThat(snapshot(other, b).get("status").asText()).isEqualTo("READY");
        assertThat(snapshot(other, b).get("eta_basis").asText()).isEqualTo("TO_PICKUP");
        change(rider, b, "PICKED_UP").andExpect(status().isOk());
        change(rider, b, "DELIVERED").andExpect(status().isOk());
        assertThat(occupied(rider)).isZero();
    }

    @Test
    void incompatibleRouteSkipsClosestRiderAndBatchCancellationReleasesOnlyOneSlot() throws Exception {
        var rider = rider(2, 17.385);
        UUID a = createFor(customer, 17.395);
        accept(rider, awaitOffer(rider, a)).andExpect(status().isOk());
        var alternate = rider(1, 17.39);
        UUID opposite = createFor(customer, 17.375);
        awaitOffer(alternate, opposite);
        assertThat(occupied(rider)).isOne();
        UUID b = createFor(customer, 17.40);
        accept(rider, awaitOffer(rider, b)).andExpect(status().isOk());
        change(customer, b, "CANCELLED").andExpect(status().isOk());
        assertThat(occupied(rider)).isOne();
        assertThat(snapshot(customer, a).get("status").asText()).isEqualTo("READY");
        assertThat(snapshot(customer, b).get("status").asText()).isEqualTo("CANCELLED");
        assertThat(count("SELECT count(*) FROM delivery_offers WHERE order_id = ? AND withdrawn_acceptance_at IS NOT NULL", b)).isOne();
    }

    @Test
    void rechecksCompatibilityAfterTheFirstRiderPicksUpAndMovesAway() throws Exception {
        var rider = rider(2, 17.385);
        UUID a = createFor(customer, 17.425);
        accept(rider, awaitOffer(rider, a)).andExpect(status().isOk());
        UUID b = createFor(customer, 17.426);
        long offer = awaitOffer(rider, b);
        change(rider, a, "PICKED_UP").andExpect(status().isOk());
        ping(rider, 17.424);
        accept(rider, offer).andExpect(status().isConflict());
        assertThat(count("SELECT count(*) FROM delivery_offers WHERE state = 'ACCEPTED'")).isOne();
    }

    @Test
    void surgeTracksDemandZeroCapacityAndRecovery() throws Exception {
        var service = new in.tomato.live.dispatch.SurgeService(jdbc, true, 1.0, 2.0);
        assertThat(service.measure().surgeLevel().name()).isEqualTo("NORMAL");
        var a = createFor(customer, 17.41);
        await().until(() -> count("SELECT count(*) FROM orders WHERE unmatched_since IS NOT NULL") == 1);
        assertThat(snapshot(customer, a).at("/delay/reason").asText()).isEqualTo("RIDER_UNAVAILABLE");
        assertThat(service.measure().surgeLevel().name()).isEqualTo("CRITICAL");
        assertThat(service.measure().surgeRatio()).isNull();
        var listener = listeners.getListenerContainer("dispatch");
        listener.stop();
        try {
            var courier = rider(1, 17.386);
            assertThat(service.measure().surgeLevel().name()).isEqualTo("HIGH");
            var b = createFor(customer, 17.412);
            assertThat(service.measure().surgeLevel().name()).isEqualTo("CRITICAL");
            assertThat(service.measure().busiestAreas().getFirst().pendingOrders()).isEqualTo(2);
            change(restaurant, b, "PICKED_UP").andExpect(status().isOk());
            change(restaurant, a, "PICKED_UP").andExpect(status().isOk());
            assertThat(service.measure().surgeLevel().name()).isEqualTo("NORMAL");
            assertThat(occupied(courier)).isZero();
        } finally {
            listener.start();
        }
    }

    private org.springframework.test.web.servlet.ResultActions question(Actor owner, UUID id) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/support/ask")
                .header("Authorization", owner.bearer()).contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("order_id", id, "question", "Where is my order?"))));
    }

    @Test
    void rollbackDoesNotPublishStatusAndHeartbeatKeepsThePreviousSnapshot() throws Exception {
        var order = placed();
        var connection = connect(customer, order);
        transactions.executeWithoutResult(tx -> {
            orders.change(order, new in.tomato.live.order.OrderService.Actor(customer.id(), Role.CUSTOMER),
                    in.tomato.live.order.OrderStatus.CANCELLED);
            tx.setRollbackOnly();
        });
        event(connection, "HEARTBEAT");
        assertThat(connection.getResponse().getContentAsString()).contains("PLACED").doesNotContain("CANCELLED");
        change(customer, order, "CANCELLED").andExpect(status().isOk());
        event(connection, "ORDER_CANCELLED");
    }

    @Test
    void defaultOrderBucketAllowsTheEvaluatorBurst() throws Exception {
        for (int n = 0; n < 300; n++) {
            place(customer, randomValue(), request).andExpect(status().isCreated());
        }
        assertThat(count("SELECT count(*) FROM orders WHERE customer_id = ?", customer.id())).isEqualTo(300);
        assertThat(redis.getExpire("tomato:limit:orders:" + customer.id())).isPositive();
    }

    @Test
    void distributedBucketsAreAtomicSeparateExpiringAndRefill() throws Exception {
        UUID id = placed();
        var responses = race(12, i -> question(customer, id));
        assertThat(responses).containsOnly(200, 429);
        assertThat(responses.stream().filter(code -> code == 200)).hasSize(3);
        question(customer, id).andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.status").value(429));
        var someone = actor(Role.CUSTOMER);
        UUID other = UUID.fromString(body(place(someone, randomValue(), request)).get("id").asText());
        question(someone, other).andExpect(status().isOk());
        String bucket = "tomato:limit:support:" + customer.id();
        assertThat(redis.getExpire(bucket)).isPositive();
        redis.opsForHash().put(bucket, "updated", "1");
        question(customer, id).andExpect(status().isOk());
        var courier = rider(1, 17.38);
        for (int i = 0; i < 12; i++) ping(courier, 17.38 + i * .001);
        assertThat(redis.getExpire("tomato:limit:location:" + courier.id())).isPositive();
    }

    @Test
    void distributedConnectionLimitReturnsRetryAfterAndReleasesOnCompletion() throws Exception {
        UUID id = placed();
        var one = connect(customer, id);
        var two = connect(customer, id);
        mvc.perform(get(path(id)).header("Authorization", customer.bearer())).andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
        assertThat(redis.opsForZSet().size("tomato:streams:" + customer.id())).isEqualTo(2);
        change(customer, id, "CANCELLED").andExpect(status().isOk());
        event(one, "ORDER_CANCELLED");
        event(two, "ORDER_CANCELLED");
        await().until(() -> Boolean.FALSE.equals(redis.hasKey("tomato:streams:" + customer.id())));
    }

    @Test
    void adminMetricsAreProtectedAndUseCommittedCounts() throws Exception {
        placed();
        var admin = org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                .jwt().authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"));
        for (String route : new String[]{"dashboard","dispatch/stats","surge","delays","tracking/stats"}) {
            var url = "/api/admin/" + route;
            mvc.perform(get(url)).andExpect(status().isUnauthorized());
            mvc.perform(get(url).header("Authorization", customer.bearer())).andExpect(status().isForbidden());
            mvc.perform(get(url).with(admin)).andExpect(status().isOk());
        }
        mvc.perform(get("/api/admin/dashboard").with(admin)).andExpect(jsonPath("$.total_orders").value(1))
                .andExpect(jsonPath("$.instance.scope").value("instance"));
        mvc.perform(get("/api/admin/delays").with(admin)).andExpect(jsonPath("$.payment_pending").value(1));
    }

    @Test
    void deliveryCoordinatesAreValidatedAndParticipateInCheckoutIdempotency() throws Exception {
        String key = randomValue();
        route(17.44);
        place(customer, key, request).andExpect(status().isCreated());
        place(customer, key, request).andExpect(status().isOk());
        route(17.46);
        place(customer, key, request).andExpect(status().isConflict());
        route(120);
        place(customer, randomValue(), request).andExpect(status().isBadRequest());
    }

    private Timestamp deadline(UUID order) {
        return jdbc.queryForObject("SELECT expected_delivery_at FROM orders WHERE id = ?", Timestamp.class, order);
    }
}
