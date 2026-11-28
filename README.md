# Starlight Stays — Multi-Property Hospitality Reservation & Management System

**Course:** 24SDCS03A – SOA Programming and Microservices  
**Use Case:** PS004 – Multi-Property Hospitality Reservation & Management System  
**Team:** PS04-S-03-02  

Starlight Stays is a full-stack microservices hospitality platform built with **Spring Boot 3.4.1**, **Spring Cloud Netflix Eureka**, **Spring Cloud LoadBalancer**, **JWT + RBAC**, **PostgreSQL**, **Springdoc OpenAPI (Swagger UI)**, **Docker**, **Terraform (IaC)**, and a **React + Vite + Tailwind CSS** frontend.

---

## 🌐 Live Deployment (Microsoft Azure — Terraform + Docker)

| What | URL |
| --- | --- |
| **Website (Frontend)** | http://172.198.63.19 |
| **Swagger UI (via Nginx)** | http://172.198.63.19/swagger-ui/index.html |
| **Gateway Swagger UI** | http://172.198.63.19:8765/swagger-ui/index.html |
| **Eureka Dashboard** | http://172.198.63.19:8761 |
| **Gateway Health** | http://172.198.63.19:8765/actuator/health |
| **DNS name** | `starlight-11wuyl.indiasouthcentral.cloudapp.azure.com` |
| **GitHub** | https://github.com/k-satya-2400031153/StarLight_Soa |

- **Cloud:** Azure for Students, region `indiasouthcentral`, VM `Standard_B2ms` (2 vCPU / 8 GB), Ubuntu 22.04.
- **Infrastructure as Code:** `terraform-azure/` creates the Resource Group, VNet, Subnet, NSG, Static Public IP + DNS label, NIC and VM.
- **Runtime:** the VM's cloud-init installs Docker, clones this repo, and runs `docker compose up -d --build`, which starts 7 containers (Postgres, Eureka, User, Room, Booking, Gateway, Frontend/Nginx).

**Demo accounts:** `admin / admin123` (ADMIN) · `satya / pass123` (USER)

```mermaid
flowchart LR
  U["Browser"] --> N["Nginx Frontend :80"]
  N -->|"/api, /swagger-ui"| G["API Gateway :8765 (JWT + RBAC)"]
  G --> E["Eureka :8761"]
  G --> US["User Service :8081"]
  G --> RS["Room Service :8082"]
  G --> BS["Booking Service :8083"]
  BS -->|"LoadBalancer"| RS
  RS -->|"verify stay"| BS
  US --> DB[("PostgreSQL")]
  RS --> DB
  BS --> DB
```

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
3. **Promo Code Pricing Engine & Real-Time Inventory Sync:** Applying `EARLY30` (30%), `STARLIGHT15` (15%), or `VIP10` (10%) computes server-side discounts, reserves room inventory (`roomsLeft - 1`) via `ROOM-SERVICE`, and restores availability on cancellation. Rooms with stock ≥ 100000 are treated as **unlimited** (never sell out); seeded rooms use `999999`.
4. **Printable Booking Invoices & Cloud-Ready Env Config:** Guests can view and print booking receipts from `/dashboard`, and all services support environment variables + `/actuator/health`.
5. **Easy Booking API:** Only `roomId` and `username` are required. The server fills in missing dates (check-in tomorrow, 1 night), guests (1), and price (room rate × nights, then promo discount). Both field styles are accepted: `userId`/`checkIn`/`checkOut` and `username`/`checkInDate`/`checkOutDate`.

```json
POST /api/bookings   (Authorization: Bearer <token>)
{ "username": "satya", "roomId": 1, "promoCode": "STARLIGHT15" }
```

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

Each service can also be tested on its own with `mvnw test` (Mockito unit tests, `@SpringBootTest` + `MockMvc` integration tests, and JSON error-contract tests).

| Service | Tests passing |
| --- | --- |
| Gateway | 16 |
| User Service | 16 |
| Room Service | 22 |
| Booking Service | 16 |
| **Total** | **70** |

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
Provisions an Azure Resource Group, VNet, Subnet, NSG (`80`, `8765`, `8761`, `22`), Public IP + DNS, and Ubuntu VM (default region `indiasouthcentral`) that configures 2 GB swap, installs Docker, and runs `docker compose up -d --build`:
```bash
az login
cd terraform-azure
terraform init
terraform apply -auto-approve -var="vm_size=Standard_B2ms"
terraform output        # prints frontend_url, swagger_ui_url, eureka_dashboard_url
```
> Azure for Students allows only 3 Public IPs per region and restricts regions by policy. Pick an allowed region with free quota using `-var="location=<region>"`.

**Redeploy after a code change** (no need to recreate the VM):
```bash
az vm run-command invoke -g starlight-soa-rg -n starlight-soa-vm --command-id RunShellScript \
  --scripts "cd /opt/starlight && git pull && docker compose up -d --build"
```

**Tear down** (stops credit usage):
```bash
terraform destroy -auto-approve      # or: az group delete -n starlight-soa-rg --yes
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


---

## 👥 Team Contributions (PS04-S-03-02)

> Fill in each member's name and what they built (used for the individual viva).

| Member | Roll No. | Contribution |
| --- | --- | --- |
| | | |
| | | |
| | | |
