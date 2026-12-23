# StarLight SOA — Production Architecture & System Design Interview Defense Pack

This document maps every upgraded distributed-systems and applied-ML flow to the **exact files, classes, and trade-offs** implemented in `StarLight_Soa`.

---

## 1. End-to-End Request Lifecycles

### A. Flash-Sale Booking Checkout (`POST /api/bookings`)
1. **Nginx (`starlight-frontend/nginx.conf`)** reverse-proxies `/api/` to `gateway:8765`.
2. **`CorrelationIdFilter` (`gateway/.../CorrelationIdFilter.java`, `HIGHEST_PRECEDENCE`)** reads or generates `X-Correlation-ID`, stores it in SLF4J `MDC("correlationId")`, and echoes it on the HTTP response.
3. **`RateLimiterInterceptor` (`gateway/.../RateLimiterInterceptor.java`, order `1`)** executes an atomic **Redis Lua Token-Bucket script** (`HMGET`/`HMSET`/`EXPIRE`). If tokens `< 1`, immediately returns `429 Too Many Requests` + `Retry-After` before touching JWT parsing or downstream services.
4. **`JwtAuthFilter` (`gateway/.../JwtAuthFilter.java`, order `2`)** validates the HMAC-SHA JWT via `JwtUtil`, extracts `username` and `role`, blocks unauthorized requests (`401`) and non-ADMIN `/api/admin/**` calls (`403`).
5. **`GatewayController` → `GatewayService` (`gateway/.../GatewayService.java`)** resolves `BOOKING-SERVICE` via Spring Cloud `LoadBalancerClient` (with `DiscoveryClient` fallback) and forwards `Idempotency-Key` and `X-Correlation-ID`.
6. **`BookingController` → `IdempotencyService` (`bookingservice/.../IdempotencyService.java`)**:
   - Computes request payload fingerprint (`userId|roomId|checkIn|checkOut|guests|promoCode`).
   - Checks `idem:booking:{key}:result` in Redis (`TTL = 24h`). Replays original `Booking` on exact retries (zero duplicate DB write, zero double stock decrement); returns `400` if the same key is reused with a different payload.
   - Acquires a short `SET NX EX 30` in-flight lock (`idem:booking:{key}:lock`) so concurrent duplicate retries wait for the original request instead of racing.
7. **`BookingService` (`bookingservice/.../BookingService.java`)**:
   - Validates dates and server-side promo code (`EARLY30`, `STARLIGHT15`, `VIP10`).
   - Calls `RoomServiceClient.getRoom(roomId)` (`@Retry` + `@CircuitBreaker`, read degrades gracefully) to enrich room details and compute occupancy ratio.
   - Calls `RoomServiceClient.reserve(roomId)` (`POST /api/rooms/{id}/reserve`, **no `@Retry`** because inventory reservation is non-idempotent; `RoomSoldOutException` is in `ignore-exceptions` so normal `409` responses never trip the Circuit Breaker; outage fails closed with `503`).
   - Calls `MlServiceClient.predictPricing` & `predictCancellationRisk` (`500ms` socket timeout + Resilience4j `@CircuitBreaker` → smooth degradation to `1.0x BASE_RATE_FALLBACK` / `UNAVAILABLE` if `ml-service` is slow or stopped).
   - Persists `Booking` in PostgreSQL. If `BR.save(...)` fails after reservation succeeded, executes compensating `roomServiceClient.release(roomId)` so stock is never leaked.
8. **Optimistic Lock inside Room Service (`RoomController` → `RoomService` → `RoomInventoryTxHelper`)**:
   - `RoomService.adjustInventory` runs a bounded retry loop (up to 5 attempts with jittered backoff) OUTSIDE any transaction.
   - Each attempt calls `RoomInventoryTxHelper.adjustOnce` annotated `@Transactional(propagation = REQUIRES_NEW)` so every retry starts with a fresh Hibernate Persistence Context and fresh `@Version`.
   - `RR.saveAndFlush(room)` executes `UPDATE rooms SET rooms_left = ?, available = ?, version = version + 1 WHERE id = ? AND version = ?`. Losing threads catch `ObjectOptimisticLockingFailureException`, retry, observe `roomsLeft == 0`, and throw `RoomSoldOutException` → **`409 Conflict`**.
   - On success, `RoomCacheService.evictAfterCommit()` bumps the O(1) cache namespace version (`INCR rooms:cache:ver`) after transaction commit.
9. **Async Post-Commit Domain Events (`BookingEventPublisher` → Redis Streams → `BookingEventConsumer`)**:
   - After DB commit (`TransactionSynchronization.afterCommit`), `BookingEventPublisher` pushes `BOOKING_CREATED` asynchronously (`XADD starlight:booking-events`) on a daemon pool without blocking the checkout HTTP response.
   - `BookingEventConsumer` reads via consumer group `starlight-audit-group`, writes `BookingAuditLog` idempotently (unique `eventId`), ACKs the stream entry, and powers `GET /api/admin/analytics/demand`.

### B. Cached Multi-Filter Room Search (`GET /api/rooms/search`)
`Gateway` → `RoomController` → `RoomService.searchRooms` → `RoomCacheService.getOrLoadSearch`:
1. Reads current namespace generation `ver` (`rooms:cache:ver`).
2. Checks `rooms:v{ver}:search:{loc}:{type}:{min}:{max}:{guests}` in Redis.
3. On hit: increments `starlight_room_cache_hits_total` and returns deserialized rooms in sub-millisecond time.
4. On miss: increments `starlight_room_cache_misses_total`, runs JPQL query against PostgreSQL, stores JSON in Redis with **anti-stampede TTL** (`60s + random(0..20s)`).

### C. Verified Review + Non-Blocking DistilBERT Aspect Analysis (`POST /api/reviews`)
1. `GatewayController` injects authenticated `username` from JWT.
2. `ReviewService.addReview` calls `BookingServiceClient.hasVerifiedBooking` (Resilience4j `@Retry` + `@CircuitBreaker`, degrades cleanly to `verifiedStay = false` if Booking Service is down).
3. Saves `RoomReview`, recalculates `Room.rating` & `Room.reviewCount` transactionally, and evicts Room search cache after commit.
4. After commit, dispatches `ReviewMlClient.enrichReviewAsync` (`@Async`, propagating `X-Correlation-ID` into thread MDC) → FastAPI `ml-service` `/analyze/review` (DistilBERT INT8 ONNX on CPU, ~30ms) → updates `cleanlinessScore`, `serviceScore`, `locationScore`, `valueScore`, `spamFlag` asynchronously without blocking the user.

---

## 2. Ten Tough System-Design & Cross-Questioning Q&As

### Q1. Why Optimistic Locking (`@Version` + bounded retries) instead of Pessimistic Locking (`SELECT ... FOR UPDATE`) for 12306-style inventory?
- **Answer:** Under normal load, most rooms aren't simultaneously contended, so optimistic locking avoids holding DB row locks across application/network time, maximizes HikariCP connection throughput, and eliminates deadlocks. Under flash-sale bursts on 1 room, `RoomInventoryTxHelper` isolates each attempt in a short `REQUIRES_NEW` transaction with `saveAndFlush`; losing threads fail fast with `409 Conflict` instead of piling up blocked DB connections—verified live in `k6` across 100 concurrent VUs on 1 room (**strictly `1 × 201`, `99 × 409`, `0 × 500`, `roomsLeft = 0`** in `1.5 s`). *Trade-off:* Under extreme sustained contention on a single hot key with many rooms (e.g., 1,000 tickets/sec), optimistic retries cause wasted DB round-trips — at that scale, the next evolution is a Redis Lua atomic inventory counter (`DECRBY` with floor `0`) as a fast pre-filter backed by async DB sync.

### Q2. Why did you put `RoomInventoryTxHelper` in a separate Spring bean instead of calling a `@Transactional(REQUIRES_NEW)` helper method inside `RoomService`?
- **Answer:** Spring AOP proxies wrap bean boundaries. Self-invocation (`this.adjustOnce(...)`) bypasses the proxy completely, so `@Transactional(REQUIRES_NEW)` would silently be ignored and retries would reuse the same stale Hibernate first-level cache/EntityManager! Separating `RoomInventoryTxHelper` guarantees every retry opens a fresh transaction and reads the latest `version` from PostgreSQL.

### Q3. Why does `RoomCacheService` use an O(1) versioned namespace counter (`INCR rooms:cache:ver`) instead of `KEYS rooms:*` + `DEL`?
- **Answer:** Redis is single-threaded; `KEYS *` is O(N) and blocks the entire Redis server during eviction (stalling rate limiting and idempotency checks simultaneously!). Bumping a single integer key (`INCR rooms:cache:ver`) is O(1), non-blocking, and immediately orphans all stale multi-filter search permutations (`location × type × minPrice × maxPrice × guests`) while old keys naturally expire via TTL. Pairing it with `evictAfterCommit()` prevents a concurrent reader from re-caching uncommitted data, and adding `0..20s` random TTL jitter prevents synchronized cache stampedes.

### Q4. Why is `RoomServiceClient.reserve()` NOT annotated with Resilience4j `@Retry`, while `getRoom()` IS?
- **Answer:** `GET /api/rooms/{id}` is idempotent, so retrying a transient timeout is safe. `POST /api/rooms/{id}/reserve` mutates inventory: if the first request succeeded on `ROOM-SERVICE` but timed out while returning the HTTP response, an automatic client retry would decrement inventory twice! Instead, `reserve()` fails closed with `503` on outage, `RoomSoldOutException` (`409`) is explicitly listed in `ignore-exceptions` so sold-out business responses never open the Circuit Breaker, and checkout-level safety is handled by the client's `Idempotency-Key`.

### Q5. What happens if a client retries `POST /api/bookings` twice concurrently with the exact same `Idempotency-Key`? And what if they reuse that key with a different `roomId`?
- **Answer:** First request acquires a Redis `SET NX EX 30` in-flight lock (`idem:booking:{key}:lock`). The concurrent retry sees the lock, polls briefly for `idem:booking:{key}:result`, and either replays the completed `Booking` or returns `409 Conflict` ("still being processed") — never double-booking. Once completed, only successful responses are stored (`TTL = 24h`) along with a payload fingerprint (`userId|roomId|checkIn|checkOut|guests|promoCode`). Reusing the key with a different payload throws `IllegalArgumentException` (`400 Bad Request`) to catch client bugs instead of silently returning the wrong booking.

### Q6. Why did you choose Redis Streams over RabbitMQ or Kafka for booking events?
- **Answer:** Redis is already in our stack for caching, rate limiting, and idempotency. Redis Streams provides durable append-only logs, consumer groups (`XREADGROUP` + `XACK`), replay, and bounded memory (`XTRIM MAXLEN ~ 10000`) with zero extra container RAM footprint (avoiding a ~250 MB RabbitMQ Erlang VM or multi-container Kafka/KRaft cluster on laptop/B2ms deployments). Because Streams guarantee **at-least-once** delivery, `BookingEventConsumer` deduplicates using a unique constraint on `BookingAuditLog.eventId` and only ACKs after DB commit. *When to migrate to Kafka:* multi-team fan-out, long retention (weeks/months), or >100k events/sec partitioned across many consumer instances.

### Q7. Why does `RateLimiterInterceptor` run as a Redis Lua script before `JwtAuthFilter`?
- **Answer:** A naive read-modify-write (`GET` → compute → `SET`) across multiple Gateway replicas has a classic TOCTOU race condition allowing bursts past the limit. Executing the Token Bucket inside a single Redis Lua script makes refill + check + decrement atomic in 1 network round-trip. Registering it at `.order(1)` before `JwtAuthFilter` (`.order(2)`) rejects abusive traffic before paying HMAC-SHA JWT parsing CPU cost, and returns standard `429 Too Many Requests` + `Retry-After` + `X-RateLimit-Remaining` headers.

### Q8. Why train on RTX 4050 GPU with PyTorch FP16 but serve production inference on CPU-only ONNX Runtime INT8?
- **Answer:** Training DistilBERT benefits massively from RTX 4050 Tensor Cores (FP16 AMP kept peak VRAM at **1.32 GB** out of 6 GB across 10,560 real TripAdvisor reviews). Serving PyTorch in production, however, pulls a ~3–4 GB container image and requires expensive GPU instances. Exporting to ONNX + Dynamic INT8 quantization shrank the DistilBERT artifact by **74.9%** (`253.3 MB → 63.7 MB`), cut CPU p50 latency more than in half (`53.34 ms → 23.33 ms`, **2.29x speedup**), ran LightGBM tabular models trained on 117,161 real hotel bookings in **0.027–0.038 ms p50**, and lets the entire 11-container stack run on any standard CPU laptop or cloud VM.

### Q9. How do you guarantee `ml-service` never becomes a single point of failure for hotel checkout?
- **Answer:** Three defense layers: (1) Hard `500ms` connect/read timeout on `MlServiceClient` and `ReviewMlClient` so a hanging Python worker cannot exhaust Tomcat threads; (2) Resilience4j `@CircuitBreaker(name = "mlService")` trips after 50% failures across a 10-call window, immediately short-circuiting subsequent calls for 15s; (3) Graceful degradation fallbacks return `multiplier = 1.0 (BASE_RATE_FALLBACK)` and `riskTier = UNAVAILABLE` for bookings, while review NLP runs `@Async` post-commit so `POST /api/reviews` latency is completely decoupled from Transformer inference time. Verified live via `k6` chaos testing (`docker stop starlight-ml-service` mid-run): **`339 / 339` checkouts succeeded (`0.00%` error rate; `119` dynamic ML + `220` automatic `BASE_RATE_FALLBACK`)** while Prometheus confirmed `mlService` Circuit Breaker transitioned to `OPEN (1.0)` with `roomService` unaffected (`CLOSED`).

### Q10. How did you handle class imbalance in both the Cancellation Classifier and Review Spam Detector, and how do you trace a single request across Java + Python?
- **Answer:** For cancellation risk (**37.5%** real cancellation rate in the 117,161-row Antonio et al. Hotel Booking Demand dataset), LightGBM uses `scale_pos_weight = (1 - p) / p = 1.67` and evaluates with **ROC-AUC (`0.8118`)**, **F1 (`0.6668`)**, Precision (`0.5928`), and Recall (`0.7618`) rather than raw accuracy. For the review analyzer, the primary **Aspect Regression head (`MAE: 0.4600`, `RMSE: 0.6332`)** is trained and evaluated on 12,000 real TripAdvisor hotel reviews; the auxiliary spam head uses `BCEWithLogitsLoss(pos_weight=...)` over synthetically injected promotional/gibberish templates (and masks spam rows out of the `SmoothL1Loss` aspect head). In interviews, be explicit that the `1.00` validation score on the spam head measures synthetic template separation—not production adversarial spam accuracy—and that fresh Git/CI clones without the local 63.7 MB `review_aspect_int8.onnx` artifact fall back automatically to the real-data-trained `tfidf-onnx-lite-cpu` ONNX model (<225 KB, Aspect MAE `0.4931`). For observability, `CorrelationIdFilter` (Java) and `correlation_id_middleware` (FastAPI) propagate `X-Correlation-ID` across every HTTP hop and log line, while Micrometer + `prometheus_client` feed Prometheus and a pre-provisioned Grafana dashboard.
