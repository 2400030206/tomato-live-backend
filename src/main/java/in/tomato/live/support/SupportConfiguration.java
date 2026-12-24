package in.tomato.live.support;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
public class SupportConfiguration {
    @Bean
    MeterRegistry metrics() {
        return new SimpleMeterRegistry();
    }

    @Bean
    public ChatModel supportModel(@Value("${AI_ENABLED:false}") boolean enabled,
                           @Value("${OPENAI_API_KEY:}") String key,
                           @Value("${OPENAI_MODEL:gpt-4.1-mini}") String model,
                           @Value("${AI_TIMEOUT_SECONDS:15}") int timeout,
                           @Value("${AI_MAX_OUTPUT_TOKENS:300}") int maxTokens) {
        if (!enabled || key.isBlank() || model.isBlank()) return null;
        return OpenAiChatModel.builder()
                .apiKey(key).modelName(model).timeout(Duration.ofSeconds(Math.clamp(timeout, 1, 60)))
                .maxCompletionTokens(Math.clamp(maxTokens, 16, 2048)).maxRetries(0)
                .store(false).parallelToolCalls(false).logRequests(false).logResponses(false).build();
    }
}
