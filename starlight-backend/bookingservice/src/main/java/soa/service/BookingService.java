package soa.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import soa.client.MlServiceClient;
import soa.client.RoomServiceClient;
import soa.event.BookingEventPublisher;
import soa.model.Booking;
import soa.repo.BookingRepository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class BookingService {

    private static final Logger log = LoggerFactory.getLogger(BookingService.class);

    private static final Map<String, Integer> PROMO_DISCOUNTS = Map.of(
            "EARLY30", 30,
            "STARLIGHT15", 15,
            "VIP10", 10
    );

    @Autowired
    BookingRepository BR;

    /** Resilience4j-protected Booking -> Room client (null in plain Mockito unit tests). */
    @Autowired(required = false)
    RoomServiceClient roomServiceClient;

    /** Resilience4j-protected Booking -> Python ONNX ML client (500ms timeout + graceful fallback). */
    @Autowired(required = false)
    MlServiceClient mlServiceClient;

    /** Async domain-event publisher (null in plain Mockito unit tests). */
    @Autowired(required = false)
    BookingEventPublisher eventPublisher;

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

        boolean reserved = false;
        boolean priceAutoCalculated = false;
        double occupancyRatio = 0.65;
        double baseNightlyRate = 18500.0;
        if (roomServiceClient != null && booking.getRoomId() != null) {
            // 1) READ (degrades gracefully): enrich + price from ROOM-SERVICE
            Map<String, Object> roomData = roomServiceClient.getRoom(booking.getRoomId());
            if (roomData != null && roomData.get("name") != null) {
                Object roomsLeftObj = roomData.get("roomsLeft");
                Object totalRoomsObj = roomData.get("totalRooms");
                if (roomsLeftObj instanceof Number n && n.intValue() <= 0) {
                    throw new soa.exception.RoomSoldOutException("Selected room is currently sold out");
                }
                if (roomsLeftObj instanceof Number left && totalRoomsObj instanceof Number tot
                        && tot.intValue() > 0 && tot.intValue() < 100000) {
                    occupancyRatio = Math.max(0.0, Math.min(1.0, 1.0 - (left.doubleValue() / tot.doubleValue())));
                }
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
                if (roomData.get("pricePerNight") instanceof Number rate) {
                    baseNightlyRate = rate.doubleValue();
                    if (booking.getTotalPrice() <= 0) {
                        long nights = Math.max(1,
                                java.time.temporal.ChronoUnit.DAYS.between(booking.getCheckIn(), booking.getCheckOut()));
                        booking.setTotalPrice((int) (rate.longValue() * nights));
                        priceAutoCalculated = true;
                        applyPromoDiscount(booking);
                    }
                }
            }

            // 2) WRITE (fails closed): atomic reservation guarded by optimistic locking in ROOM-SERVICE.
            //    409 -> RoomSoldOutException, outage -> UpstreamUnavailableException (503).
            reserved = roomServiceClient.reserve(booking.getRoomId()) == RoomServiceClient.ReserveOutcome.RESERVED;
        }

        // 3) ML Enrichment (500ms timeout + Resilience4j Circuit Breaker -> smooth fallback to base DB pricing)
        if (mlServiceClient != null && mlServiceClient.isEnabled()) {
            long leadTime = Math.max(0, java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.now(), booking.getCheckIn()));
            long nights = Math.max(1, java.time.temporal.ChronoUnit.DAYS.between(booking.getCheckIn(), booking.getCheckOut()));
            java.time.DayOfWeek dow = booking.getCheckIn().getDayOfWeek();
            boolean isWeekend = dow == java.time.DayOfWeek.FRIDAY || dow == java.time.DayOfWeek.SATURDAY;
            boolean hasPromo = booking.getPromoCode() != null && !booking.getPromoCode().isBlank();
            Map<String, Object> mlPayload = MlServiceClient.buildPayload(
                    booking.getRoomType(),
                    baseNightlyRate > 0 ? baseNightlyRate : Math.max(1000.0, booking.getTotalPrice() / (double) nights),
                    leadTime, nights, booking.getGuests(),
                    booking.getCheckIn().getMonthValue(), isWeekend, occupancyRatio, hasPromo
            );
            MlServiceClient.PricingResult pricing = mlServiceClient.predictPricing(mlPayload);
            booking.setDynamicPriceMultiplier(pricing.multiplier());
            booking.setPricingReasonTag(pricing.reasonTag());
            if (priceAutoCalculated && !pricing.degraded() && pricing.multiplier() != 1.0) {
                booking.setTotalPrice((int) Math.round(booking.getTotalPrice() * pricing.multiplier()));
            }
            MlServiceClient.RiskResult risk = mlServiceClient.predictCancellationRisk(mlPayload);
            booking.setCancellationRiskScore(risk.riskScorePct());
            booking.setCancellationRiskTier(risk.riskTier());
        }

        Booking saved;
        try {
            saved = BR.save(booking);
        } catch (RuntimeException persistenceFailure) {
            // Compensating action: never leak a reserved unit if the booking row could not be stored.
            if (reserved) {
                roomServiceClient.release(booking.getRoomId());
            }
            throw persistenceFailure;
        }

        if (eventPublisher != null) {
            eventPublisher.publishAfterCommit("BOOKING_CREATED", saved);
        }
        return saved;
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

            if (wasActive && b.getRoomId() != null && roomServiceClient != null) {
                roomServiceClient.release(b.getRoomId());
            }
            if (wasActive && eventPublisher != null) {
                eventPublisher.publishAfterCommit("BOOKING_CANCELLED", b);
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
}
