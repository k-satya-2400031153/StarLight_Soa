package soa.model;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/** Durable audit trail written asynchronously by the booking-event consumer (never on the checkout path). */
@Entity
@Table(name = "booking_audit_logs", indexes = {
        @Index(name = "idx_audit_room", columnList = "roomId"),
        @Index(name = "idx_audit_type", columnList = "eventType")
})
public class BookingAuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Unique: Redis Streams is at-least-once, so redelivered events must be de-duplicated. */
    @Column(unique = true, nullable = false, length = 64)
    private String eventId;

    private String eventType;       // BOOKING_CREATED | BOOKING_CANCELLED
    private Long bookingDbId;
    private String bookingId;
    private Long roomId;
    private String userId;
    private int totalPrice;
    private int discountAmount;
    private String promoCode;
    private String status;
    private LocalDateTime occurredAt;
    private LocalDateTime processedAt;

    public BookingAuditLog() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }
    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }
    public Long getBookingDbId() { return bookingDbId; }
    public void setBookingDbId(Long bookingDbId) { this.bookingDbId = bookingDbId; }
    public String getBookingId() { return bookingId; }
    public void setBookingId(String bookingId) { this.bookingId = bookingId; }
    public Long getRoomId() { return roomId; }
    public void setRoomId(Long roomId) { this.roomId = roomId; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public int getTotalPrice() { return totalPrice; }
    public void setTotalPrice(int totalPrice) { this.totalPrice = totalPrice; }
    public int getDiscountAmount() { return discountAmount; }
    public void setDiscountAmount(int discountAmount) { this.discountAmount = discountAmount; }
    public String getPromoCode() { return promoCode; }
    public void setPromoCode(String promoCode) { this.promoCode = promoCode; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getOccurredAt() { return occurredAt; }
    public void setOccurredAt(LocalDateTime occurredAt) { this.occurredAt = occurredAt; }
    public LocalDateTime getProcessedAt() { return processedAt; }
    public void setProcessedAt(LocalDateTime processedAt) { this.processedAt = processedAt; }
}
