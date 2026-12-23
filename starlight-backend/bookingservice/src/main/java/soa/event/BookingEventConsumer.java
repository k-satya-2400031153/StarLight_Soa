package soa.event;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import soa.model.BookingAuditLog;
import soa.repo.BookingAuditLogRepository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Consumes booking events (Redis Streams consumer group {@code starlight-audit-group}) and writes the durable
 * audit trail that also powers demand analytics. Delivery is at-least-once, so persistence is idempotent via the unique
 * {@code eventId}; a record is ACKed only after it is stored.
 */
@Service
public class BookingEventConsumer {

    public static final String GROUP = "starlight-audit-group";
    private static final Logger log = LoggerFactory.getLogger(BookingEventConsumer.class);
    private static final long REDIS_RETRY_AFTER_MS = 5_000;

    private final StringRedisTemplate redis;
    private final BookingAuditLogRepository repo;
    private final boolean redisEnabled;
    private final String consumerName = "booking-" + UUID.randomUUID().toString().substring(0, 8);
    private volatile boolean groupReady = false;
    private volatile long redisDownUntilMs = 0;
    private final AtomicLong processed = new AtomicLong();

    @Autowired
    public BookingEventConsumer(ObjectProvider<StringRedisTemplate> redisProvider,
                                BookingAuditLogRepository repo,
                                @Value("${starlight.redis.enabled:true}") boolean redisEnabled) {
        this.redis = redisProvider.getIfAvailable();
        this.repo = repo;
        this.redisEnabled = redisEnabled && this.redis != null;
    }

    @PostConstruct
    void init() {
        ensureGroup();
    }

    private void ensureGroup() {
        if (!redisEnabled || groupReady) return;
        try {
            redis.opsForStream().createGroup(BookingEventPublisher.STREAM, ReadOffset.from("0"), GROUP);
            groupReady = true;
        } catch (Exception e) {
            String msg = String.valueOf(e.getMessage()) + String.valueOf(e.getCause());
            if (msg.contains("BUSYGROUP")) {
                groupReady = true;                       // group already exists: fine
            } else {
                // stream may not exist yet (no event published) -> publisher creates it; retry on next poll
                log.debug("Consumer group not ready yet: {}", e.getMessage());
            }
        }
    }

    @Scheduled(fixedDelay = 1000)
    public void poll() {
        if (!redisEnabled || System.currentTimeMillis() < redisDownUntilMs) return;
        try {
            if (!groupReady) {
                ensureGroup();
                if (!groupReady) {
                    // Stream may not exist yet: create it with MKSTREAM semantics by adding on first publish
                    return;
                }
            }
            @SuppressWarnings("unchecked")
            List<MapRecord<String, Object, Object>> records = redis.opsForStream().read(
                    Consumer.from(GROUP, consumerName),
                    StreamReadOptions.empty().count(50),
                    StreamOffset.create(BookingEventPublisher.STREAM, ReadOffset.lastConsumed()));
            if (records == null) return;
            for (MapRecord<String, Object, Object> rec : records) {
                Map<String, String> fields = new LinkedHashMap<>();
                rec.getValue().forEach((k, v) -> fields.put(String.valueOf(k), String.valueOf(v)));
                processEvent(fields);
                redis.opsForStream().acknowledge(BookingEventPublisher.STREAM, GROUP, rec.getId());
            }
        } catch (Exception e) {
            String msg = String.valueOf(e.getMessage());
            if (msg.contains("NOGROUP")) {
                groupReady = false;
            } else {
                redisDownUntilMs = System.currentTimeMillis() + REDIS_RETRY_AFTER_MS;
                log.warn("Event consumer paused for {}s: {}", REDIS_RETRY_AFTER_MS / 1000, msg);
            }
        }
    }

    /** Persist one event idempotently. Safe to call from the in-process fallback path too. */
    public void processEvent(Map<String, String> f) {
        String eventId = f.get("eventId");
        if (eventId == null || repo.existsByEventId(eventId)) return;
        BookingAuditLog entry = new BookingAuditLog();
        entry.setEventId(eventId);
        entry.setEventType(f.get("eventType"));
        entry.setBookingDbId(parseLong(f.get("bookingDbId")));
        entry.setBookingId(f.get("bookingId"));
        entry.setRoomId(parseLong(f.get("roomId")));
        entry.setUserId(f.get("userId"));
        entry.setTotalPrice(parseInt(f.get("totalPrice")));
        entry.setDiscountAmount(parseInt(f.get("discountAmount")));
        entry.setPromoCode(f.get("promoCode"));
        entry.setStatus(f.get("status"));
        entry.setOccurredAt(parseTime(f.get("occurredAt")));
        entry.setProcessedAt(LocalDateTime.now());
        try {
            repo.save(entry);
            processed.incrementAndGet();
        } catch (DataIntegrityViolationException duplicate) {
            // redelivered event already stored by another consumer instance: ignore
        }
    }

    public List<BookingAuditLog> recentAudit() {
        return repo.findTop50ByOrderByIdDesc();
    }

    /** Demand analytics computed from the durable audit trail (correct across multiple consumer instances). */
    public Map<String, Object> demandSnapshot() {
        Map<Long, long[]> perRoom = new TreeMap<>();   // [bookings, cancellations, revenue]
        long totalBookings = 0, totalCancellations = 0, revenue = 0;
        for (Object[] row : repo.demandByRoomAndType()) {
            Long roomId = ((Number) row[0]).longValue();
            String type = String.valueOf(row[1]);
            long count = ((Number) row[2]).longValue();
            long sum = ((Number) row[3]).longValue();
            long[] agg = perRoom.computeIfAbsent(roomId, k -> new long[3]);
            if ("BOOKING_CREATED".equals(type)) {
                agg[0] += count; agg[2] += sum; totalBookings += count; revenue += sum;
            } else if ("BOOKING_CANCELLED".equals(type)) {
                agg[1] += count; totalCancellations += count;
            }
        }
        List<Map<String, Object>> rooms = new ArrayList<>();
        perRoom.forEach((roomId, a) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("roomId", roomId);
            m.put("bookings", a[0]);
            m.put("cancellations", a[1]);
            m.put("cancellationRate", a[0] == 0 ? 0.0 : Math.round(1000.0 * a[1] / a[0]) / 1000.0);
            m.put("revenue", a[2]);
            rooms.add(m);
        });
        rooms.sort(Comparator.comparingLong((Map<String, Object> m) -> (Long) m.get("bookings")).reversed());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalBookings", totalBookings);
        out.put("totalCancellations", totalCancellations);
        out.put("overallCancellationRate", totalBookings == 0 ? 0.0 : Math.round(1000.0 * totalCancellations / totalBookings) / 1000.0);
        out.put("grossRevenue", revenue);
        out.put("eventsProcessedByThisInstance", processed.get());
        out.put("rooms", rooms);
        out.put("source", "booking_audit_logs (fed asynchronously via " + (redisEnabled ? "Redis Streams" : "in-process queue") + ")");
        return out;
    }

    private static Long parseLong(String s) {
        try { return (s == null || s.isBlank()) ? null : Long.valueOf(s); } catch (NumberFormatException e) { return null; }
    }
    private static int parseInt(String s) {
        try { return (s == null || s.isBlank()) ? 0 : Integer.parseInt(s); } catch (NumberFormatException e) { return 0; }
    }
    private static LocalDateTime parseTime(String s) {
        try { return (s == null || s.isBlank()) ? LocalDateTime.now() : LocalDateTime.parse(s); } catch (Exception e) { return LocalDateTime.now(); }
    }
}
