package soa.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Redis-backed Token-Bucket rate limiter executed atomically via Lua script.
 * Degrades cleanly to a synchronized in-process Token Bucket when Redis is disabled or unreachable.
 * Returns HTTP 429 with {@code Retry-After}, {@code X-RateLimit-Limit}, and {@code X-RateLimit-Remaining}.
 */
@Component
public class RateLimiterInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterInterceptor.class);
    private static final long REDIS_RETRY_AFTER_MS = 5_000;

    // Atomic Redis Token Bucket: KEYS[1]=bucketKey, ARGV[1]=capacity, ARGV[2]=refillPerSec, ARGV[3]=nowMs
    // Returns {allowed (0|1), remainingTokensFloor, retryAfterSeconds}
    private static final String TOKEN_BUCKET_LUA = """
            local key = KEYS[1]
            local capacity = tonumber(ARGV[1])
            local refillRate = tonumber(ARGV[2])
            local nowMs = tonumber(ARGV[3])
            local data = redis.call('HMGET', key, 'tokens', 'ts')
            local tokens = tonumber(data[1])
            local lastTs = tonumber(data[2])
            if tokens == nil or lastTs == nil then
                tokens = capacity
                lastTs = nowMs
            else
                local elapsedSec = math.max(0, (nowMs - lastTs) / 1000.0)
                tokens = math.min(capacity, tokens + elapsedSec * refillRate)
                lastTs = nowMs
            end
            local allowed = 0
            local retryAfter = 0
            if tokens >= 1.0 then
                tokens = tokens - 1.0
                allowed = 1
            else
                retryAfter = math.ceil((1.0 - tokens) / math.max(refillRate, 0.001))
            end
            redis.call('HMSET', key, 'tokens', tostring(tokens), 'ts', tostring(lastTs))
            local ttlSec = math.max(60, math.ceil((capacity / math.max(refillRate, 0.001)) * 2))
            redis.call('EXPIRE', key, ttlSec)
            return {allowed, math.floor(tokens), retryAfter}
            """;

    private final DefaultRedisScript<List> script;
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper = new ObjectMapper();
    private final boolean redisEnabled;
    private final boolean enabled;
    private final int capacity;
    private final double refillPerSecond;
    private volatile long redisDownUntilMs = 0;

    private static final class LocalBucket {
        double tokens;
        long lastTsMs;
        LocalBucket(double tokens, long nowMs) { this.tokens = tokens; this.lastTsMs = nowMs; }
    }

    private final ConcurrentHashMap<String, LocalBucket> localBuckets = new ConcurrentHashMap<>();

    public record Decision(boolean allowed, int remaining, long retryAfterSeconds) {}

    @Autowired
    public RateLimiterInterceptor(ObjectProvider<StringRedisTemplate> redisProvider,
                                  @Value("${starlight.redis.enabled:true}") boolean redisEnabled,
                                  @Value("${starlight.ratelimit.enabled:true}") boolean enabled,
                                  @Value("${starlight.ratelimit.capacity:60}") int capacity,
                                  @Value("${starlight.ratelimit.refill-per-second:10}") double refillPerSecond) {
        this(redisProvider.getIfAvailable(), redisEnabled, enabled, capacity, refillPerSecond);
    }

    public RateLimiterInterceptor(StringRedisTemplate redis, boolean redisEnabled, boolean enabled,
                                  int capacity, double refillPerSecond) {
        this.redis = redis;
        this.redisEnabled = redisEnabled && redis != null;
        this.enabled = enabled;
        this.capacity = Math.max(1, capacity);
        this.refillPerSecond = Math.max(0.01, refillPerSecond);
        this.script = new DefaultRedisScript<>();
        this.script.setScriptText(TOKEN_BUCKET_LUA);
        this.script.setResultType(List.class);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!enabled || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String clientKey = resolveClientKey(request);
        Decision d = tryConsume(clientKey);
        response.setHeader("X-RateLimit-Limit", String.valueOf(capacity));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(Math.max(0, d.remaining())));

        if (!d.allowed()) {
            long retrySec = Math.max(1L, d.retryAfterSeconds());
            response.setHeader("Retry-After", String.valueOf(retrySec));
            response.setStatus(429);
            response.setContentType("application/json");
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("timestamp", Instant.now().toString());
            body.put("status", 429);
            body.put("error", "Too Many Requests");
            body.put("message", "Rate limit exceeded. Retry after " + retrySec + "s.");
            body.put("retryAfterSeconds", retrySec);
            body.put("path", request.getRequestURI());
            response.getWriter().write(mapper.writeValueAsString(body));
            return false;
        }
        return true;
    }

    public Decision tryConsume(String clientKey) {
        long nowMs = System.currentTimeMillis();
        if (redisEnabled && nowMs >= redisDownUntilMs) {
            try {
                @SuppressWarnings("unchecked")
                List<Object> res = redis.execute(
                        script,
                        Collections.singletonList("rl:tb:" + clientKey),
                        String.valueOf(capacity),
                        String.valueOf(refillPerSecond),
                        String.valueOf(nowMs));
                if (res != null && res.size() >= 3) {
                    boolean allowed = ((Number) res.get(0)).longValue() == 1L;
                    int remaining = ((Number) res.get(1)).intValue();
                    long retryAfter = ((Number) res.get(2)).longValue();
                    return new Decision(allowed, remaining, retryAfter);
                }
            } catch (Exception e) {
                redisDownUntilMs = nowMs + REDIS_RETRY_AFTER_MS;
                log.warn("Redis rate limiter unavailable, using in-process token bucket for {}s: {}",
                        REDIS_RETRY_AFTER_MS / 1000, e.getMessage());
            }
        }
        return consumeLocal(clientKey, nowMs);
    }

    private Decision consumeLocal(String clientKey, long nowMs) {
        LocalBucket bucket = localBuckets.computeIfAbsent(clientKey, k -> new LocalBucket(capacity, nowMs));
        synchronized (bucket) {
            double elapsedSec = Math.max(0.0, (nowMs - bucket.lastTsMs) / 1000.0);
            bucket.tokens = Math.min(capacity, bucket.tokens + elapsedSec * refillPerSecond);
            bucket.lastTsMs = nowMs;
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
                return new Decision(true, (int) Math.floor(bucket.tokens), 0);
            }
            long retryAfter = (long) Math.ceil((1.0 - bucket.tokens) / refillPerSecond);
            return new Decision(false, 0, Math.max(1L, retryAfter));
        }
    }

    public void resetLocalBuckets() {
        localBuckets.clear();
    }

    private String resolveClientKey(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        String addr = request.getRemoteAddr();
        return (addr == null || addr.isBlank()) ? "anonymous" : addr;
    }
}
