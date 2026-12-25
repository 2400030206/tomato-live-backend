# Tomato Live

## Render production deployment

### Live deployment

- **Backend:** https://tomato-live-backend-6vbx.onrender.com
- **Swagger UI:** https://tomato-live-backend-6vbx.onrender.com/docs
- **OpenAPI JSON:** https://tomato-live-backend-6vbx.onrender.com/v3/api-docs
- **Health check:** https://tomato-live-backend-6vbx.onrender.com/actuator/health
- **Repository:** https://github.com/2400030206/tomato-live-backend

The public health check and Swagger/OpenAPI endpoints were verified over HTTPS.

The repository includes [render.yaml](render.yaml) for a Docker web service and Render PostgreSQL. The backend activates `application-prod.properties` through `SPRING_PROFILES_ACTIVE=prod`. Render provides PostgreSQL host, port, database, user and password blueprint variables. Redis and RabbitMQ are not provisioned by this Blueprint: configure reachable managed Redis and RabbitMQ services and set `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`, `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USER` and `RABBITMQ_PASSWORD` in Render. Set `OPENAI_API_KEY` and `PAYMENT_WEBHOOK_SECRET` manually; never commit either value.

Render's Docker runtime supplies `PORT`. The health check is `GET /actuator/health`. Swagger is `/docs` and OpenAPI is `/v3/api-docs`. Set `CORS_ALLOWED_ORIGINS` to the exact frontend HTTPS origin(s), comma-separated, rather than `*` for credentialed browser clients.

Free Render resources and third-party Redis/RabbitMQ providers may sleep or have limited availability. Verify external credentials and public HTTPS endpoints after provisioning. A public URL is not claimed until HTTP verification succeeds.

**Project goal for `tomato-live-backend`**

Real-time food delivery backend with intelligent rider dispatch, live tracking, dynamic ETA, secure payments and AI-powered customer support using Spring Boot, PostgreSQL, Redis, RabbitMQ and LangChain4j.

## Current milestone

Day 4 adds customer-only live tracking and dynamic ETA (M5), Tomato Support Agent (M7), two-order batching, surge-aware dispatch and Redis rate limits. All run inside the existing Java 21 service. The earlier JWT, restaurant, checkout, payment, location and RabbitMQ dispatch APIs remain available. The hosted model is optional and disabled by default.

## Run with Docker Compose

Use Docker Desktop or Docker Engine with Compose v2 or later. For a fresh local setup, copy `.env.example` to `.env` and fill the five local service and signing secrets (leave `OPENAI_API_KEY` empty for offline mode) with **different** random secrets. For example, run `openssl rand -base64 32` once per value. Keep the file private. The following PowerShell alternative creates the file without printing any secrets and preserves an existing file.

```powershell
if (Test-Path .env) { throw "Keep your existing .env" }
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
Get-Content .env.example | ForEach-Object {
    if ($_ -match '^(POSTGRES_PASSWORD|REDIS_PASSWORD|RABBITMQ_PASSWORD|JWT_SECRET|PAYMENT_WEBHOOK_SECRET)=$') {
        $bytes = New-Object byte[] 32
        $rng.GetBytes($bytes)
        $_ + [Convert]::ToBase64String($bytes)
    } else { $_ }
} | Set-Content -Encoding ascii .env
$rng.Dispose()
```

**Upgrading from Day 1** — keep your existing database and service credentials. Add `PAYMENT_WEBHOOK_SECRET` to your private configuration or set it in the shell before starting Compose. If it is empty, the app starts and the webhook returns 503. The service uses the literal UTF-8 value. Keep it separate from the JWT key. Flyway applies V2 automatically on startup.

**Existing Day 2 or early Day 3 PostgreSQL databases** — before the first upgrade, back up the database and stop the old app. The original V2 and V3 scripts have different Flyway checksums. The [one-time compatibility script](scripts/align_day3_migrations.sql) updates only the two known original history entries. It does not rerun either migration. New databases skip this step.

```powershell
docker compose stop app
docker compose up -d --wait postgres
Get-Content -Raw scripts/align_day3_migrations.sql | docker compose exec -T postgres sh -c 'psql -v ON_ERROR_STOP=1 -U $POSTGRES_USER -d $POSTGRES_DB'
```

V2 now uses `VARCHAR(64)` for order fingerprints. V3 skips writing rider rows already offline with no coordinates. V5 converts existing columns and enforces exactly 64 characters on all databases. V6 adds nullable delivery coordinates, timing evidence and batch history. Flyway still checks all migrations at startup. Investigate any other checksum mismatch before continuing.

When upgrading from Day 2, Flyway applies V3 and the PostgreSQL V4 index automatically. Existing READY orders enter the outbox. Old positions have no reliable heartbeat time, so those riders must send a new location. Compose now keeps RabbitMQ data in `rabbitdata`. Keep the existing service credentials when reusing volumes.

For an isolated competition instance, inject the organizer-provided value through `PAYMENT_WEBHOOK_SECRET` and set `ENABLE_EVAL_HOOKS=true` **before starting**. Anyone who can reach the enabled hook can create test accounts. Keep it disabled elsewhere. Change `APP_PORT`, `POSTGRES_PORT`, `REDIS_PORT` or `RABBITMQ_PORT` if a host port is occupied.

```sh
docker compose config --quiet
docker compose up --build -d --wait
docker compose ps
```

Open [Swagger UI](http://localhost:18080/docs) or [OpenAPI JSON](http://localhost:18080/v3/api-docs). Use the port in `APP_PORT` if you changed it. Run `docker compose down` to stop the services and keep the PostgreSQL volume. PostgreSQL initializes its credentials when the volume is created.

## Use the APIs

| Method and path | Successful result | Access |
| --- | --- | --- |
| `POST /api/auth/register` | 201 with `id`, `role`, `token` | Public for CUSTOMER, RESTAURANT and RIDER |
| `POST /api/auth/login` | 200 with a new token, account ID and role | Public |
| `GET /api/auth/me` | 200 with the authenticated ID and role | Bearer JWT for any of the four roles |
| `POST /api/eval/actors` | 200 with three arrays | Public only when the evaluation switch is enabled |
| `GET /api/restaurants` | 200 with an alphabetical array of restaurant IDs and names | Customer JWT |
| `GET /api/restaurants/search?name=Paradise` | 200 with all matching restaurants or `[]` | Customer JWT |
| `POST /api/orders` | 201 on creation, 200 on a matching retry | Customer JWT and `Idempotency-Key` |
| `GET /api/orders/{id}` | 200 with order, payment flag and history | Ordering customer or named restaurant |
| `POST /api/orders/{id}/status` | 200 with updated order and history | Named restaurant, assigned rider for pickup and delivery, or ordering customer for cancellation |
| `POST /api/payments/webhook` | 200 with the order ID and `paid: true` | Provider signature in `X-Signature` |
| `POST /api/riders/{id}/location` | 200 with `last_seen_at` | This rider's JWT |
| `GET /api/riders/{id}/offers` | 200 with `{"offers":[]}` or pending offers | This rider's JWT |
| `POST /api/riders/{id}/offers/{offerId}/accept` | 200 with `offer_id` and `order_id` | The offered rider's JWT |

1. In Swagger, open register and send a `name`, `email`, `password` and uppercase `role`. Use a fresh password of at least 8 characters and at most 72 UTF-8 bytes.
2. Send just `email` and `password` to login. Each successful call issues a new JWT. The default lifetime is one hour, configured by `JWT_TTL` in ISO 8601 duration format.
3. Copy just the token into **Authorize** in Swagger and call `GET /api/auth/me`. Outside Swagger send `Authorization: Bearer <token>`. Keep tokens private.
4. Try a duplicate email (409), invalid fields (400), an incorrect login (401) and public ADMIN registration (403). Errors use HTTP problem details. No initial admin credentials are shipped.

### Evaluation example

The request and response fields match a [public copy of the Round 2 problem statement](https://github.com/user-no-18/Tomato-Live/blob/5cb716ac14643756bde3e85a29d89e56d2b79e32/Problem-statement.txt#L10-L12). That copy does not specify the success status or batch limits. This implementation returns HTTP 200 and allows up to 1,000 actors per group.

```json
{
  "riders": 2,
  "restaurants": 1,
  "customers": 1,
  "near": {"lat": 17.385, "lng": 78.4867},
  "rider_capacity": 2
}
```

The response contains one entry per requested actor. The values below show the shape only.

```json
{
  "riders": [
    {"id": "<uuid>", "token": "<jwt>", "capacity": 2},
    {"id": "<uuid>", "token": "<jwt>", "capacity": 2}
  ],
  "restaurants": [{"id": "<uuid>", "token": "<jwt>"}],
  "customers": [{"id": "<uuid>", "token": "<jwt>"}]
}
```

Send the token for each role to `/api/auth/me` to verify its identity. Each call creates fresh accounts with no password. Riders start online at the supplied coordinates. Counts must be nonnegative integers and capacity must be a positive integer. When `ENABLE_EVAL_HOOKS=true`, the hook is published in Swagger; when disabled, it returns 404 and is absent from OpenAPI. Disabling creation leaves issued tokens valid until expiry.

### Restaurant discovery

1. Register or log in as a customer and paste the JWT into **Authorize** in Swagger.
2. Open **restaurant-controller**. **GET /api/restaurants** shows **No parameters** and lists all restaurants. For a filtered list, open **GET /api/restaurants/search**.
3. Click **Try it out**. Search requires a nonblank `name`, such as `Paradise` or `radis`. Click **Execute**.
4. Copy the selected `id` into `restaurant_id` in **POST /api/orders**. Keep the customer token and supply a fresh `Idempotency-Key` for each new order.

| Request | Result |
| --- | --- |
| `GET /api/restaurants` | All restaurant accounts |
| `GET /api/restaurants/search?name=paradise` | Names containing “paradise”, including “Paradise Biryani” |
| `GET /api/restaurants/search?name=%20RaDiS%20` | Names containing “radis” after trimming the spaces |
| `GET /api/restaurants/search` | 400 because the required `name` parameter is missing |
| `GET /api/restaurants/search?name=` | 400 for an empty or whitespace-only name |

Results are alphabetical, ignoring case. Ties are sorted by UUID. Each result contains only the restaurant's `id` and `name`. For example, a search for `paradise` might return the following array.

```json
[
  {"id": "a01f4c82-7208-432c-950e-32f5604d3c90", "name": "Paradise Biryani"}
]
```

Restaurants can share a name, so use `id` as the unique key in a frontend. No matches return HTTP 200 with `[]`. Both routes return 401 for a missing or invalid token and 403 for a valid token with any role other than CUSTOMER.

For a command-line search, set `CUSTOMER_TOKEN` to the JWT in your shell and use your configured app port.

```sh
curl -H "Authorization: Bearer $CUSTOMER_TOKEN" "http://localhost:18080/api/restaurants"
curl -H "Authorization: Bearer $CUSTOMER_TOKEN" "http://localhost:18080/api/restaurants/search?name=Paradise"
```

In PowerShell, with `CUSTOMER_TOKEN` set and Compose running, these commands use the published app port.

```powershell
$port = (docker compose port app 8080).Split(':')[-1]
$url = "http://localhost:$port/api/restaurants"
$headers = @{ Authorization = "Bearer $env:CUSTOMER_TOKEN" }
Invoke-RestMethod -Uri $url -Headers $headers
Invoke-RestMethod -Uri "$url/search?name=Paradise" -Headers $headers
```

### Place, pay and advance an order

1. Register a customer and a restaurant, or create both with the evaluation hook. In Swagger authorize with the customer token. Send `POST /api/orders` with an `Idempotency-Key` such as `checkout-42`. Replace the example UUID with the restaurant's account ID.

```json
{
  "restaurant_id": "a01f4c82-7208-432c-950e-32f5604d3c90",
  "items": [{"name": "Dosa", "quantity": 2, "unit_price": 75.00}],
  "delivery_address": "Gate 2"
}
```

2. Save the returned `id`. The initial `status` is `PLACED`, `total` is 150.00 and `paid` is false. Retry the same payload and key to see the same ID. A different address or different items with that key return 409. Pick a fresh key for each new order. Keys are scoped to a customer and allow 1–128 visible ASCII characters excluding commas.
3. Switch to the restaurant token. Send `{"status":"ACCEPTED"}` to `POST /api/orders/{id}/status`. Expect 409 until the signed payment succeeds. Use the local signer below to record payment.
4. Repeat the status request and expect 200. Send each remaining status in sequence. Use `GET /api/orders/{id}` with either owner's token to see the current state, payment flag and history, including who made each change and when.

The service accepts 1–100 item lines with quantities of 1–1,000. It adds up the line prices. You can supply just a positive `total` and `restaurant_id` for the mock checkout. If both items and total are present they must agree. Amounts allow up to 12 whole digits and 2 decimal places. This demo accepts client prices and has no menu price authority.

| Current state | Named restaurant can request | Ordering customer can request |
| --- | --- | --- |
| PLACED | ACCEPTED after payment, or CANCELLED | CANCELLED |
| ACCEPTED | READY or CANCELLED | CANCELLED |
| READY | PICKED_UP or batch cancellation | Batch cancellation only |
| PICKED_UP | DELIVERED | None |
| DELIVERED or CANCELLED | None | None |

The assigned rider can also submit PICKED_UP and DELIVERED. An uncollected READY order in a confirmed pair can be cancelled by either owner. That releases one slot and preserves the other order. Ordinary orders keep their earlier cutoff.

The [challenge copy](https://github.com/user-no-18/Tomato-Live/blob/5cb716ac14643756bde3e85a29d89e56d2b79e32/Problem-statement.txt#L10-L25) leaves cancellation timing and actor permissions open. Cancellation preserves any payment record. There is no automatic refund. An illegal step returns 409, an unrelated account gets 403 and a missing order returns 404.

### Try dispatch with two riders

1. Register a restaurant with an optional `"pickup":{"lat":17.385,"lng":78.4867}` field or use the evaluation example above. Evaluation restaurants use `near`. Existing restaurants and new registrations without a pickup use `DEFAULT_PICKUP_LAT` and `DEFAULT_PICKUP_LNG` (17.385, 78.4867 by default).
2. Use each rider's own JWT and UUID. Send a fresh GPS fix to `POST /api/riders/{id}/location` immediately, then **every 5 seconds**. Try the following point for the first rider and latitude 17.395 for the second.

```json
{"lat":17.386,"lng":78.4867}
```

The JSON fields also accept `latitude` and `longitude`. Latitude must be within ±85.05112878 for Redis GEO, and longitude within ±180. Missing or invalid coordinates return 400. A public rider starts offline with capacity one. At 60 seconds without a report the rider becomes ineligible even if cleanup has yet to run.

The [browser helper](scripts/rider_location.mjs) requests a fresh position every five seconds while the rider is on duty. Import it into a same-origin HTTPS or localhost client with location permission. Call `const stop = startRiderLocation(riderId, token)` with the raw token and call `stop()` on logout. GPS failures, permission denial and background throttling can interrupt updates. The backend never refreshes a silent rider's timestamp on its own.

3. Place and pay for the order as above. As the restaurant, send ACCEPTED and then READY. Wait to send PICKED_UP. READY commits the status, history and outbox row together. The HTTP handler returns without searching Redis or waiting for RabbitMQ.
4. As the closer rider, poll `GET /api/riders/{id}/offers`. The offer ID is numeric. The order ID is the same UUID returned at checkout.

```json
{
  "offers": [
    {"offer_id": 1, "order_id": "7fa8381b-bdea-4c10-8858-4fc00d07b4fe"}
  ]
}
```

5. Send `POST /api/riders/{id}/offers/1/accept` with the actual offer ID and no body. The **30 seconds start when the worker creates the offer**. Polling does not reset the timer. An expired, already handled or offline acceptance returns 409. Another rider's path returns 403 and an unknown offer on your own path returns 404.
6. To try reassignment, let the first offer expire instead. The second rider should see a new ID. Each rider gets at most one attempt per order. With no untried eligible rider, the order stays READY and the worker retries after 0.75–2 seconds depending on demand.
7. As the restaurant, advance to PICKED_UP and DELIVERED. An accepted offer occupies one slot until delivery or valid batch cancellation. For compatibility the restaurant can still record a manual pickup without an assignment. That closes any pending offer and stops dispatch.

See the [sequence diagrams, lock order and recovery guide](ARCHITECTURE.md#rider-location-and-dispatch) for the database guarantees and failure cases.

### Track a delivery

Use [Swagger](http://localhost:18080/docs) to authorize as CUSTOMER. Create an order using the earlier checkout instructions. The optional `delivery_location` uses the same validators as rider coordinates. Replace the sample restaurant UUID with a restaurant that has a known pickup.

```json
{
  "restaurant_id": "a01f4c82-7208-432c-950e-32f5604d3c90",
  "total": 150,
  "delivery_location": {"lat": 17.405, "lng": 78.4867}
}
```

1. In **tracking-controller**, execute `GET /api/orders/{id}/tracking` with the returned order UUID. Before payment, expect PLACED, `paid=false`, `eta_minutes=null` and `eta_basis=PAYMENT_PENDING`.
2. Leave the customer stream open in another terminal. Use the same checkout ID and customer token in the shell variables below. Browser Swagger UI may buffer a streaming response.
3. Pay, advance to READY, accept as the rider and send more GPS fixes as above. Watch assignment, location and ETA change. After 60 seconds of silence, the location disappears and the ETA becomes unavailable. Delivery sends a terminal event with zero remaining minutes. A valid cancellation sends its own terminal event.
4. Reconnect to receive the latest state. A missing or invalid token gives 401. A different customer's token or another role gives 403. An unknown order gives 404.

**Windows PowerShell**

```powershell
$base = "http://localhost:18080"
$orderId = Read-Host "Order UUID"
$headers = @{Authorization = "Bearer $env:CUSTOMER_TOKEN"}
Invoke-RestMethod -Headers $headers -Uri "$base/api/orders/$orderId/tracking"
curl.exe -N -H "Accept: text/event-stream" -H "Authorization: Bearer $env:CUSTOMER_TOKEN" "$base/api/orders/$orderId/track"
```

**curl in a POSIX shell**

```sh
curl -N -H "Authorization: Bearer $CUSTOMER_TOKEN" -H "Accept: text/event-stream" \
  "http://localhost:18080/api/orders/$ORDER_ID/track"
```

An abbreviated SSE frame for an unpaid order looks like this.

```text
id:eb1f28bf-83a0-4f50-93d3-2272714fc74c
event:ORDER_SNAPSHOT
data:{"order_id":"7fa8381b-bdea-4c10-8858-4fc00d07b4fe","status":"PLACED","paid":false,"eta_minutes":null,"eta_basis":"PAYMENT_PENDING","location_stale":false}

```

Frames also carry a timestamp, delay evidence and, when available, the assigned rider's last fresh fix and remaining road distance. Heartbeats refresh state every 15 seconds. Streams time out after 1,800 seconds by default. Reopen with a valid JWT. A textual address is never converted into coordinates. A `PARTIAL_` estimate omits travel to the pickup while the rider is unknown.

### Ask Tomato Support Agent

With the customer JWT, choose **support-controller** and `POST /api/support/ask`.

```json
{"order_id":"7fa8381b-bdea-4c10-8858-4fc00d07b4fe","question":"Has my payment succeeded?"}
```

An unpaid example with the hosted model disabled returns the following.

```json
{
  "order_id":"7fa8381b-bdea-4c10-8858-4fc00d07b4fe",
  "question":"Has my payment succeeded?",
  "answer":"No payment has been verified.",
  "status":"PLACED",
  "eta_minutes":null,
  "delay_reason":"PAYMENT_PENDING",
  "response_source":"GROUNDED_FALLBACK"
}
```

When enabled, [GPT-4.1 mini](https://developers.openai.com/api/docs/models/gpt-4.1-mini) can request `getPaymentStatus()`. LangChain4j executes it against the authorized order and returns `{"verified":false}` for this example. Java validates the tool selection, renders the answer and labels a successful exchange `AI_TOOL_CALL`. Try “Why is my order late?” for `getDelayReason()`, “When will it arrive?” for `getEstimatedDeliveryTime()`, or “Show my order timeline” for `getOrderTimeline()`. Status, rider freshness and assignment have dedicated tools too.

**Hosted setup**

1. Leave `AI_ENABLED=false` for local development. For hosted support set `AI_ENABLED=true`, provide `OPENAI_API_KEY` privately and select a tool-capable `OPENAI_MODEL` (default `gpt-4.1-mini`). Use a secret store for deployment. The service needs outbound HTTPS access to OpenAI. No local inference server is required.
2. Run `docker compose config --quiet` and `docker compose up -d --build --wait app`. Check `ai_configured` under the ADMIN tracking statistics. This indicates configuration only.
3. To opt into a real provider request, set the key in the Maven process environment and run `.\mvnw.cmd "-Dtest=OpenAiSmokeIT" test` in PowerShell. This test can consume paid quota. It requires an actual payment-tool invocation and a verified answer. The ordinary test suite uses controlled doubles.
4. Empty credentials, slow service, quota errors, overload, unapproved arguments, missing calls or invalid replies produce `GROUNDED_FALLBACK`. Both paths require the same order owner and a question of 1–500 characters. Replies use English. Limited Telugu keywords are recognized by the fallback.

### Dispatch and operations

- **Batching** starts with normal nearest-rider dispatch. For a capacity-two rider at (17.385, 78.4867), try two paid READY orders from that pickup to latitudes 17.405 and 17.415 at the same longitude. Accept both offers. Each customer sees only their own order and ETA. Deliver one to release one slot. Missing route coordinates retain ordinary capacity-based dispatch.
- **Surge** divides unassigned READY orders by free slots on fresh riders. For 40 orders and 25 slots, 1.6 is HIGH. A positive backlog with zero slots is CRITICAL and the ratio is null. Demand adjusts retry timing. Dispatch keeps the radius, capacity and 30-second acceptance window.
- **Limits** use Redis token buckets shared across instances. Login and registration each allow 10 requests per minute per client address, evaluation 60. Per authenticated account, defaults are 300 checkouts, 10 questions, 60 GPS updates and 30 stream opens per minute, with up to five simultaneous streams. The checkout budget accommodates a 300-order burst. HTTP 429 includes `Retry-After` in seconds. A Redis error permits the request and increments an outage counter. Dispatch still requires a successful GEO search.
- **ADMIN** users can open **admin-controller** with a separately provisioned admin JWT. `GET /api/admin/dashboard` summarizes orders, supply and instance counters. The routes `/api/admin/dispatch/stats`, `/api/admin/delays`, `/api/admin/surge` and `/api/admin/tracking/stats` give dispatch timing, classified delays, demand and local counters respectively. Public registration cannot grant ADMIN.

| Configuration in [.env.example](.env.example) | Defaults and meaning |
| --- | --- |
| `APP_PORT`, `POSTGRES_PORT`, `REDIS_PORT`, `RABBITMQ_PORT` | 18080, 15432, 6379, 5672 on the host |
| `AI_TIMEOUT_SECONDS`, `AI_MAX_TOOL_CALLS`, `AI_MAX_OUTPUT_TOKENS` | 15 seconds overall, 5 tools, 300 tokens per model response |
| `SSE_HEARTBEAT_SECONDS`, `SSE_TIMEOUT_SECONDS` | 15 and 1800 seconds |
| `ETA_*` | 25 km/h, road factor 1.3, 15 minutes prep, 2 pickup, 1 delivery, 10-minute pickup deadline |
| `BATCHING_ENABLED`, `BATCH_MAX_*` | Enabled, two orders, pickups within 1.5 km, drops within 3 km, up to 2 km and 8 minutes extra |
| `SURGE_ENABLED`, `SURGE_HIGH_THRESHOLD`, `SURGE_CRITICAL_THRESHOLD` | Enabled, HIGH at 1.0 and CRITICAL at 2.0 |
| `DISPATCH_RADIUS_KM` | 20100 for legacy coverage. Set a city-specific service radius for deployment |
| `RATE_LIMIT_ENABLED`, `RATE_LIMIT_*` | Enabled, per-route budgets and connection cap as above |

**Operational limits** include estimated travel without live road or traffic data, best-effort Redis notifications, in-process SSE queues and metrics, and no historical SSE replay. A reconnect reads current PostgreSQL state. Test at expected peak load before promising a throughput or latency target. See [architecture](ARCHITECTURE.md) for recovery and scaling.

### Payment webhook

Send `POST /api/payments/webhook` with `Content-Type: application/json`. No JWT is required. Use a unique event ID of 1–128 visible ASCII characters. Use the order's exact total in the same units.

```json
{"id":"evt_42","type":"payment.succeeded","data":{"order_id":"7fa8381b-bdea-4c10-8858-4fc00d07b4fe","amount":150.00}}
```

The header format is `X-Signature: t=<Unix seconds>,v1=<hex digest>`. Compute HMAC-SHA256 with the shared secret over the ASCII timestamp, a single period, then the **exact request bytes**, including any whitespace. Send those same bytes. Reformatting the JSON invalidates the signature. Use a clock within 300 seconds of the server.

| Result | HTTP status |
| --- | --- |
| First valid payment on a PLACED order | 200, order stays PLACED until the restaurant accepts |
| Invalid signed event or mismatched amount | 400 |
| Missing, forged, malformed or stale signature | 401 |
| Unknown order | 404 |
| Reused event ID, already paid order or closed payment window | 409, no second payment |
| Body over 16 KiB | 413 |
| Missing webhook secret | 503 |

### Sign locally with Python 3

Use a separate local test key. In a **local development** PowerShell session, generate it once, start the app with that value and place the order above. Shell variables override the Compose file's `.env` values for this session. Keep this session separate from deployment.

```powershell
$env:TOMATO_LOCAL_TEST_SECRET = python -c "import secrets; print(secrets.token_hex(32))"
$env:PAYMENT_WEBHOOK_SECRET = $env:TOMATO_LOCAL_TEST_SECRET
docker compose up --build -d --wait
$orderId = Read-Host "Paste the ID of your PLACED order"
python scripts/sign_webhook.py $orderId 150.00 --event-id evt_42 --port 18080 --send
```

The script reads only `TOMATO_LOCAL_TEST_SECRET` for signing. It posts to `127.0.0.1` on port 8080 by default. Use `--port 18080` for the Compose listener. For another port, set `APP_PORT` in the signer's environment to the trusted application port and pass the same value to `--port`. An unapproved CLI port is rejected before connecting. Repeating a successful command returns 409. Omit `--event-id` for a new random event ID. Omit `--send` to print the header and body for inspection. Treat the signed request as sensitive while it is valid.

## Build and test locally

Install a JDK 21, set `JAVA_HOME` and start Docker for the full suite. The wrapper downloads Maven. Use `.\mvnw.cmd` on Windows or `./mvnw` on Linux and macOS.

```powershell
.\mvnw.cmd clean verify
python -B -m unittest discover -s scripts -v
```

Tests generate independent keys and need no local `.env`. `DispatchIntegrationTest` and `LiveTrackingTest` use Testcontainers with PostgreSQL 16, Redis 7 and RabbitMQ 4, and apply the real migrations. The dispatch suite waits through one full 30-second deadline. Run it alone with `.\mvnw.cmd "-Dtest=DispatchIntegrationTest" test`. A deliberately malformed message produces an expected listener warning during the dead-letter test.

The earlier MockMvc tests default to H2 in PostgreSQL mode with workers disabled. To run those against PostgreSQL too, set `TEST_DATABASE_URL` to a JDBC URL for an **empty test database** and supply `TEST_DATABASE_USER` and `TEST_DATABASE_PASSWORD`. Flyway's changes persist there. For a limited regression run without Docker use `.\mvnw.cmd "-Dtest=!DispatchIntegrationTest,!LiveTrackingTest" test`.

The executable is `target/tomato-live.jar`. For a local JVM, run `docker compose up -d --wait postgres redis rabbitmq`, export the variables from your private configuration into your shell and run `java -jar target/tomato-live.jar`. Compose reads `.env` automatically. A direct Java process uses shell variables and Spring Boot's `SERVER_PORT` for the HTTP port.

### Verification on 24 December 2026

| Check | Observed result |
| --- | --- |
| Pre-change PostgreSQL regression suite | 63 Maven tests passed |
| Day 4 `clean verify` with PostgreSQL for the regression suite | 92 passed, zero skipped or failed |
| Day 4 default `clean verify` with H2 for earlier API tests | 92 passed, zero skipped or failed |
| Dispatch and tracking in both builds | PostgreSQL 16, Redis 7 and RabbitMQ 4 Testcontainers, including concurrent requests and a real HTTP SSE connection |
| Python signer | 3 tests passed |
| Two isolated Docker app instances | Cross-instance 429 and tracking passed. A real order went from 17 estimated minutes at pickup to 4 after a GPS fix to 0 at delivery. The stream closed and the rider had zero occupied slots |
| Hosted OpenAI | **UNVERIFIED**. Model access returned 401. The Java tools and local HTTP provider simulation passed. The deployment uses grounded fallback |

The 300-order checkout test verifies the default throttle allows that burst. Sustained city throughput and thousands of streaming clients remain unmeasured.

## Interview questions

**What if the customer taps Place Order twice?** Both requests use the same customer ID and key. The database allows only one order for that pair. The other request gets the existing order, even if it reaches a different server.

**Why keep a fingerprint as well as a key?** The key identifies a retry. The fingerprint checks that the customer still wants the same order. Using the old key for a changed basket returns 409.

**Why sign the raw body?** Two JSON messages can mean the same thing and have different bytes. The provider signed those exact bytes. Changing even a space changes the signature.

**Can someone send the same valid payment again?** The clock check rejects old messages. The unique event ID catches recent repeats. A second ID cannot pay an already paid order either.

**What if payment and acceptance happen together?** Both operations lock the same order row. If acceptance gets there first it sees no payment and returns 409. The restaurant can retry after payment commits.

**Why use a transaction for status changes?** The order and its history must agree. If writing the history fails, the change to the order rolls back too.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the class guide and [PROGRESS.md](PROGRESS.md) for verification notes.
