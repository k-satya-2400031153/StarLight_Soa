# StarLight Stays — High-Concurrency Distributed Hospitality & Local ONNX ML Platform

A production-grade, **12306-inspired** polyglot microservices platform built with **Java 21 / Spring Boot 3.4.1**, **Netflix Eureka**, **Redis 7 (Cache-Aside, Lua Token Bucket, Idempotency, Redis Streams)**, **Resilience4j**, **PostgreSQL 16**, **FastAPI + ONNX Runtime (CPU)** powered by models trained locally on an **NVIDIA RTX 4050**, **React 19 + Vite + Tailwind CSS**, **Prometheus + Grafana**, **k6**, **Docker Compose**, and **Terraform (Azure & AWS)**.

---

## System Architecture

```mermaid
flowchart LR
  U["Browser / k6"] --> N["Nginx + React SPA :80"]
  N -->|"/api, /swagger-ui"| G["API Gateway :8765\n(CorrelationID • Redis TokenBucket 429 • JWT + RBAC)"]
  G --> E["Eureka Server :8761"]
  G --> R[("Redis 7 :6379\nCache • RateLimit • Idempotency • Streams")]
  G --> US["User Service :8081"]
  G --> RS["Room Service :8082\n(@Version Optimistic Lock • Cache-Aside)"]
  G --> BS["Booking Service :8083\n(Idempotency-Key • Resilience4j • Streams)"]
  G -->|"/api/ml/**"| ML["ML Service :8084\n(FastAPI + ONNX CPU)"]
  BS -->|"Resilience4j CB"| RS
  BS -->|"500ms CB Fallback"| ML
  RS -->|"Resilience4j CB"| BS
  RS -->|"@Async NLP"| ML
  BS <-->|"XADD / XREADGROUP"| R
  RS <-->|"O(1) Versioned Cache"| R
  US --> PG[("PostgreSQL 16 :5432")]
  RS --> PG
  BS --> PG
  P["Prometheus :9090"] -.->|"scrape /actuator/prometheus & /metrics"| G
  P -.-> RS
  P -.-> BS
  P -.-> ML
  GF["Grafana :3000"] --> P
```

---

## Quick Start (One-Command Docker Compose)

```bash
cp .env.example .env
docker compose up -d --build
```

| Service | URL | Key Capabilities |
| --- | --- | --- |
| **Frontend (Nginx + React)** | http://localhost | AI Dynamic Price badges, Idempotent Checkout, Aspect-Rated Reviews, Admin Risk Console |
| **Centralized Swagger UI** | http://localhost/swagger-ui/index.html | Aggregated OpenAPI specs for Gateway, User, Room & Booking |
| **API Gateway** | http://localhost:8765 | Redis Lua Token-Bucket Rate Limiter (`429`), JWT/RBAC, LoadBalancer, `X-Correlation-ID` |
| **Eureka Dashboard** | http://localhost:8761 | Service Discovery (`USER`, `ROOM`, `BOOKING`, `GATEWAY`, `ML-SERVICE`) |
| **ML Service (FastAPI + ONNX)** | http://localhost:8084/docs | CPU-only ONNX Dynamic Pricing, Cancellation Risk & Aspect Review NLP (`/health`, `/metrics`) |
| **Prometheus** | http://localhost:9090 | Scrapes Micrometer metrics from all 5 Java services + FastAPI `ml-service` |
| **Grafana** | http://localhost:3000 | Pre-provisioned `StarLight SOA Overview` dashboard (`admin / admin`) |

**Demo Accounts:** `admin / admin123` (`ADMIN`) · `satya / pass123` (`USER`)

---

## Core Distributed Systems Capabilities

1. **Zero-Overselling Inventory (`@Version` Optimistic Locking):** `Room` uses JPA `@Version` with `RoomInventoryTxHelper` (`Propagation.REQUIRES_NEW` + `saveAndFlush`) and bounded retry (5 attempts + jitter) in `RoomService`. Verified by `RoomConcurrencyIntegrationTest`: **20 parallel threads competing for the last 1 room → strictly 1 × `201 Created`, 19 × `409 Conflict`, final `roomsLeft = 0`**.
2. **Idempotent Checkout (`Idempotency-Key`):** `IdempotencyService` stores completed responses in Redis (`TTL = 24h`) with a `SET NX` in-flight lock and payload fingerprint check (replays identical retries without double-booking or double stock decrement; rejects mismatched payload reuse with `400`).
3. **Cache-Aside + Anti-Stampede Jitter + O(1) Invalidation:** `RoomCacheService` caches multi-filter room searches with randomized TTL (`60s + 0..20s`) and invalidates all search permutations in O(1) via `INCR rooms:cache:ver` after DB commit (no blocking `KEYS *`).
4. **Atomic Redis Token-Bucket Rate Limiting:** `RateLimiterInterceptor` runs a single-round-trip Redis Lua script ahead of `JwtAuthFilter`, returning `HTTP 429 Too Many Requests` with `Retry-After`, `X-RateLimit-Limit`, and `X-RateLimit-Remaining`.
5. **Async Event-Driven Audit & Demand Analytics (Redis Streams):** `BookingEventPublisher` publishes post-commit `BOOKING_CREATED` / `BOOKING_CANCELLED` events to `starlight:booking-events`; `BookingEventConsumer` (`starlight-audit-group`) persists idempotent `BookingAuditLog` records and serves `/api/admin/analytics/demand`.
6. **Fault Tolerance (Resilience4j) & End-to-End Tracing:** Circuit Breakers, Retries (idempotent reads only; business `409`/`400` excluded via `ignore-exceptions`), and `500ms` ML timeouts ensure graceful degradation to base DB pricing if `ml-service` stops. `X-Correlation-ID` propagates across Gateway → Java services → FastAPI logs.

---

## Locally Trained AI Models & Measured Benchmarks

Models were trained locally on an **NVIDIA GeForce RTX 4050 Laptop GPU (6 GB VRAM, CUDA FP16)** and exported to **CPU-only ONNX Runtime** (`ml-training/run_all.ps1`).  
*Dataset provenance logged explicitly by `ml-training/data_loader.py`: **`[DATA_SOURCE: REAL]`** — **Hotel Booking Demand** (Antonio, Almeida & Nunes 2019: **119,390 raw → 117,161 cleaned rows**, 93,728 train / 23,433 test) and **TripAdvisor Hotel Reviews** (**20,491 real reviews** → 12,000 sampled real reviews + 1,200 labeled spam = 13,200 rows, 10,560 train / 2,640 val).*

### Model Quality Metrics (`ml-training/reports/metrics.json`)

| Model | Dataset (`[DATA_SOURCE: REAL]`) | Primary Metrics | ONNX Size | Parity Drift |
| --- | --- | --- | ---: | ---: |
| **Cancellation Risk Classifier** (LightGBM, `scale_pos_weight=1.67`) | 117,161 real bookings (37.5% cancel rate) | **ROC-AUC: `0.8118`** · **F1: `0.6668`** · Precision: `0.5928` · Recall: `0.7618` | 488.0 KB | `0.000000` |
| **Dynamic Pricing Regressor** (LightGBM) | 117,161 real bookings (ADR multiplier) | **RMSE: `0.1868`** · MAE: `0.1461` · **R²: `0.5214`** | 487.8 KB | `0.000000` |
| **Aspect Review Analyzer** (`distilbert-base-uncased`, FP16 AMP, **1,316 MB peak VRAM**) | 12,000 real TripAdvisor reviews (Cleanliness, Service, Location, Value) | **Aspect MAE: `0.4600`** · **Aspect RMSE: `0.6332`** *(Cleanliness `0.45`, Service `0.43`, Location `0.45`, Value `0.51`)* | 63.7 MB (INT8) / 253.3 MB (FP32) | `0.00000` (FP32) / `0.0907` (INT8) |

> **Honest Scope & Packaging Notes:**
> - **Auxiliary Spam Head:** Because TripAdvisor hotel reviews do not ship with ground-truth spam labels, the auxiliary `is_spam` head is trained using synthetically injected promotional/gibberish templates alongside real TripAdvisor reviews. Its validation score (`1.00`) therefore reflects synthetic template separation rather than production adversarial spam generalization, and is intentionally omitted from the headline model-quality cells above.
> - **Dual ONNX Packaging for Git / CI:** The 63.7 MB DistilBERT INT8 artifact (`ml-service/models/review_aspect_int8.onnx`) is generated locally via `ml-training/run_all.ps1` and gitignored to keep the repository lightweight (<50 MB per file). In fresh Git/CI checkouts without that local artifact, `ml-service` automatically falls back to a compact real-data-trained TF-IDF + Ridge/LogReg ONNX model (`tfidf-onnx-lite-cpu`, <225 KB, Aspect MAE `0.4931`) so CPU ONNX inference works out-of-the-box everywhere.

### Measured Inference Latency (`ml-training/reports/benchmarks.md`, AMD 16-core CPU & RTX 4050)

| Task | Runtime | p50 (ms) | p95 (ms) | Throughput (req/s) | Artifact Size | Memory / VRAM |
| --- | --- | ---: | ---: | ---: | ---: | --- |
| Aspect Review NLP | PyTorch FP32 (CPU) | 53.34 | 67.92 | 18.5 | 253.2 MB | 1262 MB RAM |
| Aspect Review NLP | PyTorch FP16 (RTX 4050 GPU) | 8.89 | 11.31 | 109.3 | 253.2 MB | 356 MB VRAM |
| Aspect Review NLP | ONNX Runtime FP32 (CPU) | 37.27 | 38.83 | 26.8 | 253.3 MB | 1949 MB RAM |
| Aspect Review NLP | **ONNX Runtime INT8 (CPU)** | **23.33** | **52.97** | **35.3** | **63.7 MB (-74.9%)** | 2033 MB RAM |
| Dynamic Pricing | LightGBM Native (CPU) | 0.070 | 0.866 | 6,034 | 643.7 KB | — |
| Dynamic Pricing | **ONNX Runtime (CPU)** | **0.027** | **0.053** | **29,347** | **487.8 KB** | — |
| Cancellation Risk | LightGBM Native (CPU) | 0.068 | 0.258 | 1,480 | 743.4 KB | — |
| Cancellation Risk | **ONNX Runtime (CPU)** | **0.038** | **0.062** | **25,509** | **488.0 KB** | — |

---

## Automated Tests & Load Testing (`k6`)

### Automated Test Suites (Verified Locally)
| Suite | Command | Status |
| --- | --- | --- |
| Gateway (JWT, RBAC, LoadBalancer, Rate Limiter 429, CorrelationID & Prometheus) | `cd starlight-backend/gateway && mvnw.cmd test` | **18 / 18 PASS** |
| User Service (Auth, JWT, Integration) | `cd starlight-backend/userservice && mvnw.cmd test` | **16 / 16 PASS** |
| Room Service (CRUD, Cache-Aside, Reviews, 20-Thread Concurrency) | `cd starlight-backend/roomservice && mvnw.cmd test` | **24 / 24 PASS** |
| Booking Service (Promos, Idempotency, Async Audit, ML 500ms Fallback) | `cd starlight-backend/bookingservice && mvnw.cmd test` | **19 / 19 PASS** |
| FastAPI ONNX `ml-service` (Pricing, Risk, NLP, Spam, 422, Metrics) | `pytest -v ml-service/tests/test_ml_service.py` | **5 / 5 PASS** |
| React Frontend Production Build | `cd starlight-frontend && npm run build` | **PASS** |

### Load Test & Chaos Benchmarks (`load-tests/` — Live 11-Container Run)
*Measured live on **GitHub Actions `ubuntu-latest` (`4 vCPU AMD EPYC 7763`, `15 GiB RAM`)** with all **11 Docker Compose containers** running simultaneously (`k6 v0.54.0`, verified in [Workflow Run `#51373075528`](https://github.com/k-satya-2400031153/StarLight_Soa/actions/runs/51373075528) via `.github/workflows/k6-benchmarks.yml`):*

| Scenario | Command | Target Assertion | Measured Result (Live 11-Container Stack) |
| --- | --- | --- | --- |
| **Room Search Cold vs Redis-Warm** (`1 VU` cold vs `20 VUs` warm @ `194.8 req/s`) | `k6 run load-tests/room_search_cache.js` | Warm p95 `< 120 ms`, error rate `< 1%` | **PASS** — Cold: `avg 61.12 ms`, `p50 22.91 ms`, **`p95 200.62 ms`** · Warm (20× concurrency): `avg 31.45 ms`, `p50 24.59 ms`, **`p95 78.92 ms`** (**2.54× p95 / 1.94× avg speedup**), `0.00%` errors (`4,886 / 4,886`), Prometheus hit ratio **`99.65%`** (`4,869 hits / 17 misses`) |
| **Flash-Sale 100 VUs on Last 1 Room** (`@Version` + `Idempotency-Key`) | `k6 run load-tests/flash_sale_booking.js` | Strictly `1 × 201`, `99 × 409`, `roomsLeft == 0` | **PASS (0 Oversells)** — Strictly **`1 × 201 Created`**, **`99 × 409 Conflict`**, `0 × 500`, teardown audit **`Room 7 final roomsLeft = 0`**, burst `p50 1.06 s` / `p95 1.31 s` (100 VUs resolved in `1.5 s`) |
| **ML Throughput + Live Chaos Fallback** (`docker stop starlight-ml-service` at `t=12s`) | `k6 run load-tests/ml_resilience.js` + `docker stop` | Checkout `< 2%` error rate, `BASE_RATE_FALLBACK` active | **PASS (`0.00%` Checkout Errors)** — Direct ML pricing (Gateway → FastAPI ONNX): **`p50 34.81 ms`**, **`p95 78.87 ms`** · Resilient Checkouts: **`339 / 339` succeeded** (`119` live dynamic ML + **`220` automatic `BASE_RATE_FALLBACK`**), overall `p50 31.00 ms` / `p95 113.86 ms`, Prometheus confirmed `mlService` Circuit Breaker **`OPEN (1.0)`** while `roomService` stayed **`CLOSED (1.0)`** |

---

## Engineering Decisions & Trade-offs

- **Optimistic Locking (`@Version` + `REQUIRES_NEW`) vs Pessimistic Locking (`SELECT FOR UPDATE`):** Optimistic locking avoids holding database row locks across network/application hops and prevents deadlocks under normal mixed workloads; a dedicated `RoomInventoryTxHelper` guarantees every retry reads fresh committed state. Under extreme single-SKU hot-spot traffic (thousands of req/s on one room), a Redis Lua pre-decrement gate can be layered in front.
- **Cache-Aside + TTL Jitter + O(1) Versioned Eviction vs `KEYS *` / Write-Through:** Multi-filter room searches create combinatorial cache keys. Incrementing a single namespace integer (`rooms:cache:ver`) invalidates every stale query in O(1) without blocking Redis's single event loop, while randomized `60s + 0..20s` TTL prevents thundering-herd expirations.
- **Redis Streams vs RabbitMQ / Kafka:** Reuses the Redis instance already deployed for caching, rate limiting, and idempotency—delivering consumer groups, acknowledgments, and replay without extra broker RAM. Consumer deduplication via unique `eventId` handles at-least-once delivery safely.
- **CPU ONNX Runtime INT8 vs GPU PyTorch in Production:** Training runs on the local RTX 4050 GPU with FP16 AMP (1.32 GB VRAM), while serving runs on CPU-only `onnxruntime` + Rust `tokenizers`—cutting image size by >3 GB, shrinking DistilBERT by 74.9%, achieving **2.29x faster CPU inference (`23.33 ms` p50)**, and eliminating GPU cloud hosting costs.

---

## Cloud Deployment (Terraform IaC) & Interview Prep
- **Azure IaC:** `terraform-azure/` provisions Resource Group, VNet, Subnet, NSG, Static Public IP + DNS, and Ubuntu 22.04 VM bootstrapping Docker Compose.
- **AWS IaC:** `terraform/` provides an equivalent VPC + EC2 deployment template.
- **Deep-Dive Walkthrough & Q&A:** See [INTERVIEW_PREP.md](INTERVIEW_PREP.md) for class-by-class request traces and 10 system-design/ML interview Q&As.
