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
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Java -&gt; Python FastAPI ML client with strict 500ms connect/read timeout and Resilience4j Circuit Breaker.
 * If {@code ml-service} is stopped or exceeds 500ms, checkout degrades smoothly to base DB pricing (multiplier=1.0).
 */
@Service
public class MlServiceClient {

    public record PricingResult(double multiplier, String reasonTag, boolean degraded) {
        public static PricingResult fallback() {
            return new PricingResult(1.0, "BASE_RATE_FALLBACK", true);
        }
    }

    public record RiskResult(Double riskScorePct, String riskTier, boolean degraded) {
        public static RiskResult fallback() {
            return new RiskResult(null, "UNAVAILABLE", true);
        }
    }

    private static final Logger log = LoggerFactory.getLogger(MlServiceClient.class);

    @Autowired(required = false)
    DiscoveryClient discoveryClient;

    @Autowired(required = false)
    LoadBalancerClient loadBalancerClient;

    private final boolean enabled;
    private final String fallbackBaseUrl;
    private final RestClient restClient;

    @Autowired
    public MlServiceClient(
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

    public boolean isEnabled() {
        return enabled;
    }

    @CircuitBreaker(name = "mlService", fallbackMethod = "predictPricingFallback")
    public PricingResult predictPricing(Map<String, Object> payload) {
        if (!enabled) return PricingResult.fallback();
        String baseUrl = resolveMlServiceUrl();
        if (baseUrl == null) return PricingResult.fallback();

        var req = restClient.post()
                .uri(baseUrl + "/predict/pricing")
                .header("Content-Type", "application/json");
        addCorrelationId(req);

        Map<String, Object> res = req.body(payload)
                .retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() {});
        if (res == null || !(res.get("multiplier") instanceof Number mult)) {
            return PricingResult.fallback();
        }
        String tag = res.get("reason_tag") != null ? res.get("reason_tag").toString() : "STANDARD_DYNAMIC_RATE";
        return new PricingResult(mult.doubleValue(), tag, false);
    }

    @CircuitBreaker(name = "mlService", fallbackMethod = "predictCancellationRiskFallback")
    public RiskResult predictCancellationRisk(Map<String, Object> payload) {
        if (!enabled) return RiskResult.fallback();
        String baseUrl = resolveMlServiceUrl();
        if (baseUrl == null) return RiskResult.fallback();

        var req = restClient.post()
                .uri(baseUrl + "/predict/cancellation-risk")
                .header("Content-Type", "application/json");
        addCorrelationId(req);

        Map<String, Object> res = req.body(payload)
                .retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() {});
        if (res == null || !(res.get("risk_score_pct") instanceof Number pct)) {
            return RiskResult.fallback();
        }
        String tier = res.get("risk_tier") != null ? res.get("risk_tier").toString() : "LOW";
        return new RiskResult(pct.doubleValue(), tier, false);
    }

    @SuppressWarnings("unused")
    PricingResult predictPricingFallback(Map<String, Object> payload, Throwable t) {
        log.warn("ML pricing degraded (falling back to 1.0x base DB price): {}", t.toString());
        return PricingResult.fallback();
    }

    @SuppressWarnings("unused")
    RiskResult predictCancellationRiskFallback(Map<String, Object> payload, Throwable t) {
        log.warn("ML cancellation risk degraded (checkout unaffected): {}", t.toString());
        return RiskResult.fallback();
    }

    public static Map<String, Object> buildPayload(String roomType, double basePrice, long leadTimeDays,
                                                   long stayNights, int guests, int arrivalMonth,
                                                   boolean isWeekend, double occupancyRatio, boolean hasPromo) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("room_type", roomType != null && !roomType.isBlank() ? roomType : "DELUXE");
        map.put("base_price", Math.max(basePrice, 1000.0));
        map.put("lead_time_days", Math.max(0L, Math.min(730L, leadTimeDays)));
        map.put("stay_nights", Math.max(1L, Math.min(90L, stayNights)));
        map.put("guests", Math.max(1, Math.min(20, guests)));
        map.put("arrival_month", Math.max(1, Math.min(12, arrivalMonth)));
        map.put("is_weekend", isWeekend);
        map.put("occupancy_ratio", Math.max(0.0, Math.min(1.0, occupancyRatio)));
        map.put("has_promo", hasPromo);
        map.put("previous_cancellations", 0);
        return map;
    }

    private void addCorrelationId(RestClient.RequestHeadersSpec<?> req) {
        String cid = MDC.get("correlationId");
        if (cid != null && !cid.isBlank()) {
            req.header("X-Correlation-ID", cid);
        }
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
}
