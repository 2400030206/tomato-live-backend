package in.tomato.live;

import com.fasterxml.jackson.databind.JsonNode;
import in.tomato.live.account.Role;
import in.tomato.live.order.OrderService;
import in.tomato.live.order.OrderStatus;
import in.tomato.live.rider.RiderLocationService;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DispatchIntegrationTest extends DeliveryApiTest {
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
}
