package soa.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import soa.service.GatewayService;
import org.springframework.web.servlet.view.RedirectView;

import java.util.Map;

@RestController
public class GatewayController {

    @Autowired
    GatewayService GS;

    // Redirect root to Swagger UI
    @GetMapping("/")
    public RedirectView redirectToSwagger() {
        return new RedirectView("/swagger-ui/index.html");
    }

    // Proxy downstream OpenAPI specs so centralized Swagger works inside Docker/Cloud
    @GetMapping(value = "/api-docs/users", produces = "application/json")
    public ResponseEntity<String> userApiDocs() {
        return GS.invokeGet("USER-SERVICE", "v3/api-docs");
    }

    @GetMapping(value = "/api-docs/rooms", produces = "application/json")
    public ResponseEntity<String> roomApiDocs() {
        return GS.invokeGet("ROOM-SERVICE", "v3/api-docs");
    }

    @GetMapping(value = "/api-docs/bookings", produces = "application/json")
    public ResponseEntity<String> bookingApiDocs() {
        return GS.invokeGet("BOOKING-SERVICE", "v3/api-docs");
    }

    // ==================== AUTH ROUTES (PUBLIC — no JWT required) ====================

    // POST /api/auth/register → USER-SERVICE /api/auth/register
    @PostMapping("/api/auth/register")
    public ResponseEntity<String> register(@RequestBody Map<String, Object> data) {
        return GS.invokePost("USER-SERVICE", "api/auth/register", data);
    }

    // POST /api/auth/login → USER-SERVICE /api/auth/login
    @PostMapping("/api/auth/login")
    public ResponseEntity<String> login(@RequestBody Map<String, Object> data) {
        return GS.invokePost("USER-SERVICE", "api/auth/login", data);
    }

    // ==================== USER ROUTES (PROTECTED — JWT required) ====================

    // GET /api/users/profile → USER-SERVICE /api/users/profile
    @GetMapping("/api/users/profile")
    public ResponseEntity<String> getUserProfile(jakarta.servlet.http.HttpServletRequest request) {
        String username = (String) request.getAttribute("username");
        return GS.invokeGet("USER-SERVICE", "api/users/profile?username=" + username);
    }

    // ==================== ROOM ROUTES (PROTECTED) ====================

    // GET /api/rooms → ROOM-SERVICE /api/rooms
    @GetMapping("/api/rooms")
    public ResponseEntity<String> getAllRooms() {
        return GS.invokeGet("ROOM-SERVICE", "api/rooms");
    }

    // GET /api/rooms/search → ROOM-SERVICE /api/rooms/search
    @GetMapping("/api/rooms/search")
    public ResponseEntity<String> searchRooms(
            @RequestParam(required = false) String location,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) Integer minPrice,
            @RequestParam(required = false) Integer maxPrice,
            @RequestParam(required = false) Integer guests) {
        StringBuilder params = new StringBuilder("api/rooms/search?");
        if (location != null) params.append("location=").append(location).append("&");
        if (type != null) params.append("type=").append(type).append("&");
        if (minPrice != null) params.append("minPrice=").append(minPrice).append("&");
        if (maxPrice != null) params.append("maxPrice=").append(maxPrice).append("&");
        if (guests != null) params.append("guests=").append(guests).append("&");
        return GS.invokeGet("ROOM-SERVICE", params.toString());
    }

    // GET /api/rooms/{id} → ROOM-SERVICE /api/rooms/{id}
    @GetMapping("/api/rooms/{id}")
    public ResponseEntity<String> getRoomById(@PathVariable Long id) {
        return GS.invokeGet("ROOM-SERVICE", "api/rooms/" + id);
    }

    // ==================== BOOKING ROUTES (PROTECTED) ====================

    // GET /api/bookings/promos → BOOKING-SERVICE /api/bookings/promos (PUBLIC)
    @GetMapping("/api/bookings/promos")
    public ResponseEntity<String> getBookingPromos() {
        return GS.invokeGet("BOOKING-SERVICE", "api/bookings/promos");
    }

    // POST /api/bookings → BOOKING-SERVICE /api/bookings
    @PostMapping("/api/bookings")
    public ResponseEntity<String> createBooking(@RequestBody Map<String, Object> data,
                                                jakarta.servlet.http.HttpServletRequest request) {
        if (data.get("userId") == null || data.get("userId").toString().isBlank()) {
            Object username = request.getAttribute("username");
            if (username != null) {
                data.put("userId", username.toString());
            }
        }
        return GS.invokePost("BOOKING-SERVICE", "api/bookings", data);
    }

    // GET /api/bookings/user/{userId} → BOOKING-SERVICE /api/bookings/user/{userId}
    @GetMapping("/api/bookings/user/{userId}")
    public ResponseEntity<String> getUserBookings(@PathVariable String userId) {
        return GS.invokeGet("BOOKING-SERVICE", "api/bookings/user/" + userId);
    }

    // PUT /api/bookings/{id} → BOOKING-SERVICE /api/bookings/{id}
    @PutMapping("/api/bookings/{id}")
    public ResponseEntity<String> updateBooking(@PathVariable Long id, @RequestBody Map<String, Object> data) {
        return GS.invokePut("BOOKING-SERVICE", "api/bookings/" + id, data);
    }

    // DELETE /api/bookings/{id} → BOOKING-SERVICE /api/bookings/{id}
    @DeleteMapping("/api/bookings/{id}")
    public ResponseEntity<String> cancelBooking(@PathVariable Long id) {
        return GS.invokeDelete("BOOKING-SERVICE", "api/bookings/" + id);
    }

    // ==================== REVIEW ROUTES ====================

    // GET /api/reviews/room/{roomId} → ROOM-SERVICE /api/reviews/room/{roomId} (PUBLIC)
    @GetMapping("/api/reviews/room/{roomId}")
    public ResponseEntity<String> getReviewsByRoom(@PathVariable Long roomId) {
        return GS.invokeGet("ROOM-SERVICE", "api/reviews/room/" + roomId);
    }

    // POST /api/reviews → ROOM-SERVICE /api/reviews (PROTECTED — JWT required)
    @PostMapping("/api/reviews")
    public ResponseEntity<String> addReview(@RequestBody Map<String, Object> data,
                                            jakarta.servlet.http.HttpServletRequest request) {
        Object username = request.getAttribute("username");
        if (username != null) {
            data.put("username", username.toString());
        }
        return GS.invokePost("ROOM-SERVICE", "api/reviews", data);
    }

    // DELETE /api/reviews/{id} → ROOM-SERVICE /api/reviews/{id} (PROTECTED — JWT required)
    @DeleteMapping("/api/reviews/{id}")
    public ResponseEntity<String> deleteReview(@PathVariable Long id,
                                               jakarta.servlet.http.HttpServletRequest request) {
        Object username = request.getAttribute("username");
        Object role = request.getAttribute("role");
        String query = "api/reviews/" + id + "?username=" + (username != null ? username : "")
                + "&role=" + (role != null ? role : "");
        return GS.invokeDelete("ROOM-SERVICE", query);
    }

    // ==================== ADMIN ROUTES (PROTECTED — JWT + ADMIN ROLE REQUIRED) ====================

    // GET /api/admin/users → USER-SERVICE /api/users (Admin only)
    @GetMapping("/api/admin/users")
    public ResponseEntity<String> getAllUsers() {
        return GS.invokeGet("USER-SERVICE", "api/users");
    }

    // GET /api/admin/bookings → BOOKING-SERVICE /api/bookings/admin/all (Admin only)
    @GetMapping("/api/admin/bookings")
    public ResponseEntity<String> getAllBookings() {
        return GS.invokeGet("BOOKING-SERVICE", "api/bookings/admin/all");
    }

    // POST /api/admin/rooms → ROOM-SERVICE /api/rooms (Admin only)
    @PostMapping("/api/admin/rooms")
    public ResponseEntity<String> createRoom(@RequestBody Map<String, Object> data) {
        return GS.invokePost("ROOM-SERVICE", "api/rooms", data);
    }

    // PUT /api/admin/rooms/{id} → ROOM-SERVICE /api/rooms/{id} (Admin only)
    @PutMapping("/api/admin/rooms/{id}")
    public ResponseEntity<String> updateRoom(@PathVariable Long id, @RequestBody Map<String, Object> data) {
        return GS.invokePut("ROOM-SERVICE", "api/rooms/" + id, data);
    }

    // DELETE /api/admin/rooms/{id} → ROOM-SERVICE /api/rooms/{id} (Admin only)
    @DeleteMapping("/api/admin/rooms/{id}")
    public ResponseEntity<String> deleteRoom(@PathVariable Long id) {
        return GS.invokeDelete("ROOM-SERVICE", "api/rooms/" + id);
    }

    // GET /api/admin/system-status → Eureka discovery summary (Admin only)
    @GetMapping("/api/admin/system-status")
    public ResponseEntity<Map<String, Object>> getSystemStatus() {
        return ResponseEntity.ok(GS.getAggregatedStatus());
    }

    // GET /api/admin/analytics/demand → Async Redis Streams demand analytics (Admin only)
    @GetMapping("/api/admin/analytics/demand")
    public ResponseEntity<String> getDemandAnalytics() {
        return GS.invokeGet("BOOKING-SERVICE", "api/bookings/analytics/demand");
    }

    // GET /api/admin/audit → Async booking audit trail (Admin only)
    @GetMapping("/api/admin/audit")
    public ResponseEntity<String> getBookingAudit() {
        return GS.invokeGet("BOOKING-SERVICE", "api/bookings/audit");
    }

    // ==================== POLYGLOT ML-SERVICE ROUTES (FastAPI + ONNX CPU :8084) ====================

    @GetMapping("/api/ml/health")
    public ResponseEntity<String> mlHealth() {
        return GS.invokeGet("ML-SERVICE", "health");
    }

    @PostMapping("/api/ml/predict/pricing")
    public ResponseEntity<String> mlPredictPricing(@RequestBody Map<String, Object> data) {
        return GS.invokePost("ML-SERVICE", "predict/pricing", data);
    }

    @PostMapping("/api/ml/predict/cancellation-risk")
    public ResponseEntity<String> mlPredictCancellationRisk(@RequestBody Map<String, Object> data) {
        return GS.invokePost("ML-SERVICE", "predict/cancellation-risk", data);
    }

    @PostMapping("/api/ml/analyze/review")
    public ResponseEntity<String> mlAnalyzeReview(@RequestBody Map<String, Object> data) {
        return GS.invokePost("ML-SERVICE", "analyze/review", data);
    }
}

