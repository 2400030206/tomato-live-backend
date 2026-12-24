package in.tomato.live.tracking;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.event.TransactionalEventListener;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "tomato.dispatch.workers-enabled", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class TrackingBus {
    private static final String CHANNEL = "tomato.tracking.v1";
    private final StringRedisTemplate redis;
    private final TrackingStreams streams;
    private final TrackingService tracking;
    // Overload can drop a notification. The next heartbeat reads a fresh snapshot.
    private final ThreadPoolExecutor events = new ThreadPoolExecutor(3, 6, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(512), Thread.ofPlatform().daemon().name("tracking-", 0).factory(),
            new ThreadPoolExecutor.DiscardPolicy());

    @Bean
    RedisMessageListenerContainer trackingSubscriber(RedisConnectionFactory connection) {
        var subscriber = new RedisMessageListenerContainer();
        subscriber.setConnectionFactory(connection);
        subscriber.setTaskExecutor(events);
        subscriber.addMessageListener((message, pattern) -> {
            try {
                String[] parts = new String(message.getBody(), StandardCharsets.US_ASCII).split("/", 2);
                if (parts.length == 2) streams.refresh(UUID.fromString(parts[0]), TrackingNotice.Type.valueOf(parts[1]));
            } catch (RuntimeException failed) {
                log.warn("Missed tracking update ({})", failed.getClass().getSimpleName());
            }
        }, new ChannelTopic(CHANNEL));
        return subscriber;
    }

    @TransactionalEventListener
    public void committed(TrackingNotice notice) {
        events.execute(() -> {
            if (notice.order() != null) publish(notice.order(), notice.type());
            if (notice.rider() != null) {
                for (UUID order : tracking.activeIds(notice.rider())) {
                    if (!order.equals(notice.order())) publish(order, notice.order() == null
                            ? notice.type() : TrackingNotice.Type.ETA_UPDATED);
                }
            }
        });
    }

    private void publish(UUID order, TrackingNotice.Type type) {
        try {
            redis.convertAndSend(CHANNEL, order + "/" + type.name());
        } catch (RuntimeException unavailable) {
            streams.refresh(order, type);
        }
    }

    @Scheduled(fixedRateString = "${tomato.sse.heartbeat-seconds}", timeUnit = TimeUnit.SECONDS)
    public void heartbeat() {
        for (var order : streams.orders()) {
            events.execute(() -> streams.refresh(order, TrackingNotice.Type.HEARTBEAT));
        }
    }

    @PreDestroy
    void stop() {
        events.shutdownNow();
    }
}
