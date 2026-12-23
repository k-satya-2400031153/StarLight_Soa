package soa;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import soa.filter.JwtUtil;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability
public class GatewayIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtUtil jwtUtil;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("[Contract] Missing JWT on protected route returns 401 JSON contract")
    void missingJwtReturns401Contract() throws Exception {
        MvcResult res = mockMvc.perform(get("/api/users/profile"))
                .andExpect(status().isUnauthorized())
                .andReturn();

        Map<?, ?> body = objectMapper.readValue(res.getResponse().getContentAsString(), Map.class);
        assertThat(body.get("status")).isEqualTo(401);
        assertThat(body.get("error")).isEqualTo("Unauthorized");
        assertThat(body.get("message").toString()).contains("Missing Token");
    }

    @Test
    @DisplayName("[Contract] Expired JWT returns 401 Token Expired contract")
    void expiredJwtReturns401Contract() throws Exception {
        String expired = jwtUtil.generateToken("satya", "USER", -5000L);
        MvcResult res = mockMvc.perform(get("/api/users/profile")
                        .header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized())
                .andReturn();

        Map<?, ?> body = objectMapper.readValue(res.getResponse().getContentAsString(), Map.class);
        assertThat(body.get("status")).isEqualTo(401);
        assertThat(body.get("message").toString()).contains("Token Expired");
    }

    @Test
    @DisplayName("[Integration] RBAC blocks USER with 403 and allows ADMIN with 200 on system-status")
    void rbacSystemStatusFlow() throws Exception {
        String userToken = jwtUtil.generateToken("satya", "USER");
        String adminToken = jwtUtil.generateToken("admin", "ADMIN");

        mockMvc.perform(get("/api/admin/system-status")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());

        MvcResult adminRes = mockMvc.perform(get("/api/admin/system-status")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();

        Map<String, Object> statusMap = objectMapper.readValue(
                adminRes.getResponse().getContentAsString(),
                new TypeReference<Map<String, Object>>() {}
        );
        assertThat(statusMap.get("eurekaStatus")).isEqualTo("CONNECTED");
        assertThat(statusMap).containsKey("loadBalancerEnabled");
    }

    @Test
    @DisplayName("[Observability] X-Correlation-ID echoes end-to-end and Actuator Prometheus endpoint is exposed")
    void correlationIdAndPrometheusEndpoint() throws Exception {
        MvcResult res = mockMvc.perform(get("/actuator/health")
                        .header("X-Correlation-ID", "trace-gw-999"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(res.getResponse().getHeader("X-Correlation-ID")).isEqualTo("trace-gw-999");

        MvcResult prom = mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(prom.getResponse().getContentAsString()).contains("jvm_memory_used_bytes");
    }
}
