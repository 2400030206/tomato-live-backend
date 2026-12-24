package in.tomato.live.limits;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class RateLimits implements HandlerInterceptor, WebMvcConfigurer {
    // Redis controls the clock and runs refill, debit and expiry as one operation.
    private static final RedisScript<Long> BUCKET = RedisScript.of("""
            local t = redis.call('TIME')
            local now = t[1]*1000 + math.floor(t[2]/1000)
            local rate = tonumber(ARGV[1])
            local values = redis.call('HMGET', KEYS[1], 'tokens', 'updated')
            local elapsed = math.max(0, now - (tonumber(values[2]) or now))
            local tokens = math.min(rate, (tonumber(values[1]) or rate) + elapsed * rate / 60000)
            local wait = 0
            if tokens >= 1 then
                tokens = tokens - 1
            else
                wait = math.ceil((1-tokens)*60/rate)
            end
            redis.call('HSET', KEYS[1], 'tokens', tokens, 'updated', now)
            redis.call('EXPIRE', KEYS[1], 120)
            return wait
            """, Long.class);

    private static final RedisScript<Long> CONNECTION = RedisScript.of("""
            local t = redis.call('TIME')
            local now = t[1]*1000 + math.floor(t[2]/1000)
            local duration = tonumber(ARGV[2])
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now)
            if redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[1]) then
                local oldest = redis.call('ZRANGE', KEYS[1], 0, 0, 'WITHSCORES')
                return math.max(1, math.ceil((tonumber(oldest[2])-now)/1000))
            end
            redis.call('ZADD', KEYS[1], now + duration, ARGV[3])
            redis.call('PEXPIRE', KEYS[1], duration + 1000)
            return 0
            """, Long.class);

    private record Limit(String scope, int rate, boolean authenticated) {}
    private final StringRedisTemplate redis;
    private final MeterRegistry metrics;
    private final boolean enabled;
    private final int connections;
    private final long timeout;
    private final Map<String, Limit> rules;

    public RateLimits(StringRedisTemplate redis, MeterRegistry metrics,
                      @Value("${RATE_LIMIT_ENABLED:true}") boolean enabled,
                      @Value("${RATE_LIMIT_LOGIN:10}") int login,
                      @Value("${RATE_LIMIT_REGISTER:10}") int registration,
                      @Value("${RATE_LIMIT_ORDERS:300}") int orders,
                      @Value("${RATE_LIMIT_SUPPORT:10}") int support,
                      @Value("${RATE_LIMIT_LOCATION:60}") int location,
                      @Value("${RATE_LIMIT_EVALUATION:60}") int evaluation,
                      @Value("${RATE_LIMIT_TRACKING:30}") int tracking,
                      @Value("${RATE_LIMIT_CONNECTIONS:5}") int connections,
                      @Value("${tomato.sse.timeout-seconds}") long timeout) {
        this.redis = redis;
        this.metrics = metrics;
        this.enabled = enabled;
        this.connections = connections;
        this.timeout = timeout;
        rules = Map.of(
                "/api/auth/login", new Limit("login", login, false),
                "/api/auth/register", new Limit("registration", registration, false),
                "/api/orders", new Limit("orders", orders, true),
                "/api/support/ask", new Limit("support", support, true),
                "/api/riders/{id}/location", new Limit("location", location, true),
                "/api/eval/actors", new Limit("evaluation", evaluation, false),
                "/api/orders/{id}/track", new Limit("tracking", tracking, true));
        if (connections < 1 || rules.values().stream().anyMatch(rule -> rule.rate() < 1)) {
            throw new IllegalArgumentException("Rate limits must be positive");
        }
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!enabled || request.getDispatcherType() != DispatcherType.REQUEST) return true;
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        var rule = pattern == null ? null : rules.get(pattern.toString());
        if (rule == null) return true;
        // Never trust a caller-supplied forwarding header or use a bearer token as a Redis key.
        String identity = request.getRemoteAddr();
        if (rule.authenticated()) {
            if (!(request.getUserPrincipal() instanceof JwtAuthenticationToken auth)) return true;
            identity = auth.getToken().getSubject();
        }
        check(BUCKET, "tomato:limit:" + rule.scope() + ":" + identity, response, Integer.toString(rule.rate()));
        return true;
    }

    public Runnable lease(UUID customer, HttpServletResponse response) {
        if (!enabled) return () -> {};
        String key = "tomato:streams:" + customer;
        String id = UUID.randomUUID().toString();
        if (!check(CONNECTION, key, response, Integer.toString(connections), Long.toString(timeout * 1000), id)) {
            return () -> {};
        }
        return () -> {
            try {
                redis.opsForZSet().remove(key, id);
            } catch (DataAccessException unavailable) {
                metrics.counter("tomato.limits.unavailable").increment();
            }
        };
    }

    private boolean check(RedisScript<Long> script, String key, HttpServletResponse response, String... args) {
        try {
            Long wait = redis.execute(script, List.of(key), (Object[]) args);
            if (wait != null && wait > 0) {
                metrics.counter("tomato.limits.rejected").increment();
                response.setHeader(HttpHeaders.RETRY_AFTER, wait.toString());
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many requests. Please retry later");
            }
            return true;
        } catch (DataAccessException unavailable) {
            metrics.counter("tomato.limits.unavailable").increment();
            return false;
        }
    }
}
