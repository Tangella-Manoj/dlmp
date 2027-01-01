# Deploying DLMP to Render

## Automated deployment

`make deploy` reads TiDB Cloud connection values and Upstash/Render tokens from
`.deploy-secrets`, syncs env vars to the six Render services, triggers deploys,
and smoke-tests the live stack.

### One-time setup

| # | Value | Where |
|---|-------|-------|
| 1 | `MYSQL_HOST` / `MYSQL_PORT` / `MYSQL_DB` / `MYSQL_USER` / `MYSQL_PASSWORD` | TiDB Cloud Starter → **Connect** |
| 2 | `UPSTASH_API_KEY` | https://console.upstash.com/account/api → **Create API key** |
| 3 | `RENDER_API_KEY` | https://dashboard.render.com/settings#api-keys → **Create API Key** |

Paste the values into `.deploy-secrets` (gitignored — never committed).

### Prerequisites

- **TiDB Cloud Starter**: one cluster, TLS required. Port is usually `4000`.
  All five services share one database and keep separate Flyway history tables.
- **Upstash Redis**: one free database, TLS enabled. Used for cache, OTP,
  payment idempotency, **and** Redis Streams (`dlmp.loan.events`,
  `dlmp.payment.events`, `dlmp.user.events`). Streams and consumer groups are
  created automatically on first publish/consume.
- **Render**: the GitHub repo connected to your Render account.

### What the owner must set on Render

After this change, each backend service needs the TiDB `MYSQL_*` values
(`MYSQL_SSL=true`) and Upstash `REDIS_*` values (`REDIS_SSL_ENABLED=true`).
**notification-service now also needs Redis** — it consumes streams.

Remove leftover Kafka vars if they are still on the services:
`KAFKA_SERVERS`, `KAFKA_SECURITY_PROTOCOL`, `KAFKA_SASL_MECHANISM`,
`KAFKA_SASL_JAAS`, `AIVEN_CA_CERT`. They are ignored by the new build but
clutter the dashboard.

`JWT_SECRET` must stay identical on every service. `INTERNAL_API_KEY` must
match on user-service and loan-service.

### Deploy

```bash
make deploy-check   # optional: verify tokens / TiDB values (changes nothing)
make deploy         # sync env → deploy → verify
make deploy-smoke   # re-verify the live stack any time
```

This agent change does **not** deploy and does **not** change live Render
settings. After the PR is merged, update the dashboard (or re-run `make deploy`)
with the TiDB credentials.

---

## Free-tier realities

- **Cold starts**: free services sleep after ~15 min idle; first request takes
  ~50 s. The gateway's circuit-breaker time limit is 60 s to tolerate this.
- **Stream consumers sleep too**: unread entries stay in Redis Streams and are
  consumed when the service wakes. Pending (unacked) entries are reclaimed
  with `XAUTOCLAIM`.
- A cron pinger (e.g. the keep-warm GitHub workflow) keeps services warm for
  demos. Idle stream reads use a 120 s `XREADGROUP BLOCK` so a warm stack stays
  inside Upstash's 500K commands/month free tier.

## Troubleshooting

| Symptom | Likely cause |
|---|---|
| TiDB `Communications link failure` / SSL error | `MYSQL_SSL` is not `true`, or host/port/user is wrong |
| Flyway `Unsupported Database: TiDB` | image built without `flyway-database-tidb` — rebuild from this branch |
| Redis `SSLHandshakeException` | `REDIS_SSL_ENABLED` is not `true` |
| Upstash `max requests limit exceeded` | command quota exhausted — check for a tight poll loop or leftover Kafka health checks |
| Health check red but deploy live | free-tier cold start — `make deploy-smoke` after a minute |
| 401 from gateway with valid token | `JWT_SECRET` drift — set the same value on every service |

---

## Manual deployment

1. Create a TiDB Cloud Starter cluster and an Upstash Redis database (TLS on).
2. Generate secrets: `openssl rand -base64 64 | tr -d '\n'` (`JWT_SECRET`),
   `openssl rand -hex 32` (`INTERNAL_API_KEY`).
3. Render → New → Blueprint → this repo (`render.yaml` defines all six services).
4. Fill every `sync: false` env var: `MYSQL_HOST`, `MYSQL_DB`, `MYSQL_USER`,
   `MYSQL_PASSWORD`, `REDIS_PASSWORD`, `JWT_SECRET` (identical everywhere),
   `INTERNAL_API_KEY` (user+loan), `ADMIN_EMAIL`/`ADMIN_PASSWORD` (user-service),
   `MAIL_*` (notification). Set `MYSQL_PORT=4000` and `MYSQL_SSL=true`.
5. Manual Deploy → Deploy latest commit on each service.
6. Verify: `curl https://dlmp-gateway.onrender.com/actuator/health`.
