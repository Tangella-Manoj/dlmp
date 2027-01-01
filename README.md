# DLMP v2.0 — Distributed Loan Management Platform

> **Enterprise-grade microservices architecture** for financial loan workflows.  
> 6 independent Spring Boot 3.3 services, event-driven via Redis Streams, with SAGA orchestration, CQRS, and Transactional Outbox pattern.

---

## Architecture

```
┌──────────────────────────────────────────────────────────────┐
│                      API Gateway :8080                       │
│         JWT Auth · Circuit Breaker · Trace Injection         │
└──────┬──────┬──────┬──────┬──────┬──────────────────────────┘
       │      │      │      │      │
  User  Loan  Pay   Notif  Report
  :8081 :8082 :8083 :8084  :8085
       │      │      │      │
       └──────┴──────┴──────┴──────►  Redis Streams (3 keys)
                                        dlmp.loan.events
                                        dlmp.payment.events
                                        dlmp.user.events
```

**Design Patterns Implemented:**
- **SAGA Orchestration** — `LoanDisbursementSaga` (5-step with compensation)
- **Transactional Outbox** — atomic DB write + Redis Stream publish, relay with dead-letter
- **CQRS** — command side (MySQL/TiDB) + query side (read models via stream materialization)
- **Idempotency Key** — Redis-backed deduplication in payment-service
- **Optimistic Locking** — `@Version` on Loan aggregate root
- **Circuit Breaker** — Resilience4j protecting user-service calls from loan-service
- **Double-Entry Ledger** — every payment produces balanced DEBIT/CREDIT entries
- **Database-per-Service** — 5 isolated schemas (shared TiDB database in cloud)

---

## Services

| Service | Port | Database | Description |
|---------|------|----------|-------------|
| `api-gateway` | 8080 | — | JWT validation, routing, rate-limiting |
| `user-service` | 8081 | `dlmp_users` | Registration, login, refresh token rotation |
| `loan-service` | 8082 | `dlmp_loans` | Loan lifecycle, EMI calculation, credit scoring |
| `payment-service` | 8083 | `dlmp_payments` | Payments with idempotency + ledger |
| `notification-service` | 8084 | `dlmp_notifications` | Event-driven emails + in-app notifications |
| `report-service` | 8085 | `dlmp_reports` | CQRS materialized views, portfolio analytics |

---

## Quick Start

### Prerequisites
- Docker & Docker Compose
- Java 21, Maven 3.9+

### 1. Configure secrets
No credentials are stored in this repository. Copy the template and fill in your own values
(`.env` is gitignored — never commit it):
```bash
cp .env.example .env
make gen-secrets   # prints random values for JWT_SECRET, MYSQL_ROOT_PASSWORD, MYSQL_PASSWORD, ...
# paste them into .env (also set INTERNAL_API_KEY, e.g. `openssl rand -hex 32`)
```
`docker-compose.yml` and `scripts/start-services.sh` read `MYSQL_ROOT_PASSWORD`, `MYSQL_PASSWORD`,
`JWT_SECRET`, `INTERNAL_API_KEY` and `GRAFANA_ADMIN_PASSWORD` from `.env`; compose refuses to start
if one is missing.

### 2. Start infrastructure
```bash
make infra
```

### 3. Start all services
```bash
make up
```

### 4. Verify health
```bash
make status
```

### 5. Open URLs
```bash
make urls
```

**Key endpoints:**
- API Gateway:      http://localhost:8090
- Zipkin Tracing:   http://localhost:9411
- MailHog UI:       http://localhost:8025
- Swagger (User):   http://localhost:8081/swagger-ui.html
- Swagger (Loan):   http://localhost:8082/swagger-ui.html
- Swagger (Payment):http://localhost:8083/swagger-ui.html

### 6. With Monitoring
```bash
make monitoring
# Prometheus: http://localhost:9090
# Grafana:    http://localhost:3000 (user: admin, password: GRAFANA_ADMIN_PASSWORD from your .env)
```

---

## Authentication Flow

```
POST /api/v1/auth/register   → returns accessToken + refreshToken
POST /api/v1/auth/login      → returns accessToken + refreshToken
POST /api/v1/auth/refresh    → X-Refresh-Token header → new tokens (rotation)
POST /api/v1/auth/logout     → Bearer token required → revokes all refresh tokens
```

Include `Authorization: Bearer <accessToken>` on all protected requests.

---

## Loan Lifecycle

```
DRAFT → PENDING_REVIEW → [UNDER_REVIEW] → APPROVED → ACTIVE → CLOSED
                                        ↘ REJECTED
                                                        ↘ DEFAULTED / NPA
```

1. **Apply** `POST /api/v1/loans/apply` — credit score calculated, EMI quoted
2. **Approve** `PUT /api/v1/loans/{id}/approve` — requires ROLE_LOAN_OFFICER / ROLE_ADMIN
3. **Disburse** `PUT /api/v1/loans/{id}/disburse` — requires officer/admin; generates EMI schedule
4. **Pay EMI** `POST /api/v1/payments/initiate` — with idempotency key
5. **Auto-close** — payment events flow back via Redis Streams; the loan closes itself when fully repaid

**Notifications:** `GET /api/v1/notifications/my`, `GET /api/v1/notifications/unread-count`,
`PUT /api/v1/notifications/{id}/read`, `PUT /api/v1/notifications/read-all`

---

## Payment Idempotency

```
POST /api/v1/payments/initiate
Headers:
  X-Idempotency-Key: <uuid>    ← prevent duplicate charges on retry
  X-User-Id: <userId>

Response includes: idempotent: true/false
```

---

## Tests

```bash
make build-test           # Build + run all tests
mvn test -pl loan-service # Test single module
```

Redis Stream publisher/consumer tests live in `common` and use Testcontainers when Docker is
available, otherwise a local Redis on `localhost:6379`.

---

## Environment Variables

Non-secret defaults target local development; secrets (marked required) must be supplied via `.env` or the environment — see `.env.example`.

| Variable | Default | Notes |
|----------|---------|-------|
| `JWT_SECRET` | — (required) | identical on ALL services |
| `INTERNAL_API_KEY` | — (required) | user↔loan service auth; set in `.env` |
| `MYSQL_HOST` / `MYSQL_PORT` / `MYSQL_DB` | `localhost` / `3306` / per-service | TiDB Cloud Starter in prod (`4000`) |
| `MYSQL_USER` / `MYSQL_PASSWORD` | `dlmp_user` / — (required) | set `MYSQL_PASSWORD` in `.env` |
| `MYSQL_SSL` | `false` | **must be `true` for TiDB Cloud** (TLS required) |
| `REDIS_HOST` / `REDIS_PASSWORD` | `localhost` / empty | Upstash + `REDIS_SSL_ENABLED=true` in prod |
| `REDIS_SSL_ENABLED` | `false` | **must be `true` for Upstash** |
| `STREAM_BLOCK_MS` | `120000` | optional; blocking `XREADGROUP` timeout |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` | unset | bootstrap ROLE_ADMIN on startup (optional) |
| `MAIL_ENABLED` / `MAIL_*` | `false` | SMTP email sends (optional) |

Kafka variables (`KAFKA_*`, `AIVEN_CA_CERT`) are no longer used.

**Cloud deployment:**

```bash
# one-time: paste TiDB connection values + Upstash/Render tokens into .deploy-secrets
make deploy        # syncs env → deploys → verifies live
make deploy-smoke  # re-verify the live stack any time
```

See [docs/RENDER_DEPLOYMENT.md](docs/RENDER_DEPLOYMENT.md) for details.

### Redis command budget (Upstash free: 500K commands/month)

Idle consumers use blocking `XREADGROUP` with a 120 s timeout. Three consumer
services (loan, notification, report) issue about **1.5 billed commands/minute**
while idle, plus an `XAUTOCLAIM` sweep every 5 minutes. That is roughly
**120K commands/month** if the Render services stay warm 24/7 — well under the
500K cap, leaving room for cache, OTP, idempotency keys, `XADD`/`XACK`, and
outbox publishes. `PING`/`AUTH`/`HELLO` are not billed by Upstash.

---

## Tech Stack

| Layer | Technology |
|-------|------------|
| Language | Java 21 |
| Framework | Spring Boot 3.3.2 |
| Messaging | Redis Streams (Upstash) |
| Cache | Redis 7.2 |
| Database | MySQL 8.0 locally / TiDB Cloud Starter in prod |
| Migration | Flyway (+ `flyway-database-tidb`) |
| Gateway | Spring Cloud Gateway (reactive) |
| Security | JWT HS512, BCrypt cost 12 |
| Resilience | Resilience4j (CB + Retry) |
| Tracing | Micrometer + Zipkin (Brave) |
| Metrics | Prometheus + Grafana |
| Docs | Springdoc OpenAPI 3 |
| Mapping | MapStruct |
| Containerization | Docker + Docker Compose |
| CI/CD | GitHub Actions |
| Security Scan | Trivy |
