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
import soa.repo.BookingAuditLogRepository;
import soa.repo.BookingRepository;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
public class BookingIdempotencyAndEventsTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private BookingAuditLogRepository auditLogRepository;

    @Test
    @DisplayName("[Idempotency & Async Events] Retried POST with same Idempotency-Key returns same booking without duplicate DB insert and writes async audit event")
    void idempotentBookingAndAsyncAuditLog() throws Exception {
        long countBefore = bookingRepository.count();
        String key = "idem-" + UUID.randomUUID();
        Map<String, Object> payload = Map.of(
                "roomId", 77,
                "roomName", "Idempotency Test Suite",
                "userId", "idem_tester",
                "checkIn", LocalDate.now().plusDays(3).toString(),
                "checkOut", LocalDate.now().plusDays(5).toString(),
                "guests", 2,
                "totalPrice", 20000,
                "promoCode", "VIP10"
        );

        MvcResult first = mockMvc.perform(post("/api/bookings")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Key", key))
                .andReturn();

        MvcResult retry = mockMvc.perform(post("/api/bookings")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andReturn();

        Map<?, ?> firstMap = objectMapper.readValue(first.getResponse().getContentAsString(), Map.class);
        Map<?, ?> retryMap = objectMapper.readValue(retry.getResponse().getContentAsString(), Map.class);

        assertThat(retryMap.get("id")).isEqualTo(firstMap.get("id"));
        assertThat(retryMap.get("bookingId")).isEqualTo(firstMap.get("bookingId"));
        assertThat(bookingRepository.count()).isEqualTo(countBefore + 1);

        // Reusing same Idempotency-Key with a DIFFERENT payload must return 400 Bad Request
        Map<String, Object> differentPayload = Map.of(
                "roomId", 88,
                "userId", "idem_tester",
                "checkIn", LocalDate.now().plusDays(3).toString(),
                "checkOut", LocalDate.now().plusDays(5).toString(),
                "guests", 2,
                "totalPrice", 20000
        );
        mockMvc.perform(post("/api/bookings")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(differentPayload)))
                .andExpect(status().isBadRequest());

        // Async event consumer persists BookingAuditLog off the request thread
        String bookingId = String.valueOf(firstMap.get("bookingId"));
        boolean found = false;
        for (int i = 0; i < 30; i++) {
            if (auditLogRepository.findTop50ByOrderByIdDesc().stream()
                    .anyMatch(a -> bookingId.equals(a.getBookingId()) && "BOOKING_CREATED".equals(a.getEventType()))) {
                found = true;
                break;
            }
            Thread.sleep(100);
        }
        assertThat(found).as("Async BOOKING_CREATED audit event should be persisted").isTrue();

        // Demand analytics endpoint reflects persisted audit trail
        MvcResult demandRes = mockMvc.perform(get("/api/bookings/analytics/demand"))
                .andExpect(status().isOk())
                .andReturn();
        Map<?, ?> demand = objectMapper.readValue(demandRes.getResponse().getContentAsString(), Map.class);
        assertThat(((Number) demand.get("totalBookings")).longValue()).isGreaterThanOrEqualTo(1L);
    }
}
