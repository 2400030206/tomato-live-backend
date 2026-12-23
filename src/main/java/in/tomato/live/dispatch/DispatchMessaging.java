package in.tomato.live.dispatch;

import in.tomato.live.rider.RiderLocationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "tomato.dispatch.workers-enabled", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
class DispatchMessaging {
    static final String QUEUE = "tomato.dispatch";
    static final String DEAD = QUEUE + ".dead";
    private static final String EXCHANGE = QUEUE + ".events";

    private final RabbitTemplate rabbit;
    private final DispatchOutbox outbox;
    private final DispatchService dispatch;
    private final RiderLocationService locations;

    @Bean
    Declarables dispatchTopology() {
        var exchange = new DirectExchange(EXCHANGE);
        var deadExchange = new DirectExchange(DEAD);
        var queue = QueueBuilder.durable(QUEUE).deadLetterExchange(DEAD).deadLetterRoutingKey(DEAD).build();
        var dead = QueueBuilder.durable(DEAD).build();
        return new Declarables(exchange, deadExchange, queue, dead,
                BindingBuilder.bind(queue).to(exchange).with(QUEUE),
                BindingBuilder.bind(dead).to(deadExchange).with(DEAD));
    }

    @Scheduled(fixedDelay = 200)
    void publish() {
        for (int i = 0; i < 50; i++) {
            var claim = outbox.claim();
            if (claim.isEmpty()) {
                return;
            }
            long id = claim.get();
            try {
                var correlation = new CorrelationData();
                var properties = new MessageProperties();
                properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                properties.setContentType(MessageProperties.CONTENT_TYPE_TEXT_PLAIN);
                properties.setMessageId(Long.toString(id));
                var message = new Message(Long.toString(id).getBytes(StandardCharsets.US_ASCII), properties);
                rabbit.send(EXCHANGE, QUEUE, message, correlation);
                var confirm = correlation.getFuture().get(5, TimeUnit.SECONDS);
                if (!confirm.isAck() || correlation.getReturned() != null) {
                    throw new IllegalStateException("Dispatch was not routed and confirmed");
                }
                outbox.confirmed(id);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return; // Lease expiry recovers this event.
            } catch (Exception failure) {
                log.warn("Retrying dispatch event {} after {}", id, failure.getClass().getSimpleName());
                outbox.failed(id);
                return;
            }
        }
    }

    @RabbitListener(id = "dispatch", queues = QUEUE)
    void receive(Message message) {
        long id = Long.parseLong(new String(message.getBody(), StandardCharsets.US_ASCII));
        dispatch.consume(id);
    }

    @Scheduled(fixedDelay = 250)
    void expire() {
        for (int i = 0; i < 50 && dispatch.expireOne(); i++) {
            // Each call commits and releases its locks before processing another order.
        }
    }

    @Scheduled(fixedDelay = 1000)
    void removeStale() {
        locations.removeStale();
    }

    @Scheduled(fixedDelay = 15000)
    void restoreIndex() {
        locations.rebuild();
    }
}
