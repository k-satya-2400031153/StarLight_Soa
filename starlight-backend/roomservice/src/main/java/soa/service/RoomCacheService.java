package soa.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import soa.model.Room;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Cache-aside for multi-filter room search.
 * <ul>
 *   <li><b>Anti-stampede:</b> every entry gets {@code ttl + random(0..jitter)} seconds so a burst of keys written
 *       together does not expire together.</li>
 *   <li><b>O(1) eviction:</b> keys embed a namespace version ({@code rooms:v{n}:...}). Any write bumps the version,
 *       which orphans every old key at once; orphans simply age out via TTL. No {@code KEYS}/{@code SCAN}.</li>
 *   <li><b>Degradation:</b> if Redis is disabled or unreachable the service transparently uses an in-process
 *       cache (and skips Redis for a few seconds after a failure so it does not pay the timeout on every request).</li>
 * </ul>
 */
@Service
public class RoomCacheService {

    private static final Logger log = LoggerFactory.getLogger(RoomCacheService.class);
    static final String VERSION_KEY = "rooms:cache:ver";
    private static final long REDIS_RETRY_AFTER_MS = 5_000;

    private record LocalEntry(String json, long expiresAtMs) {}

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final boolean redisEnabled;
    private final long ttlSeconds;
    private final long jitterSeconds;

    private final AtomicLong localVersion = new AtomicLong(0);
    private final Map<String, LocalEntry> local = new ConcurrentHashMap<>();
    private volatile long redisDownUntilMs = 0;

    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();
    private final Counter hitCounter;
    private final Counter missCounter;

    @Autowired
    public RoomCacheService(ObjectProvider<StringRedisTemplate> redisProvider,
                            ObjectMapper mapper,
                            @Value("${starlight.redis.enabled:true}") boolean redisEnabled,
                            @Value("${starlight.cache.ttl-seconds:60}") long ttlSeconds,
                            @Value("${starlight.cache.jitter-seconds:20}") long jitterSeconds,
                            ObjectProvider<MeterRegistry> registryProvider) {
        this(redisProvider.getIfAvailable(), mapper, redisEnabled, ttlSeconds, jitterSeconds,
                registryProvider.getIfAvailable());
    }

    public RoomCacheService(StringRedisTemplate redis, ObjectMapper mapper, boolean redisEnabled,
                            long ttlSeconds, long jitterSeconds, MeterRegistry registry) {
        this.redis = redis;
        this.mapper = mapper;
        this.redisEnabled = redisEnabled && redis != null;
        this.ttlSeconds = ttlSeconds;
        this.jitterSeconds = jitterSeconds;
        this.hitCounter = registry != null ? Counter.builder("starlight.room.cache.hits")
                .description("Room search cache hits").register(registry) : null;
        this.missCounter = registry != null ? Counter.builder("starlight.room.cache.misses")
                .description("Room search cache misses").register(registry) : null;
    }

    /** TTL = base + random jitter; public so tests can assert the bounds. */
    public Duration nextTtl() {
        long jitter = jitterSeconds <= 0 ? 0 : ThreadLocalRandom.current().nextLong(jitterSeconds + 1);
        return Duration.ofSeconds(ttlSeconds + jitter);
    }

    public List<Room> getOrLoadSearch(String keySuffix, Supplier<List<Room>> loader) {
        long ver = currentVersion();
        String key = "rooms:v" + ver + ":search:" + keySuffix;

        String cached = read(key);
        if (cached != null) {
            try {
                List<Room> rooms = mapper.readValue(cached, new TypeReference<List<Room>>() {});
                hits.incrementAndGet();
                if (hitCounter != null) hitCounter.increment();
                return rooms;
            } catch (Exception e) {
                log.warn("Discarding unreadable cache entry {}: {}", key, e.getMessage());
            }
        }

        misses.incrementAndGet();
        if (missCounter != null) missCounter.increment();
        List<Room> loaded = loader.get();
        try {
            write(key, mapper.writeValueAsString(loaded), nextTtl());
        } catch (Exception e) {
            log.warn("Could not cache {}: {}", key, e.getMessage());
        }
        return loaded;
    }

    /** O(1): bump the namespace version so every previously written key becomes unreachable. */
    public void evictAll() {
        localVersion.incrementAndGet();
        local.clear();
        if (redisUsable()) {
            try {
                redis.opsForValue().increment(VERSION_KEY);
            } catch (Exception e) {
                markRedisDown(e);
            }
        }
    }

    /** Evict once the surrounding transaction commits, so a concurrent reader cannot re-cache pre-commit data. */
    public void evictAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictAll();
                }
            });
        } else {
            evictAll();
        }
    }

    public Map<String, Object> getStats() {
        long h = hits.get();
        long m = misses.get();
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("hits", h);
        stats.put("misses", m);
        stats.put("hitRatio", (h + m) == 0 ? 0.0 : (double) h / (h + m));
        stats.put("namespaceVersion", currentVersion());
        stats.put("backend", redisUsable() ? "redis" : "in-process");
        return stats;
    }

    // ---------------------------------------------------------------- internals

    private long currentVersion() {
        if (redisUsable()) {
            try {
                String v = redis.opsForValue().get(VERSION_KEY);
                if (v != null) return Long.parseLong(v);
                return 0L;
            } catch (Exception e) {
                markRedisDown(e);
            }
        }
        return localVersion.get();
    }

    private String read(String key) {
        if (redisUsable()) {
            try {
                return redis.opsForValue().get(key);
            } catch (Exception e) {
                markRedisDown(e);
            }
        }
        LocalEntry entry = local.get(key);
        if (entry == null) return null;
        if (entry.expiresAtMs() < System.currentTimeMillis()) {
            local.remove(key);
            return null;
        }
        return entry.json();
    }

    private void write(String key, String json, Duration ttl) {
        if (redisUsable()) {
            try {
                redis.opsForValue().set(key, json, ttl);
                return;
            } catch (Exception e) {
                markRedisDown(e);
            }
        }
        local.put(key, new LocalEntry(json, System.currentTimeMillis() + ttl.toMillis()));
    }

    private boolean redisUsable() {
        return redisEnabled && System.currentTimeMillis() >= redisDownUntilMs;
    }

    private void markRedisDown(Exception e) {
        redisDownUntilMs = System.currentTimeMillis() + REDIS_RETRY_AFTER_MS;
        log.warn("Redis unavailable, using in-process room cache for {}s: {}", REDIS_RETRY_AFTER_MS / 1000, e.getMessage());
    }
}
