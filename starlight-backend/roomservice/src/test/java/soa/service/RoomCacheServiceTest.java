package soa.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import soa.model.Room;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

public class RoomCacheServiceTest {

    @Test
    @DisplayName("[Cache-Aside] Hits cached result on repeat query, applies jittered TTL, and evicts in O(1) via namespace bump")
    void cacheHitMissJitterAndVersionedEviction() {
        RoomCacheService cache = new RoomCacheService((StringRedisTemplate) null, new ObjectMapper(), false, 60, 20, (MeterRegistry) null);
        AtomicInteger dbCalls = new AtomicInteger(0);

        Room r = new Room("Villa A", "VILLA", "Bali", "Desc", 50000, 4, "Pool", "img.jpg", true, 5, 5, 4.9, 10);
        r.setId(1L);

        List<Room> first = cache.getOrLoadSearch("bali:villa:null:null:2", () -> {
            dbCalls.incrementAndGet();
            return List.of(r);
        });
        List<Room> second = cache.getOrLoadSearch("bali:villa:null:null:2", () -> {
            dbCalls.incrementAndGet();
            return List.of(r);
        });

        assertThat(dbCalls.get()).isEqualTo(1);
        assertThat(first).hasSize(1);
        assertThat(second).hasSize(1);
        assertThat(cache.getStats().get("hits")).isEqualTo(1L);
        assertThat(cache.getStats().get("misses")).isEqualTo(1L);

        // Jittered TTL must stay in [60s, 80s]
        for (int i = 0; i < 30; i++) {
            Duration ttl = cache.nextTtl();
            assertThat(ttl.getSeconds()).isBetween(60L, 80L);
        }

        // O(1) namespace eviction forces reload on next query
        cache.evictAll();
        cache.getOrLoadSearch("bali:villa:null:null:2", () -> {
            dbCalls.incrementAndGet();
            return List.of(r);
        });
        assertThat(dbCalls.get()).isEqualTo(2);
        assertThat(cache.getStats().get("namespaceVersion")).isEqualTo(1L);
    }
}
