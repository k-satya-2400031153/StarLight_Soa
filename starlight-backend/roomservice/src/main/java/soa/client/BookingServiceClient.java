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
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * Room -&gt; Booking call used to badge a review as a "verified stay".
 * Protected by Resilience4j: if BOOKING-SERVICE is slow/down the review is still accepted
 * (just not badged verified) instead of failing the whole request.
 * <p>
 * The fallback lives on the OUTERMOST aspect (@Retry) so retries really happen before we degrade.
 */
@Service
public class BookingServiceClient {

    private static final Logger log = LoggerFactory.getLogger(BookingServiceClient.class);

    @Autowired(required = false)
    DiscoveryClient discoveryClient;

    @Autowired(required = false)
    LoadBalancerClient loadBalancerClient;

    private final RestClient restClient;

    public BookingServiceClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(500);
        factory.setReadTimeout(1500);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    @Retry(name = "bookingService", fallbackMethod = "hasVerifiedBookingFallback")
    @CircuitBreaker(name = "bookingService")
    public boolean hasVerifiedBooking(String username, Long roomId) {
        String baseUrl = resolveBookingServiceUrl();
        if (baseUrl == null || username == null || username.isBlank()) {
            return false;
        }
        var req = restClient.get().uri(baseUrl + "/api/bookings/user/" + username);
        String cid = MDC.get("correlationId");
        if (cid != null && !cid.isBlank()) {
            req.header("X-Correlation-ID", cid);
        }
        List<?> bookings = req.retrieve().body(List.class);
        if (bookings == null) return false;
        for (Object item : bookings) {
            if (item instanceof Map<?, ?> map) {
                Object rId = map.get("roomId");
                Object status = map.get("status");
                if (rId != null && Long.parseLong(rId.toString()) == roomId
                        && (status == null || !"CANCELLED".equalsIgnoreCase(status.toString()))) {
                    return true;
                }
            }
        }
        return false;
    }

    @SuppressWarnings("unused")
    boolean hasVerifiedBookingFallback(String username, Long roomId, Throwable t) {
        log.warn("BOOKING-SERVICE unavailable ({}), review will not be badged as verified", t.toString());
        return false;
    }

    private String resolveBookingServiceUrl() {
        if (loadBalancerClient != null) {
            ServiceInstance chosen = loadBalancerClient.choose("BOOKING-SERVICE");
            if (chosen != null) return chosen.getUri().toString();
        }
        if (discoveryClient != null) {
            List<ServiceInstance> instances = discoveryClient.getInstances("BOOKING-SERVICE");
            if (instances != null && !instances.isEmpty()) {
                return instances.get(0).getUri().toString();
            }
        }
        return null;
    }
}
