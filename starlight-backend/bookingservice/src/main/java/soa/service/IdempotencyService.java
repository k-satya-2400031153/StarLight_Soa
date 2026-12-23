package soa.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import soa.exception.IdempotencyConflictException;
import soa.model.Booking;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Exactly-once semantics for {@code POST /api/bookings} using the {@code Idempotency-Key} header.
 * <p>
 * Redis stores {@code idem:booking:{key}:result} (the first response, with TTL) and a short in-flight lock
 * {@code idem:booking:{key}:lock}. A retry with the same key either replays the stored response or waits for the in-flight
 * original; it never creates a second booking and never decrements stock twice. Reusing a key with a DIFFERENT
 * payload is rejected (400). Only successes are stored, so a failed attempt can be retried with the same key.
 * Without Redis the same contract is kept in-process (single-instance).
 */
@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);
    private static final Duration LOCK_TTL = Duration.ofSeconds(30);
    private static final long WAIT_FOR_INFLIGHT_MS = 5_000;
    private static final long REDIS_RETRY_AFTER_MS = 5_000;

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final boolean redisEnabled;
    private final Duration ttl;
    private volatile long redisDownUntilMs = 0;

    private static final class Slot {
        final String fingerprint;
        final CompletableFuture<Booking> future = new CompletableFuture<>();
        volatile long expiresAtMs = Long.MAX_VALUE;
        Slot(String fingerprint) { this.fingerprint = fingerprint; }
    }

    private final ConcurrentHashMap<String, Slot> local = new ConcurrentHashMap<>();

    @Autowired
    public IdempotencyService(ObjectProvider<StringRedisTemplate> redisProvider,
                              ObjectMapper mapper,
                              @Value("${starlight.redis.enabled:true}") boolean redisEnabled,
                              @Value("${starlight.idempotency.ttl-seconds:86400}") long ttlSeconds) {
        this.redis = redisProvider.getIfAvailable();
        this.mapper = mapper;
        this.redisEnabled = redisEnabled && this.redis != null;
        this.ttl = Duration.ofSeconds(ttlSeconds);
    }

    public Booking executeIdempotent(String key, String fingerprint, Supplier<Booking> action) {
        if (key == null || key.isBlank()) {
            return action.get();
        }
        if (redisUsable()) {
            try {
                return executeWithRedis(key.trim(), fingerprint, action);
            } catch (RedisUnavailable e) {
                markRedisDown(e.getCause());
            }
        }
        return executeLocal(key.trim(), fingerprint, action);
    }

    // ------------------------------------------------------------------ Redis path

    private Booking executeWithRedis(String key, String fingerprint, Supplier<Booking> action) {
        String resultKey = "idem:booking:" + key + ":result";
        String lockKey = "idem:booking:" + key + ":lock";
        try {
            Booking replay = readStored(resultKey, fingerprint);
            if (replay != null) return replay;

            Boolean acquired = redis.opsForValue().setIfAbsent(lockKey, "1", LOCK_TTL);
            if (!Boolean.TRUE.equals(acquired)) {
                long deadline = System.currentTimeMillis() + WAIT_FOR_INFLIGHT_MS;
                while (System.currentTimeMillis() < deadline) {
                    sleep(100);
                    replay = readStored(resultKey, fingerprint);
                    if (replay != null) return replay;
                }
                throw new IdempotencyConflictException(
                        "A request with this Idempotency-Key is still being processed. Retry shortly.");
            }
            try {
                Booking created = action.get();
                try {
                    redis.opsForValue().set(resultKey, mapper.writeValueAsString(
                            mapper.createObjectNode().put("fp", fingerprint).set("booking", mapper.valueToTree(created))), ttl);
                } catch (Exception storeFailure) {
                    log.warn("Booking {} created but idempotency result could not be stored: {}", created.getBookingId(), storeFailure.getMessage());
                }
                return created;
            } finally {
                try { redis.delete(lockKey); } catch (Exception ignore) { /* lock expires on its own */ }
            }
        } catch (org.springframework.data.redis.RedisConnectionFailureException | org.springframework.data.redis.RedisSystemException e) {
            throw new RedisUnavailable(e);
        }
    }

    private Booking readStored(String resultKey, String fingerprint) {
        String json = redis.opsForValue().get(resultKey);
        if (json == null) return null;
        try {
            JsonNode node = mapper.readTree(json);
            String storedFp = node.path("fp").asText("");
            if (!storedFp.equals(fingerprint)) {
                throw new IllegalArgumentException("Idempotency-Key was already used with a different request payload");
            }
            return mapper.treeToValue(node.get("booking"), Booking.class);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Unreadable idempotency record {}: {}", resultKey, e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------- in-process path

    private Booking executeLocal(String key, String fingerprint, Supplier<Booking> action) {
        purgeExpired();
        Slot mine = new Slot(fingerprint);
        Slot existing = local.putIfAbsent(key, mine);
        if (existing != null) {
            if (!existing.fingerprint.equals(fingerprint)) {
                throw new IllegalArgumentException("Idempotency-Key was already used with a different request payload");
            }
            try {
                return existing.future.get(WAIT_FOR_INFLIGHT_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                throw new IdempotencyConflictException(
                        "A request with this Idempotency-Key is still being processed. Retry shortly.");
            } catch (ExecutionException e) {
                if (e.getCause() instanceof RuntimeException re) throw re;
                throw new IllegalStateException(e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IdempotencyConflictException("Interrupted while waiting for the in-flight request");
            }
        }
        try {
            Booking created = action.get();
            mine.expiresAtMs = System.currentTimeMillis() + ttl.toMillis();
            mine.future.complete(created);
            return created;
        } catch (RuntimeException e) {
            local.remove(key, mine);          // failures are not cached: client may retry with the same key
            mine.future.completeExceptionally(e);
            throw e;
        }
    }

    private void purgeExpired() {
        if (local.size() < 5_000) return;
        long now = System.currentTimeMillis();
        local.entrySet().removeIf(e -> e.getValue().expiresAtMs < now);
    }

    // --------------------------------------------------------------------- helpers

    private boolean redisUsable() {
        return redisEnabled && System.currentTimeMillis() >= redisDownUntilMs;
    }

    private void markRedisDown(Throwable t) {
        redisDownUntilMs = System.currentTimeMillis() + REDIS_RETRY_AFTER_MS;
        log.warn("Redis unavailable, idempotency falls back to in-process store for {}s: {}",
                REDIS_RETRY_AFTER_MS / 1000, t == null ? "?" : t.getMessage());
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static final class RedisUnavailable extends RuntimeException {
        RedisUnavailable(Throwable cause) { super(cause); }
    }
}
