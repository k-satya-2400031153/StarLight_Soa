package soa.filter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

public class RateLimiterInterceptorTest {

    @Test
    @DisplayName("[Rate Limiter] Allows burst up to capacity and rejects excess requests with HTTP 429 + Retry-After")
    void tokenBucketEnforcesBurstAndReturns429WithRetryAfter() throws Exception {
        RateLimiterInterceptor limiter = new RateLimiterInterceptor((StringRedisTemplate) null, false, true, 3, 0.5);

        for (int i = 0; i < 3; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/rooms");
            req.setRemoteAddr("10.0.0.42");
            MockHttpServletResponse resp = new MockHttpServletResponse();
            assertThat(limiter.preHandle(req, resp, new Object())).isTrue();
            assertThat(resp.getHeader("X-RateLimit-Limit")).isEqualTo("3");
            assertThat(resp.getHeader("X-RateLimit-Remaining")).isEqualTo(String.valueOf(2 - i));
        }

        MockHttpServletRequest blockedReq = new MockHttpServletRequest("GET", "/api/rooms");
        blockedReq.setRemoteAddr("10.0.0.42");
        MockHttpServletResponse blockedResp = new MockHttpServletResponse();

        assertThat(limiter.preHandle(blockedReq, blockedResp, new Object())).isFalse();
        assertThat(blockedResp.getStatus()).isEqualTo(429);
        assertThat(blockedResp.getHeader("Retry-After")).isNotBlank();
        assertThat(Long.parseLong(blockedResp.getHeader("Retry-After"))).isGreaterThanOrEqualTo(1L);
        assertThat(blockedResp.getContentAsString()).contains("Too Many Requests");

        // Independent client IP still has its own full bucket
        MockHttpServletRequest otherClient = new MockHttpServletRequest("GET", "/api/rooms");
        otherClient.setRemoteAddr("10.0.0.99");
        MockHttpServletResponse otherResp = new MockHttpServletResponse();
        assertThat(limiter.preHandle(otherClient, otherResp, new Object())).isTrue();
    }
}
