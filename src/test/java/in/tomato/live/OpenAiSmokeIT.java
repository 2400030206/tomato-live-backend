package in.tomato.live;

import in.tomato.live.support.SupportService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

// Explicit opt-in. Surefire's ordinary *Test pattern excludes this hosted request.
@TestPropertySource(properties = "AI_ENABLED=true")
class OpenAiSmokeIT extends CheckoutApiTest {
    @Autowired SupportService support;
    @Autowired MeterRegistry metrics;

    @Test
    void livePaymentTool() throws Exception {
        assumeTrue(System.getenv("OPENAI_API_KEY") != null && !System.getenv("OPENAI_API_KEY").isBlank());
        var answer = support.answer(support.authorize(customer.id(), placed()), "Has my payment succeeded?");
        assertThat(answer.responseSource()).isEqualTo("AI_TOOL_CALL");
        assertThat(metrics.get("tomato.ai.tools").tag("tool", "getPaymentStatus").counter().count()).isPositive();
        assertThat(answer.answer()).contains("No payment");
    }
}
