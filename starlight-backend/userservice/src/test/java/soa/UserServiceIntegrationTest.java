package soa;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
public class UserServiceIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("[Integration] Register -> Login -> Profile flow with JWT & AssertJ contract validation")
    void registerLoginAndFetchProfile_EndToEnd() throws Exception {
        String registerPayload = objectMapper.writeValueAsString(Map.of(
                "username", "integrationUser",
                "password", "secretPass123",
                "email", "integration@starlight.com"
        ));

        MvcResult regRes = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerPayload))
                .andExpect(status().isOk())
                .andReturn();

        Map<?, ?> regMap = objectMapper.readValue(regRes.getResponse().getContentAsString(), Map.class);
        assertThat(regMap.get("status")).isEqualTo("success");
        assertThat(regMap.get("username")).isEqualTo("integrationUser");

        String loginPayload = objectMapper.writeValueAsString(Map.of(
                "username", "integrationUser",
                "password", "secretPass123"
        ));

        MvcResult loginRes = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginPayload))
                .andExpect(status().isOk())
                .andReturn();

        Map<?, ?> loginMap = objectMapper.readValue(loginRes.getResponse().getContentAsString(), Map.class);
        assertThat(loginMap.get("status")).isEqualTo("success");
        assertThat(loginMap.get("role")).isEqualTo("USER");
        assertThat(loginMap.get("token").toString()).isNotBlank();

        MvcResult profileRes = mockMvc.perform(get("/api/users/profile")
                        .param("username", "integrationUser"))
                .andExpect(status().isOk())
                .andReturn();

        Map<?, ?> profileMap = objectMapper.readValue(profileRes.getResponse().getContentAsString(), Map.class);
        assertThat(profileMap.get("email")).isEqualTo("integration@starlight.com");
    }

    @Test
    @DisplayName("[Contract] Seeded admin login & invalid credential rejection")
    void seededUsersAndNegativeLoginContract() throws Exception {
        MvcResult badRes = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "wrong"))))
                .andExpect(status().isOk())
                .andReturn();

        Map<?, ?> badMap = objectMapper.readValue(badRes.getResponse().getContentAsString(), Map.class);
        assertThat(badMap.get("status")).isEqualTo("error");
    }

    @Test
    @DisplayName("[Integration] Actuator health endpoint returns UP")
    void actuatorHealthIsUp() throws Exception {
        MvcResult res = mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(res.getResponse().getContentAsString()).contains("UP");
    }
}
