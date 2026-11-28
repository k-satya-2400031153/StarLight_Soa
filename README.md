# Starlight Stays — Multi-Property Hospitality Reservation & Management System

**Course:** 24SDCS03A – SOA Programming and Microservices  
**Use Case:** PS004 – Multi-Property Hospitality Reservation & Management System  
**Team:** PS04-S-03-02  

Starlight Stays is a full-stack microservices hospitality booking platform built with **Spring Boot 3.4.1**, **Spring Cloud Netflix Eureka**, **JWT + Role-Based Access Control (RBAC)**, **PostgreSQL**, **Springdoc OpenAPI (Swagger UI)**, and a **React + Vite + Tailwind CSS** frontend.

---

## Architecture & Microservices

| Service | Name in Eureka | Port | Responsibility |
| --- | --- | --- | --- |
| Eureka Server | `EUREKA-SERVER` | `8761` | Service registry and discovery |
| API Gateway | `GATEWAY` | `8765` | Central routing, JWT auth filter, RBAC, CORS, aggregated Swagger UI |
| User Service | `USER-SERVICE` | `8081` | Registration, login, JWT issuance, user profiles |
| Room Service | `ROOM-SERVICE` | `8082` | Property/room catalog, search filters, admin CRUD |
| Booking Service | `BOOKING-SERVICE` | `8083` | Reservations, Eureka-based room enrichment, booking updates & cancellation |
| Frontend App | — | `5173` | React + Vite UI (`Home`, `Search`, `Offers`, `Dashboard`, `Architecture`, `Review2`, `About`) |

---

## Quick URLs (Local)

- **Frontend Application:** `http://localhost:5173`
- **Centralized Swagger UI (Gateway):** `http://localhost:8765/swagger-ui/index.html`
- **Eureka Dashboard:** `http://localhost:8761`
- **Individual OpenAPI Specs:**
  - User Service: `http://localhost:8081/v3/api-docs`
  - Room Service: `http://localhost:8082/v3/api-docs`
  - Booking Service: `http://localhost:8083/v3/api-docs`

---

## API Endpoints (via Gateway `:8765`)

### Public Endpoints
- `POST /api/auth/register` — Register user (`USER` default role)
- `POST /api/auth/login` — Authenticate and receive JWT token
- `GET /api/rooms` — List all rooms
- `GET /api/rooms/search?location=&type=&minPrice=&maxPrice=&guests=` — Filter rooms
- `GET /api/rooms/{id}` — Room details

### Authenticated User Endpoints (`Authorization: Bearer <token>`)
- `GET /api/users/profile` — Logged-in user profile
- `POST /api/bookings` — Create booking (verifies & enriches room data via `ROOM-SERVICE`)
- `GET /api/bookings/user/{userId}` — List user bookings
- `PUT /api/bookings/{id}` — Update booking details/status
- `DELETE /api/bookings/{id}` — Cancel booking

### Admin Endpoints (`Authorization: Bearer <token>` with `ADMIN` role)
- `GET /api/admin/users` — List all registered users
- `GET /api/admin/bookings` — List all bookings
- `POST /api/admin/rooms` — Create room
- `PUT /api/admin/rooms/{id}` — Update room
- `DELETE /api/admin/rooms/{id}` — Delete room
- `GET /api/admin/system-status` — Aggregated Eureka service discovery status

---

## Prerequisites & Running Locally

### Prerequisites
- Java 21+ (tested on JDK 25)
- PostgreSQL running on `localhost:5432` with database `starlight` (`postgres` / `root`)
- Node.js & npm (for `starlight-frontend`)

### Start Everything
```bat
start_all.bat
```
Or run backend and frontend separately:
```bat
cd starlight-backend && build_and_run.bat
cd starlight-frontend && npm install && npm run dev
```

---

## Automated Testing

Run all JUnit 5 unit tests across `userservice`, `roomservice`, `bookingservice`, and `gateway`, plus live API Gateway & RBAC checks:
```powershell
powershell -ExecutionPolicy Bypass -File .\run_review2_tests.ps1
```
Postman collection is also included at `Starlight_SOA_Review2_Postman_Collection.json`.
