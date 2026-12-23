package soa.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import soa.event.BookingEventConsumer;
import soa.model.Booking;
import soa.model.BookingAuditLog;
import soa.service.BookingService;
import soa.service.IdempotencyService;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/bookings")
public class BookingController {

    public static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    @Autowired
    BookingService BS;

    @Autowired(required = false)
    IdempotencyService idempotencyService;

    @Autowired(required = false)
    BookingEventConsumer eventConsumer;

    // GET /api/bookings/promos — list active promo codes
    @GetMapping("/promos")
    public List<Map<String, Object>> getPromos() {
        return BS.getAvailablePromos();
    }

    // POST /api/bookings — create a new booking (safe to retry with the same Idempotency-Key header)
    @PostMapping
    public Booking createBooking(@RequestBody Booking booking) {
        booking.setId(null); // Force JPA to insert a new row even if Swagger sends id:0
        String key = currentIdempotencyKey();
        if (idempotencyService == null || key == null || key.isBlank()) {
            return BS.createBooking(booking);
        }
        return idempotencyService.executeIdempotent(key, fingerprint(booking), () -> BS.createBooking(booking));
    }

    // GET /api/bookings/user/{userId} — get all bookings for a user
    @GetMapping("/user/{userId}")
    public List<Booking> getUserBookings(@PathVariable String userId) {
        return BS.getBookingsByUser(userId);
    }

    // GET /api/bookings/admin/all — get all bookings across all users (admin)
    @GetMapping("/admin/all")
    public List<Booking> getAllBookings() {
        return BS.getAllBookings();
    }

    // GET /api/bookings/analytics/demand — demand analytics derived from the async event audit trail
    @GetMapping("/analytics/demand")
    public Map<String, Object> demandAnalytics() {
        return eventConsumer == null ? Map.of("totalBookings", 0, "rooms", List.of()) : eventConsumer.demandSnapshot();
    }

    // GET /api/bookings/audit — last 50 audit events written asynchronously off the checkout path
    @GetMapping("/audit")
    public List<BookingAuditLog> audit() {
        return eventConsumer == null ? List.of() : eventConsumer.recentAudit();
    }

    // PUT /api/bookings/{id} — update an existing booking
    @PutMapping("/{id}")
    public ResponseEntity<Booking> updateBooking(@PathVariable Long id, @RequestBody Booking booking) {
        return BS.updateBooking(id, booking)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    // DELETE /api/bookings/{id} — cancel a booking
    @DeleteMapping("/{id}")
    public Map<String, Object> cancelBooking(@PathVariable Long id) {
        return BS.cancelBooking(id);
    }

    private static String currentIdempotencyKey() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest req = attrs.getRequest();
            String key = req.getHeader(IDEMPOTENCY_HEADER);
            HttpServletResponse resp = attrs.getResponse();
            if (key != null && resp != null) {
                resp.setHeader(IDEMPOTENCY_HEADER, key);
            }
            return key;
        }
        return null;
    }

    /** Same key + different business payload must be rejected rather than silently replayed. */
    private static String fingerprint(Booking b) {
        return String.join("|",
                String.valueOf(b.getUserId()), String.valueOf(b.getRoomId()),
                String.valueOf(b.getCheckIn()), String.valueOf(b.getCheckOut()),
                String.valueOf(b.getGuests()), String.valueOf(b.getPromoCode()));
    }
}
