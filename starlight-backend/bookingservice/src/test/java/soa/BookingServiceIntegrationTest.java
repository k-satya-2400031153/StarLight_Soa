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

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
public class BookingServiceIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("[Integration] Create booking with EARLY30 promo -> Update -> Cancel flow with AssertJ")
    void bookingLifecycleWithPromoCode() throws Exception {
        MvcResult promosRes = mockMvc.perform(get("/api/bookings/promos"))
                .andExpect(status().isOk())
                .andReturn();
        List<?> promos = objectMapper.readValue(promosRes.getResponse().getContentAsString(), List.class);
        assertThat(promos).hasSize(3);

        Map<String, Object> payload = Map.of(
                "roomId", 1,
                "roomName", "Ocean Breeze Deluxe",
                "userId", "satya",
                "checkIn", LocalDate.now().plusDays(5).toString(),
                "checkOut", LocalDate.now().plusDays(7).toString(),
                "guests", 2,
                "totalPrice", 10000,
                "promoCode", "EARLY30"
        );

        MvcResult createRes = mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andReturn();

        Map<?, ?> created = objectMapper.readValue(createRes.getResponse().getContentAsString(), Map.class);
        Long id = Long.valueOf(created.get("id").toString());
        assertThat(created.get("promoCode")).isEqualTo("EARLY30");
        assertThat(created.get("discountAmount")).isEqualTo(3000);
        assertThat(created.get("totalPrice")).isEqualTo(7000);
        assertThat(created.get("status")).isEqualTo("CONFIRMED");

        // Update booking via PUT
        MvcResult putRes = mockMvc.perform(put("/api/bookings/" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("guests", 3))))
                .andExpect(status().isOk())
                .andReturn();
        Map<?, ?> updated = objectMapper.readValue(putRes.getResponse().getContentAsString(), Map.class);
        assertThat(updated.get("guests")).isEqualTo(3);

        // Cancel booking via DELETE
        MvcResult delRes = mockMvc.perform(delete("/api/bookings/" + id))
                .andExpect(status().isOk())
                .andReturn();
        Map<?, ?> cancelled = objectMapper.readValue(delRes.getResponse().getContentAsString(), Map.class);
        assertThat(cancelled.get("status")).isEqualTo("success");
    }

    @Test
    @DisplayName("[Contract] Invalid promo code returns 400 Bad Request JSON error contract")
    void invalidPromoReturns400Contract() throws Exception {
        Map<String, Object> payload = Map.of(
                "roomId", 1,
                "userId", "satya",
                "checkIn", LocalDate.now().plusDays(2).toString(),
                "checkOut", LocalDate.now().plusDays(4).toString(),
                "guests", 1,
                "totalPrice", 10000,
                "promoCode", "FAKECODE99"
        );

        MvcResult errRes = mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest())
                .andReturn();

        Map<?, ?> errMap = objectMapper.readValue(errRes.getResponse().getContentAsString(), Map.class);
        assertThat(errMap.get("status")).isEqualTo(400);
        assertThat(errMap.get("message").toString()).contains("Invalid promo code");
    }
}
