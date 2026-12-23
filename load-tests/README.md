# StarLight SOA — k6 Load & Chaos Testing Suite

Start the full stack first:
```bash
docker compose up -d --build
```

## 1. Room Search Cold vs Redis-Warm Cache Speedup
```bash
k6 run load-tests/room_search_cache.js
```
Compares `search_cold_ms` (unique query misses hitting PostgreSQL) against `search_warm_ms` (cached queries hitting Redis Cache-Aside).

## 2. 12306-Style Flash-Sale Burst (100 Concurrent Users on Last 1 Room)
```bash
k6 run load-tests/flash_sale_booking.js
```
Creates a temporary room with `totalRooms=1, roomsLeft=1`, launches 100 simultaneous `POST /api/bookings` requests with unique `Idempotency-Key` headers, and enforces `flash_sale_201_created == 1`, zero `500` responses, and `final roomsLeft == 0`.

## 3. ML Throughput + Circuit Breaker Chaos Fallback
```bash
k6 run load-tests/ml_resilience.js
# Halfway through the 30s run (around t=12s), stop ml-service in another terminal:
docker stop starlight-ml-service
# Observe checkout continuing with HTTP 201 and pricingReasonTag="BASE_RATE_FALLBACK" within 500ms!
docker start starlight-ml-service
```
