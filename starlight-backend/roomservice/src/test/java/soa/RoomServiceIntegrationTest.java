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

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
public class RoomServiceIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("[Integration] Room CRUD, inventory adjustment, and guest review rating sync")
    void roomCrudReviewAndInventoryContract() throws Exception {
        Map<String, Object> roomPayload = Map.ofEntries(
                Map.entry("name", "Integration Cliff Villa"),
                Map.entry("type", "VILLA"),
                Map.entry("location", "Santorini"),
                Map.entry("description", "Caldera view villa"),
                Map.entry("pricePerNight", 42000),
                Map.entry("maxGuests", 4),
                Map.entry("amenities", "Pool,WiFi"),
                Map.entry("image", "/images/room-villa.jpg"),
                Map.entry("available", true),
                Map.entry("totalRooms", 3),
                Map.entry("roomsLeft", 2),
                Map.entry("rating", 4.0),
                Map.entry("reviewCount", 1)
        );

        MvcResult createRes = mockMvc.perform(post("/api/rooms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(roomPayload)))
                .andExpect(status().isCreated())
                .andReturn();

        Map<?, ?> createdRoom = objectMapper.readValue(createRes.getResponse().getContentAsString(), Map.class);
        Long roomId = Long.valueOf(createdRoom.get("id").toString());
        assertThat(createdRoom.get("name")).isEqualTo("Integration Cliff Villa");

        // Adjust inventory (-1)
        MvcResult invRes = mockMvc.perform(put("/api/rooms/" + roomId + "/inventory").param("delta", "-1"))
                .andExpect(status().isOk())
                .andReturn();
        Map<?, ?> afterReserve = objectMapper.readValue(invRes.getResponse().getContentAsString(), Map.class);
        assertThat(afterReserve.get("roomsLeft")).isEqualTo(1);

        // Add review and verify Room rating & reviewCount update
        Map<String, Object> reviewPayload = Map.of(
                "roomId", roomId,
                "username", "satya",
                "rating", 5,
                "title", "Unforgettable sunset",
                "comment", "Everything exceeded expectations."
        );
        mockMvc.perform(post("/api/reviews")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reviewPayload)))
                .andExpect(status().isCreated());

        MvcResult getRoomRes = mockMvc.perform(get("/api/rooms/" + roomId))
                .andExpect(status().isOk())
                .andReturn();
        Map<?, ?> updatedRoom = objectMapper.readValue(getRoomRes.getResponse().getContentAsString(), Map.class);
        assertThat(((Number) updatedRoom.get("reviewCount")).intValue()).isEqualTo(2);
        assertThat(((Number) updatedRoom.get("rating")).doubleValue()).isEqualTo(4.5);

        MvcResult reviewsListRes = mockMvc.perform(get("/api/reviews/room/" + roomId))
                .andExpect(status().isOk())
                .andReturn();
        List<?> reviews = objectMapper.readValue(reviewsListRes.getResponse().getContentAsString(), List.class);
        assertThat(reviews).hasSize(1);
    }

    @Test
    @DisplayName("[Contract] Validation error returns 400 Bad Request with standardized JSON contract")
    void invalidReviewReturns400Contract() throws Exception {
        Map<String, Object> invalidReview = Map.of(
                "roomId", 1,
                "rating", 9,
                "title", "",
                "comment", ""
        );
        MvcResult errRes = mockMvc.perform(post("/api/reviews")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidReview)))
                .andExpect(status().isBadRequest())
                .andReturn();

        Map<?, ?> errMap = objectMapper.readValue(errRes.getResponse().getContentAsString(), Map.class);
        assertThat(errMap.get("status")).isEqualTo(400);
        assertThat(errMap.get("error")).isEqualTo("Validation Failed");
        assertThat(errMap.get("path")).isEqualTo("/api/reviews");
    }
}
