package soa.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import soa.model.Booking;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Publishes domain events to a Redis Stream ({@code XADD}) off the request thread and only AFTER the DB commit, so
 * consumers never see an event for a booking that rolled back. If Redis is disabled/unreachable the event is handed
 * straight to the in-process consumer (still asynchronous), so audit + analytics keep working.
 * <p>
 * Why Redis Streams (not RabbitMQ/Kafka): Redis is already required for caching, rate limiting and idempotency;
 * Streams add consumer groups, ack and replay without a 5th piece of infrastructure.
 */
@Service
public class BookingEventPublisher {

    public static final String STREAM = "starlight:booking-events";
    private static final Logger log = LoggerFactory.getLogger(BookingEventPublisher.class);
    private static final long REDIS_RETRY_AFTER_MS = 5_000;

    private final StringRedisTemplate redis;
    private final BookingEventConsumer consumer;
    private final boolean redisEnabled;
    private volatile long redisDownUntilMs = 0;

    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "booking-event-publisher");
        t.setDaemon(true);
        return t;
    });

    @Autowired
    public BookingEventPublisher(ObjectProvider<StringRedisTemplate> redisProvider,
                                 BookingEventConsumer consumer,
                                 @Value("${starlight.redis.enabled:true}") boolean redisEnabled) {
        this.redis = redisProvider.getIfAvailable();
        this.consumer = consumer;
        this.redisEnabled = redisEnabled && this.redis != null;
    }

    public void publishAfterCommit(String eventType, Booking booking) {
        final Map<String, String> fields = toFields(eventType, booking);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit(fields);
                }
            });
        } else {
            submit(fields);
        }
    }

    private void submit(Map<String, String> fields) {
        try {
            executor.execute(() -> deliver(fields));
        } catch (RejectedExecutionException e) {
            log.warn("Event executor saturated, dropping event {}", fields.get("eventId"));
        }
    }

    private void deliver(Map<String, String> fields) {
        if (redisEnabled && System.currentTimeMillis() >= redisDownUntilMs) {
            try {
                redis.opsForStream().add(StreamRecords.string(fields).withStreamKey(STREAM));
                redis.opsForStream().trim(STREAM, 10_000, true);
                return;
            } catch (Exception e) {
                redisDownUntilMs = System.currentTimeMillis() + REDIS_RETRY_AFTER_MS;
                log.warn("Redis Stream publish failed, using in-process consumer: {}", e.getMessage());
            }
        }
        consumer.processEvent(fields);
    }

    static Map<String, String> toFields(String eventType, Booking b) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("eventId", UUID.randomUUID().toString());
        f.put("eventType", eventType);
        f.put("bookingDbId", b.getId() == null ? "" : String.valueOf(b.getId()));
        f.put("bookingId", nz(b.getBookingId()));
        f.put("roomId", b.getRoomId() == null ? "" : String.valueOf(b.getRoomId()));
        f.put("userId", nz(b.getUserId()));
        f.put("totalPrice", String.valueOf(b.getTotalPrice()));
        f.put("discountAmount", String.valueOf(b.getDiscountAmount()));
        f.put("promoCode", nz(b.getPromoCode()));
        f.put("status", nz(b.getStatus()));
        f.put("occurredAt", LocalDateTime.now().toString());
        return f;
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
