package in.tomato.live;

import in.tomato.live.limits.RateLimits;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RateLimitsTest {
    @Test
    void redisOutageFailsOpenAndIsCounted() {
        var redis = mock(StringRedisTemplate.class, invocation -> {
            throw new RedisConnectionFailureException("unavailable");
        });
        var metrics = new SimpleMeterRegistry();
        var limits = new RateLimits(redis, metrics, true, 10, 10, 300, 10, 60, 60, 30, 5, 1800);
        var req = new MockHttpServletRequest();
        req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/auth/login");
        assertThat(limits.preHandle(req, new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(metrics.get("tomato.limits.unavailable").counter().count()).isOne();
    }
}
