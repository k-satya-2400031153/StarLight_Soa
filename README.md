# Starlight Stays — Multi-Property Hospitality Reservation & Management System

**Course:** 24SDCS03A – SOA Programming and Microservices  
**Use Case:** PS004 – Multi-Property Hospitality Reservation & Management System  
**Team:** PS04-S-03-02  

Starlight Stays is a full-stack microservices hospitality platform built with **Spring Boot 3.4.1**, **Spring Cloud Netflix Eureka**, **Spring Cloud LoadBalancer**, **JWT + RBAC**, **PostgreSQL**, **Springdoc OpenAPI (Swagger UI)**, **Docker**, **Terraform (IaC)**, and a **React + Vite + Tailwind CSS** frontend.

---

## Architecture & Microservices

| Service | Eureka Name | Port | Key Capabilities |
| --- | --- | --- | --- |
| Eureka Server | `EUREKA-SERVER` | `8761` | Service registry, discovery & Actuator health |
| API Gateway | `GATEWAY` | `8765` | `LoadBalancerClient` routing, JWT auth filter, RBAC, CORS, aggregated Swagger UI |
| User Service | `USER-SERVICE` | `8081` | Registration, login, JWT issuance, profiles |
| Room Service | `ROOM-SERVICE` | `8082` | Property catalog, search, admin CRUD, live inventory sync, guest reviews & rating engine |
| Booking Service | `BOOKING-SERVICE` | `8083` | Reservations, promo discounts (`EARLY30`, `STARLIGHT15`, `VIP10`), room inventory sync, updates & cancellation |
| Frontend App | — | `5173` (dev) / `80` (Docker) | React + Vite UI, interactive guest reviews, promo checkout, printable booking receipts, `/review2` dashboard |

---

## Key Features Integrated End-to-End

1. **Spring Cloud LoadBalancer + Service Discovery:** API Gateway (`GatewayService`) and inter-service calls (`BookingService` ↔ `RoomService`, `ReviewService` ↔ `BookingService`) resolve targets via `LoadBalancerClient` with `DiscoveryClient` fallback.
2. **Verified Guest Reviews & Dynamic Room Rating Engine:** Authenticated guests submit 1–5 star reviews (`POST /api/reviews`), `ROOM-SERVICE` verifies stay history with `BOOKING-SERVICE`, marks `verifiedStay`, and recalculates `Room.rating` & `Room.reviewCount` transactionally.
3. **Promo Code Pricing Engine & Real-Time Inventory Sync:** Applying `EARLY30` (30%), `STARLIGHT15` (15%), or `VIP10` (10%) computes server-side discounts, reserves room inventory (`roomsLeft - 1`) via `ROOM-SERVICE`, and restores availability on cancellation.
4. **Printable Booking Invoices & Cloud-Ready Env Config:** Guests can view and print booking receipts from `/dashboard`, and all services support environment variables + `/actuator/health`.

---

## Quick URLs (Local)

- **Frontend:** `http://localhost:5173`
- **Centralized Swagger UI (Gateway):** `http://localhost:8765/swagger-ui/index.html`
- **Eureka Dashboard:** `http://localhost:8761`
- **Actuator Health:** `http://localhost:8765/actuator/health`

---

## API Endpoints (via Gateway `:8765`)

### Public Endpoints
- `POST /api/auth/register` / `POST /api/auth/login`
- `GET /api/rooms`, `GET /api/rooms/search`, `GET /api/rooms/{id}`
- `GET /api/reviews/room/{roomId}`
- `GET /api/bookings/promos`

### Authenticated User Endpoints (`Authorization: Bearer <token>`)
- `GET /api/users/profile`
- `POST /api/bookings`, `GET /api/bookings/user/{userId}`, `PUT /api/bookings/{id}`, `DELETE /api/bookings/{id}`
- `POST /api/reviews`, `DELETE /api/reviews/{id}`

### Admin Endpoints (`ADMIN` role required)
- `GET /api/admin/users`, `GET /api/admin/bookings`, `GET /api/admin/system-status`
- `POST /api/admin/rooms`, `PUT /api/admin/rooms/{id}`, `DELETE /api/admin/rooms/{id}`

---

## Running Locally

```bat
start_all.bat
```

## Automated Unit, Integration & Contract Testing (JUnit 5 + AssertJ + Spring Boot Test)

```powershell
powershell -ExecutionPolicy Bypass -File .\run_review2_tests.ps1
```

---

## Docker & Terraform Cloud Deployment

### Docker Compose (Full 7-Container Stack)
```bash
cp .env.example .env
docker compose up -d --build
```
- Frontend (Nginx + `/api` proxy): `http://localhost`
- API Gateway / Swagger: `http://localhost:8765/swagger-ui/index.html`
- Eureka Dashboard: `http://localhost:8761`

### Terraform IaC — Azure for Students (`terraform-azure/`)
Provisions an Azure Resource Group, VNet, Subnet, NSG (`80`, `8765`, `8761`, `22`), Public IP + DNS, and Ubuntu VM (`eastasia`) that configures 2 GB swap, installs Docker, and runs `docker compose up -d --build`:
```bash
cd terraform-azure
terraform init
terraform apply -auto-approve
```

### Terraform IaC — AWS (`terraform/`)
Provisions an AWS VPC, Internet Gateway, Public Subnet, Security Group (`80`, `8765`, `8761`, `22`), and EC2 host that installs Docker & launches the entire `docker-compose.yml` stack automatically:
```bash
cd terraform
cp terraform.tfvars.example terraform.tfvars
terraform init
terraform plan
terraform apply
```
