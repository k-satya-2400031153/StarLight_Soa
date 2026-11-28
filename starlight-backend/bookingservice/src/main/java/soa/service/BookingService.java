package soa.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import soa.model.Booking;
import soa.repo.BookingRepository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class BookingService {

    @Autowired
    BookingRepository BR;

    @Autowired(required = false)
    DiscoveryClient discoveryClient;

    @Transactional
    public Booking createBooking(Booking booking) {
        if (booking.getBookingId() == null || booking.getBookingId().isEmpty()) {
            booking.setBookingId("BK-" + System.currentTimeMillis());
        }
        if (booking.getStatus() == null || booking.getStatus().isEmpty()) {
            booking.setStatus("CONFIRMED");
        }
        if (booking.getCreatedAt() == null) {
            booking.setCreatedAt(java.time.LocalDateTime.now());
        }

        // Inter-service verification with ROOM-SERVICE via Eureka Discovery
        if (discoveryClient != null && booking.getRoomId() != null) {
            try {
                List<ServiceInstance> instances = discoveryClient.getInstances("ROOM-SERVICE");
                if (instances != null && !instances.isEmpty()) {
                    String roomServiceUrl = instances.get(0).getUri().toString() + "/api/rooms/" + booking.getRoomId();
                    RestClient client = RestClient.create();
                    Map<?, ?> roomData = client.get().uri(roomServiceUrl).retrieve().body(Map.class);
                    if (roomData != null && roomData.get("name") != null) {
                        System.out.println("BookingService [Inter-Service Discovery]: Verified room with ROOM-SERVICE: " + roomData.get("name"));
                        if (booking.getRoomName() == null || booking.getRoomName().isEmpty()) {
                            booking.setRoomName((String) roomData.get("name"));
                        }
                        if ((booking.getRoomType() == null || booking.getRoomType().isEmpty()) && roomData.get("type") != null) {
                            booking.setRoomType((String) roomData.get("type"));
                        }
                        if ((booking.getLocation() == null || booking.getLocation().isEmpty()) && roomData.get("location") != null) {
                            booking.setLocation((String) roomData.get("location"));
                        }
                        if ((booking.getImage() == null || booking.getImage().isEmpty()) && roomData.get("image") != null) {
                            booking.setImage((String) roomData.get("image"));
                        }
                    }
                }
            } catch (Exception e) {
                System.out.println("BookingService [Inter-Service Note]: ROOM-SERVICE check note: " + e.getMessage());
            }
        }

        return BR.save(booking);
    }

    public List<Booking> getAllBookings() {
        return BR.findAll();
    }

    public List<Booking> getBookingsByUser(String userId) {
        return BR.findByUserIdOrderByCreatedAtDesc(userId);
    }

    @Transactional
    public Optional<Booking> updateBooking(Long id, Booking updatedBooking) {
        return BR.findById(id).map(existing -> {
            if (updatedBooking.getCheckIn() != null) existing.setCheckIn(updatedBooking.getCheckIn());
            if (updatedBooking.getCheckOut() != null) existing.setCheckOut(updatedBooking.getCheckOut());
            if (updatedBooking.getGuests() > 0) existing.setGuests(updatedBooking.getGuests());
            if (updatedBooking.getTotalPrice() > 0) existing.setTotalPrice(updatedBooking.getTotalPrice());
            if (updatedBooking.getStatus() != null && !updatedBooking.getStatus().isEmpty()) {
                existing.setStatus(updatedBooking.getStatus());
            }
            return BR.save(existing);
        });
    }

    @Transactional
    public Map<String, Object> cancelBooking(Long id) {
        Map<String, Object> response = new HashMap<>();
        Optional<Booking> booking = BR.findById(id);

        if (booking.isPresent()) {
            Booking b = booking.get();
            b.setStatus("CANCELLED");
            BR.save(b);
            response.put("status", "success");
            response.put("message", "Booking cancelled successfully");
            response.put("bookingId", b.getBookingId());
        } else {
            response.put("status", "error");
            response.put("message", "Booking not found");
        }
        return response;
    }
}

