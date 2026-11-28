package soa.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import soa.model.Booking;
import soa.repo.BookingRepository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class BookingService {

    private static final Map<String, Integer> PROMO_DISCOUNTS = Map.of(
            "EARLY30", 30,
            "STARLIGHT15", 15,
            "VIP10", 10
    );

    @Autowired
    BookingRepository BR;

    @Autowired(required = false)
    DiscoveryClient discoveryClient;

    @Autowired(required = false)
    LoadBalancerClient loadBalancerClient;

    public List<Map<String, Object>> getAvailablePromos() {
        return List.of(
                Map.of("code", "EARLY30", "discountPercent", 30, "label", "Early Bird Special — 30% Off"),
                Map.of("code", "STARLIGHT15", "discountPercent", 15, "label", "Starlight Privilege — 15% Off"),
                Map.of("code", "VIP10", "discountPercent", 10, "label", "Member Instant Perk — 10% Off")
        );
    }

    @Transactional
    public Booking createBooking(Booking booking) {
        // Easy-booking defaults: only roomId + username are really required
        if (booking.getCheckIn() == null) {
            booking.setCheckIn(java.time.LocalDate.now().plusDays(1));
        }
        if (booking.getCheckOut() == null) {
            booking.setCheckOut(booking.getCheckIn().plusDays(1));
        }
        if (booking.getGuests() <= 0) {
            booking.setGuests(1);
        }
        if (booking.getCheckOut().isBefore(booking.getCheckIn())) {
            throw new IllegalArgumentException("Check-out date must be after check-in date");
        }
        if (booking.getBookingId() == null || booking.getBookingId().isEmpty()) {
            booking.setBookingId("BK-" + System.currentTimeMillis());
        }
        if (booking.getStatus() == null || booking.getStatus().isEmpty()) {
            booking.setStatus("CONFIRMED");
        }
        if (booking.getCreatedAt() == null) {
            booking.setCreatedAt(java.time.LocalDateTime.now());
        }

        applyPromoDiscount(booking);

        // Inter-service verification & inventory reservation with ROOM-SERVICE via LoadBalancer / Eureka
        String roomBaseUrl = resolveRoomServiceUrl();
        if (roomBaseUrl != null && booking.getRoomId() != null) {
            boolean reservedInventory = false;
            try {
                RestClient client = RestClient.create();
                Map<?, ?> roomData = client.get()
                        .uri(roomBaseUrl + "/api/rooms/" + booking.getRoomId())
                        .retrieve()
                        .body(Map.class);
                if (roomData != null && roomData.get("name") != null) {
                    Object roomsLeftObj = roomData.get("roomsLeft");
                    if (roomsLeftObj instanceof Number n && n.intValue() <= 0) {
                        throw new IllegalArgumentException("Selected room is currently sold out");
                    }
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

                    // Auto-calculate price from room rate x nights when client did not send one
                    if (booking.getTotalPrice() <= 0 && roomData.get("pricePerNight") instanceof Number rate) {
                        long nights = Math.max(1,
                                java.time.temporal.ChronoUnit.DAYS.between(booking.getCheckIn(), booking.getCheckOut()));
                        booking.setTotalPrice((int) (rate.longValue() * nights));
                        applyPromoDiscount(booking);
                    }

                    // Decrement room inventory atomically in ROOM-SERVICE
                    client.put()
                            .uri(roomBaseUrl + "/api/rooms/" + booking.getRoomId() + "/inventory?delta=-1")
                            .retrieve()
                            .toBodilessEntity();
                    reservedInventory = true;
                }
            } catch (IllegalArgumentException | HttpClientErrorException e) {
                throw new IllegalArgumentException(e.getMessage());
            } catch (Exception e) {
                System.out.println("BookingService [Inter-Service Note]: ROOM-SERVICE check note: " + e.getMessage());
            }
            if (reservedInventory) {
                System.out.println("BookingService [Inventory Sync]: Reserved 1 unit for room " + booking.getRoomId());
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
            boolean wasActive = !"CANCELLED".equalsIgnoreCase(b.getStatus());
            b.setStatus("CANCELLED");
            BR.save(b);

            if (wasActive && b.getRoomId() != null) {
                releaseRoomInventory(b.getRoomId());
            }

            response.put("status", "success");
            response.put("message", "Booking cancelled successfully");
            response.put("bookingId", b.getBookingId());
        } else {
            response.put("status", "error");
            response.put("message", "Booking not found");
        }
        return response;
    }

    private void applyPromoDiscount(Booking booking) {
        if (booking.getPromoCode() == null || booking.getPromoCode().isBlank()) {
            if (booking.getDiscountAmount() < 0) {
                booking.setDiscountAmount(0);
            }
            return;
        }
        String code = booking.getPromoCode().trim().toUpperCase();
        Integer discountPct = PROMO_DISCOUNTS.get(code);
        if (discountPct == null) {
            throw new IllegalArgumentException("Invalid promo code: " + booking.getPromoCode());
        }
        booking.setPromoCode(code);
        if (booking.getDiscountAmount() == 0 && booking.getTotalPrice() > 0) {
            int discount = Math.round(booking.getTotalPrice() * (discountPct / 100.0f));
            booking.setDiscountAmount(discount);
            booking.setTotalPrice(Math.max(0, booking.getTotalPrice() - discount));
        }
    }

    private void releaseRoomInventory(Long roomId) {
        String roomBaseUrl = resolveRoomServiceUrl();
        if (roomBaseUrl == null) return;
        try {
            RestClient.create().put()
                    .uri(roomBaseUrl + "/api/rooms/" + roomId + "/inventory?delta=1")
                    .retrieve()
                    .toBodilessEntity();
            System.out.println("BookingService [Inventory Sync]: Released 1 unit for room " + roomId);
        } catch (Exception e) {
            System.out.println("BookingService [Inventory Release Note]: " + e.getMessage());
        }
    }

    private String resolveRoomServiceUrl() {
        if (loadBalancerClient != null) {
            ServiceInstance chosen = loadBalancerClient.choose("ROOM-SERVICE");
            if (chosen != null) return chosen.getUri().toString();
        }
        if (discoveryClient != null) {
            List<ServiceInstance> instances = discoveryClient.getInstances("ROOM-SERVICE");
            if (instances != null && !instances.isEmpty()) {
                return instances.get(0).getUri().toString();
            }
        }
        return null;
    }
}
