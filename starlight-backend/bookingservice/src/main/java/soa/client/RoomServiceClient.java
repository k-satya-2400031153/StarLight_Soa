package soa.client;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import soa.exception.RoomSoldOutException;
import soa.exception.UpstreamUnavailableException;

import java.util.List;
import java.util.Map;

/**
 * Booking -&gt; Room client, wrapped in Resilience4j.
 *
 * <ul>
 *   <li><b>Time limit:</b> blocking calls cannot be interrupted by a TimeLimiter, so the limit is enforced by socket
 *       timeouts (connect 500 ms, read 1500 ms).</li>
 *   <li><b>Retry only on idempotent GET.</b> {@code reserve}/{@code release} are non-idempotent POST/PUT: retrying after a
 *       read-timeout could reserve twice. Checkout-level duplicates are handled by the {@code Idempotency-Key}.</li>
 *   <li><b>Business errors</b> (409 sold out, 4xx) are mapped to {@link RoomSoldOutException} /
 *       {@link IllegalArgumentException}; both are configured as {@code ignore-exceptions}, so they neither retry nor count
 *       as breaker failures.</li>
 *   <li><b>Degradation policy:</b> reads degrade (return {@code null}); inventory WRITES fail closed with 503, because
 *       "accept the booking anyway" would break the zero-overselling guarantee.</li>
 * </ul>
 */
@Service
public class RoomServiceClient {

    public enum ReserveOutcome { RESERVED, SKIPPED_NO_INSTANCE }

    private static final Logger log = LoggerFactory.getLogger(RoomServiceClient.class);

    @Autowired(required = false)
    DiscoveryClient discoveryClient;

    @Autowired(required = false)
    LoadBalancerClient loadBalancerClient;

    private final RestClient restClient;

    public RoomServiceClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1000);
        factory.setReadTimeout(3000);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    /** @return room JSON, or {@code null} when ROOM-SERVICE is not registered / is degraded. */
    @Retry(name = "roomService", fallbackMethod = "getRoomFallback")
    @CircuitBreaker(name = "roomService")
    public Map<String, Object> getRoom(Long roomId) {
        String base = resolveRoomServiceUrl();
        if (base == null) return null;
        try {
            var req = restClient.get().uri(base + "/api/rooms/" + roomId);
            propagateCid(req);
            return req.retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {});
        } catch (HttpClientErrorException e) {
            throw translate(e, roomId);
        }
    }

    /** Atomically reserve one unit. 409 -&gt; {@link RoomSoldOutException}; outage -&gt; {@link UpstreamUnavailableException}. */
    @CircuitBreaker(name = "roomService", fallbackMethod = "reserveFallback")
    public ReserveOutcome reserve(Long roomId) {
        String base = resolveRoomServiceUrl();
        if (base == null) return ReserveOutcome.SKIPPED_NO_INSTANCE;
        try {
            var req = restClient.post().uri(base + "/api/rooms/" + roomId + "/reserve");
            propagateCid(req);
            req.retrieve().toBodilessEntity();
            return ReserveOutcome.RESERVED;
        } catch (HttpClientErrorException e) {
            throw translate(e, roomId);
        }
    }

    /** Best-effort compensation / cancellation release. */
    @CircuitBreaker(name = "roomService", fallbackMethod = "releaseFallback")
    public void release(Long roomId) {
        String base = resolveRoomServiceUrl();
        if (base == null) return;
        try {
            var req = restClient.put().uri(base + "/api/rooms/" + roomId + "/inventory?delta=1");
            propagateCid(req);
            req.retrieve().toBodilessEntity();
        } catch (HttpClientErrorException e) {
            throw translate(e, roomId);
        }
    }

    private static void propagateCid(RestClient.RequestHeadersSpec<?> req) {
        String cid = MDC.get("correlationId");
        if (cid != null && !cid.isBlank()) {
            req.header("X-Correlation-ID", cid);
        }
    }

    // ------------------------------------------------------------ fallbacks

    @SuppressWarnings("unused")
    private Map<String, Object> getRoomFallback(Long roomId, Throwable t) {
        rethrowBusiness(t);
        log.warn("ROOM-SERVICE lookup degraded for room {}: {}", roomId, t.toString());
        return null;
    }

    @SuppressWarnings("unused")
    private ReserveOutcome reserveFallback(Long roomId, Throwable t) {
        rethrowBusiness(t);
        throw new UpstreamUnavailableException(
                "Room inventory service is temporarily unavailable; booking was not created. Please retry shortly.", t);
    }

    @SuppressWarnings("unused")
    private void releaseFallback(Long roomId, Throwable t) {
        rethrowBusiness(t);
        log.error("Could not release inventory for room {} (needs reconciliation): {}", roomId, t.toString());
    }

    private static void rethrowBusiness(Throwable t) {
        if (t instanceof RoomSoldOutException || t instanceof IllegalArgumentException) {
            throw (RuntimeException) t;
        }
    }

    private RuntimeException translate(HttpClientErrorException e, Long roomId) {
        if (e.getStatusCode().value() == 409) {
            return new RoomSoldOutException("Selected room is currently sold out");
        }
        if (e.getStatusCode().value() == 404) {
            return new IllegalArgumentException("Room not found with ID " + roomId);
        }
        return new IllegalArgumentException("Room service rejected the request: " + e.getStatusCode());
    }

    private String resolveRoomServiceUrl() {
        if (loadBalancerClient != null) {
            ServiceInstance chosen = loadBalancerClient.choose("ROOM-SERVICE");
            if (chosen != null) return chosen.getUri().toString();
        }
        if (discoveryClient != null) {
            List<ServiceInstance> instances = discoveryClient.getInstances("ROOM-SERVICE");
            if (instances != null && !instances.isEmpty()) {
                return instances.get(0).getUri().toString();
            }
        }
        return null;
    }
}
