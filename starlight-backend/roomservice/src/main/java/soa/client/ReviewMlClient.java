package soa.client;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import soa.repo.RoomReviewRepository;

import java.util.List;
import java.util.Map;

/**
 * Non-blocking Room -&gt; Python ONNX ML client for aspect-based review enrichment
 * (Cleanliness, Service, Location, Value + Spam Flag). Protected with 500ms timeout and Resilience4j Circuit Breaker.
 */
@Service
public class ReviewMlClient {

    private static final Logger log = LoggerFactory.getLogger(ReviewMlClient.class);

    @Autowired(required = false)
    DiscoveryClient discoveryClient;

    @Autowired(required = false)
    LoadBalancerClient loadBalancerClient;

    @Autowired
    RoomReviewRepository reviewRepository;

    private final boolean enabled;
    private final String fallbackBaseUrl;
    private final RestClient restClient;

    @Autowired
    public ReviewMlClient(
            @Value("${starlight.ml.enabled:true}") boolean enabled,
            @Value("${starlight.ml.url:http://ml-service:8084}") String fallbackBaseUrl,
            @Value("${starlight.ml.timeout-ms:500}") int timeoutMs) {
        this.enabled = enabled;
        this.fallbackBaseUrl = fallbackBaseUrl;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeoutMs);
        factory.setReadTimeout(timeoutMs);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    @Async
    public void enrichReviewAsync(Long reviewId, String title, String comment, String correlationId) {
        if (!enabled || reviewId == null) return;
        if (correlationId != null && !correlationId.isBlank()) {
            MDC.put("correlationId", correlationId);
        }
        try {
            Map<String, Object> analysis = analyzeReview(title, comment);
            if (analysis == null || analysis.isEmpty()) return;
            reviewRepository.findById(reviewId).ifPresent(rev -> {
                rev.setCleanlinessScore(asDouble(analysis.get("cleanliness")));
                rev.setServiceScore(asDouble(analysis.get("service")));
                rev.setLocationScore(asDouble(analysis.get("location")));
                rev.setValueScore(asDouble(analysis.get("value")));
                rev.setSpamFlag(Boolean.TRUE.equals(analysis.get("is_spam")));
                rev.setSpamProbability(asDouble(analysis.get("spam_probability")));
                rev.setMlEnriched(true);
                reviewRepository.save(rev);
            });
        } catch (Exception e) {
            log.warn("Async NLP review enrichment skipped for review {}: {}", reviewId, e.getMessage());
        } finally {
            MDC.remove("correlationId");
        }
    }

    @CircuitBreaker(name = "mlService", fallbackMethod = "analyzeFallback")
    public Map<String, Object> analyzeReview(String title, String comment) {
        String baseUrl = resolveMlServiceUrl();
        if (baseUrl == null) return Map.of();

        var req = restClient.post()
                .uri(baseUrl + "/analyze/review")
                .header("Content-Type", "application/json");
        String cid = MDC.get("correlationId");
        if (cid != null && !cid.isBlank()) {
            req.header("X-Correlation-ID", cid);
        }
        return req.body(Map.of(
                        "title", title == null ? "" : title,
                        "comment", comment == null ? "" : comment))
                .retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() {});
    }

    @SuppressWarnings("unused")
    Map<String, Object> analyzeFallback(String title, String comment, Throwable t) {
        log.warn("ML review analyzer degraded (review remains saved without aspect scores): {}", t.toString());
        return Map.of();
    }

    private String resolveMlServiceUrl() {
        if (loadBalancerClient != null) {
            ServiceInstance chosen = loadBalancerClient.choose("ML-SERVICE");
            if (chosen != null) return chosen.getUri().toString();
        }
        if (discoveryClient != null) {
            List<ServiceInstance> instances = discoveryClient.getInstances("ML-SERVICE");
            if (instances != null && !instances.isEmpty()) {
                return instances.get(0).getUri().toString();
            }
        }
        return (fallbackBaseUrl != null && !fallbackBaseUrl.isBlank()) ? fallbackBaseUrl : null;
    }

    private static Double asDouble(Object o) {
        return o instanceof Number n ? n.doubleValue() : null;
    }
}
