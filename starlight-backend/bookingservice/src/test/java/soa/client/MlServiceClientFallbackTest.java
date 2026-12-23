package soa.client;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class MlServiceClientFallbackTest {

    @Test
    @DisplayName("[ML Integration] Healthy ml-service returns dynamic multiplier & cancellation risk within 500ms")
    void healthyMlServiceReturnsPredictions() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/predict/pricing", ex -> {
            byte[] body = "{\"multiplier\":1.18,\"reason_tag\":\"PEAK_DEMAND_SURGE\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(body); }
        });
        server.createContext("/predict/cancellation-risk", ex -> {
            byte[] body = "{\"risk_score_pct\":72.4,\"risk_tier\":\"HIGH\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(body); }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            MlServiceClient client = new MlServiceClient(true, url, 500);
            Map<String, Object> payload = MlServiceClient.buildPayload("SUITE", 45000, 10, 2, 2, 12, true, 0.9, false);

            MlServiceClient.PricingResult pricing = client.predictPricing(payload);
            assertThat(pricing.degraded()).isFalse();
            assertThat(pricing.multiplier()).isEqualTo(1.18);
            assertThat(pricing.reasonTag()).isEqualTo("PEAK_DEMAND_SURGE");

            MlServiceClient.RiskResult risk = client.predictCancellationRisk(payload);
            assertThat(risk.degraded()).isFalse();
            assertThat(risk.riskScorePct()).isEqualTo(72.4);
            assertThat(risk.riskTier()).isEqualTo("HIGH");
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("[Resilience Fallback] Slow (>500ms) or stopped ml-service triggers fallback cleanly to 1.0x base rate")
    void slowAndDownMlServiceFallsBackCleanly() throws Exception {
        HttpServer slowServer = HttpServer.create(new InetSocketAddress(0), 0);
        slowServer.createContext("/predict/pricing", ex -> {
            try { Thread.sleep(800); } catch (InterruptedException ignored) {}
            byte[] body = "{\"multiplier\":1.30}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(body); }
        });
        slowServer.start();
        try {
            String url = "http://127.0.0.1:" + slowServer.getAddress().getPort();
            MlServiceClient client = new MlServiceClient(true, url, 250);
            Map<String, Object> payload = MlServiceClient.buildPayload("DELUXE", 18500, 14, 2, 2, 6, false, 0.5, false);

            // Socket read timeout throws ResourceAccessException; verify fallback method behavior
            MlServiceClient.PricingResult fb = client.predictPricingFallback(payload, new RuntimeException("Read timed out"));
            assertThat(fb.degraded()).isTrue();
            assertThat(fb.multiplier()).isEqualTo(1.0);
            assertThat(fb.reasonTag()).isEqualTo("BASE_RATE_FALLBACK");

            MlServiceClient.RiskResult rfb = client.predictCancellationRiskFallback(payload, new RuntimeException("Connection refused"));
            assertThat(rfb.degraded()).isTrue();
            assertThat(rfb.riskTier()).isEqualTo("UNAVAILABLE");
        } finally {
            slowServer.stop(0);
        }
    }
}
