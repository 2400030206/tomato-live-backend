package in.tomato.live.tracking;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static in.tomato.live.tracking.TrackingNotice.Type.*;

@Component
public class TrackingStreams {
    private final ConcurrentHashMap<UUID, Set<Client>> clients = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor writers = new ThreadPoolExecutor(4, 16, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256), Thread.ofPlatform().daemon().name("sse-write-", 0).factory());
    private final long timeout;
    private final TrackingService tracking;

    public TrackingStreams(TrackingService tracking, @Value("${tomato.sse.timeout-seconds}") long seconds) {
        this.tracking = tracking;
        if (seconds < 1) throw new IllegalArgumentException("SSE timeout must be positive");
        this.timeout = seconds * 1000;
    }

    public SseEmitter open(UUID order, UUID customer, Runnable release) {
        var client = new Client(order, customer, release);
        clients.compute(order, (key, existing) -> {
            var set = existing == null ? ConcurrentHashMap.<Client>newKeySet() : existing;
            set.add(client);
            return set;
        });
        try {
            // Re-read after registering to cover a commit between authorization and registration.
            client.start(tracking.owned(order, customer));
            return client.emitter;
        } catch (IOException | RuntimeException e) {
            client.close();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Tracking connection failed");
        }
    }

    public int size() {
        return clients.values().stream().mapToInt(Set::size).sum();
    }

    public Set<UUID> orders() {
        return Set.copyOf(clients.keySet());
    }

    void refresh(UUID order, TrackingNotice.Type type) {
        var set = clients.get(order);
        if (set == null || set.isEmpty()) return;
        var data = tracking.facts(order);
        var snapshot = tracking.snapshot(data);
        for (var client : set) {
            if (client.customer.equals(data.customer())) client.enqueue(type, snapshot);
        }
    }

    @PreDestroy
    void shutdown() {
        clients.values().forEach(set -> set.forEach(Client::close));
        writers.shutdownNow();
    }

    private record Frame(TrackingNotice.Type type, TrackingSnapshot value) {}

    private final class Client {
        private final SseEmitter emitter = new SseEmitter(timeout);
        private final UUID order;
        private final UUID customer;
        private final Runnable release;
        private final ArrayDeque<Frame> queue = new ArrayDeque<>();
        private final AtomicBoolean closed = new AtomicBoolean();
        private boolean draining = true;
        private boolean wasStale;
        private java.time.Instant lastUpdate = java.time.Instant.MIN;

        Client(UUID order, UUID customer, Runnable release) {
            this.order = order;
            this.customer = customer;
            this.release = release;
            emitter.onCompletion(this::cleanup);
            emitter.onTimeout(this::close);
            emitter.onError(ex -> cleanup());
        }

        void start(TrackingSnapshot initial) throws IOException {
            send(ORDER_SNAPSHOT, initial);
            if (initial.terminal()) finish(initial);
            else schedule();
        }

        void enqueue(TrackingNotice.Type type, TrackingSnapshot data) {
            boolean overflow;
            synchronized (queue) {
                if (closed.get()) return;
                overflow = queue.size() >= 16;
                if (!overflow) {
                    queue.addLast(new Frame(type, data));
                    if (draining) return;
                    draining = true;
                }
            }
            if (overflow) close();
            else schedule();
        }

        private void schedule() {
            try {
                writers.execute(this::drain);
            } catch (RejectedExecutionException saturated) {
                close();
            }
        }

        private void drain() {
            try {
                while (!closed.get()) {
                    Frame frame;
                    synchronized (queue) {
                        frame = queue.pollFirst();
                        if (frame == null) {
                            draining = false;
                            return;
                        }
                    }
                    var data = frame.value();
                    if (data.updatedAt().isBefore(lastUpdate)) continue;
                    if (data.terminal()) {
                        finish(data);
                        return;
                    }
                    var type = data.locationStale() && !wasStale ? RIDER_LOCATION_STALE : frame.type();
                    send(type, data);
                    if (type == RIDER_LOCATION_UPDATED || type == RIDER_ASSIGNED) send(ETA_UPDATED, data);
                }
            } catch (IOException | RuntimeException disconnected) {
                close();
            }
        }

        private void finish(TrackingSnapshot data) throws IOException {
            send(data.status() == in.tomato.live.order.OrderStatus.DELIVERED ? ORDER_DELIVERED : ORDER_CANCELLED, data);
            close();
        }

        private void send(TrackingNotice.Type type, TrackingSnapshot data) throws IOException {
            emitter.send(SseEmitter.event().id(UUID.randomUUID().toString()).name(type.name())
                    .data(data, MediaType.APPLICATION_JSON));
            lastUpdate = data.updatedAt();
            wasStale = data.locationStale();
        }

        private void cleanup() {
            if (!closed.compareAndSet(false, true)) return;
            clients.computeIfPresent(order, (key, set) -> {
                set.remove(this);
                return set.isEmpty() ? null : set;
            });
            release.run();
        }

        private void close() {
            cleanup();
            emitter.complete();
        }
    }
}
