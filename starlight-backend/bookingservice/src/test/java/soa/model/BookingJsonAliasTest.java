package soa.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class BookingJsonAliasTest {

    @Test
    @DisplayName("[Easy Booking] Swagger-style payload (username/checkInDate/checkOutDate) maps to Booking fields")
    void friendlyPayloadMapsToBooking() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        String json = "{\"username\":\"maya_starlight\",\"roomId\":9,\"checkInDate\":\"2026-12-10\","
                + "\"checkOutDate\":\"2026-12-13\",\"guests\":2,\"promoCode\":\"STARLIGHT15\"}";

        Booking booking = mapper.readValue(json, Booking.class);

        assertThat(booking.getUserId()).isEqualTo("maya_starlight");
        assertThat(booking.getRoomId()).isEqualTo(9L);
        assertThat(booking.getCheckIn()).isEqualTo(LocalDate.of(2026, 12, 10));
        assertThat(booking.getCheckOut()).isEqualTo(LocalDate.of(2026, 12, 13));
        assertThat(booking.getGuests()).isEqualTo(2);
        assertThat(booking.getPromoCode()).isEqualTo("STARLIGHT15");
    }
}
