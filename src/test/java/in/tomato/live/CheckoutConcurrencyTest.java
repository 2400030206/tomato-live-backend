package in.tomato.live;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CheckoutConcurrencyTest extends CheckoutApiTest {
    @FunctionalInterface
    interface Request {
        ResultActions send(int index) throws Exception;
    }

    private List<Integer> race(int count, Request request) throws Exception {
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

    @Test
    void fiftySimultaneousOrdersProduceOneOrderOneLineAndOneHistoryEntry() throws Exception {
        var key = randomValue();
        var ids = ConcurrentHashMap.<String>newKeySet();
        var results = race(50, i -> {
            var response = place(customer, key, request);
            ids.add(body(response).path("id").asText());
            return response;
        });
        assertThat(results).containsOnly(201, 200).containsOnlyOnce(201);
        var id = jdbc.queryForObject("SELECT id FROM orders WHERE customer_id = ?", UUID.class, customer.id());
        assertThat(ids).containsExactly(id.toString());
        read(customer, id).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.history.length()").value(1));
    }

    @Test
    void competingPayloadsCannotReplaceTheWinningOrder() throws Exception {
        var key = randomValue();
        var payloads = List.of(request, Map.of("restaurant_id", restaurant.id(), "total", 99));
        var results = race(2, i -> place(customer, key, payloads.get(i)));
        assertThat(results).containsExactlyInAnyOrder(201, 409);
        place(customer, key, payloads.get(results.indexOf(201))).andExpect(status().isOk());
        place(customer, key, payloads.get(results.indexOf(409))).andExpect(status().isConflict());
    }

    @Test
    void simultaneousPaymentRetriesAndAcceptanceHaveOneWinnerEach() throws Exception {
        UUID id = placed();
        String payload = event(id, randomValue(), "150");
        String signature = sign(payload, Instant.now().getEpochSecond());
        assertThat(race(50, i -> webhook(payload, signature))).containsOnly(200, 409).containsOnlyOnce(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_events WHERE order_id = ?", Integer.class, id))
                .isOne();
        assertThat(race(10, i -> change(restaurant, id, "ACCEPTED"))).containsOnly(200, 409).containsOnlyOnce(200);
        read(customer, id).andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.history.length()").value(2));
    }

    @Test
    void oneEventIdCannotPayTwoOrdersEvenWhenRowLocksAreDifferent() throws Exception {
        var orders = List.of(placed(), placed());
        var eventId = randomValue();
        assertThat(race(2, i -> signed(event(orders.get(i), eventId, "150"))))
                .containsExactlyInAnyOrder(200, 409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_events WHERE event_id = ?", Integer.class, eventId))
                .isOne();
    }
}
