# Tomato Live

**Project goal for `tomato-live-backend`**

Real-time food delivery backend with intelligent rider dispatch, live tracking, dynamic ETA, secure payments and AI-powered customer support using Spring Boot, PostgreSQL, Redis, RabbitMQ and LangChain4j.

## Current milestone

Day 2 of the India AI Open Round 2 backend adds orders (M2) and signed payment webhooks (M6). Registration, login, JWTs and evaluation actors still work. Dispatch, rider tracking and AI support remain outside this milestone.

## Run with Docker Compose

Use Docker Desktop or Docker Engine with Compose v2 or later. For a fresh local setup, copy `.env.example` to `.env` and fill all five blank values with **different** random secrets. For example, run `openssl rand -base64 32` once per value. Keep the file private. The following PowerShell alternative creates the file without printing any secrets and preserves an existing file.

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

For an isolated competition instance, inject the organizer-provided value through `PAYMENT_WEBHOOK_SECRET` and set `ENABLE_EVAL_HOOKS=true` **before starting**. Anyone who can reach the enabled hook can create test accounts. Keep it disabled elsewhere. Change `APP_PORT`, `POSTGRES_PORT`, `REDIS_PORT` or `RABBITMQ_PORT` if a host port is occupied.

```sh
docker compose config --quiet
docker compose up --build -d --wait
docker compose ps
```

Open [Swagger UI](http://localhost:8080/docs) or [OpenAPI JSON](http://localhost:8080/v3/api-docs). Use the port in `APP_PORT` if you changed it. Run `docker compose down` to stop the services and keep the PostgreSQL volume. PostgreSQL initializes its credentials when the volume is created.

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
| `POST /api/orders/{id}/status` | 200 with updated order and history | Named restaurant, or ordering customer for cancellation |
| `POST /api/payments/webhook` | 200 with the order ID and `paid: true` | Provider signature in `X-Signature` |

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

Send the token for each role to `/api/auth/me` to verify its identity. Each call creates fresh accounts with no password. Riders start online at the supplied coordinates. Counts must be nonnegative integers and capacity must be a positive integer. The hook is absent from Swagger and returns 404 when disabled. Disabling creation leaves issued tokens valid until expiry.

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
curl -H "Authorization: Bearer $CUSTOMER_TOKEN" "http://localhost:8080/api/restaurants"
curl -H "Authorization: Bearer $CUSTOMER_TOKEN" "http://localhost:8080/api/restaurants/search?name=Paradise"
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
| READY | PICKED_UP | None |
| PICKED_UP | DELIVERED | None |
| DELIVERED or CANCELLED | None | None |

The [challenge copy](https://github.com/user-no-18/Tomato-Live/blob/5cb716ac14643756bde3e85a29d89e56d2b79e32/Problem-statement.txt#L10-L25) leaves cancellation timing and actor permissions open. The table follows this project's existing order draft. Cancellation preserves any payment record. There is no automatic refund or rider assignment. An illegal step returns 409, an unrelated account gets 403 and a missing order returns 404.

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
python scripts/sign_webhook.py $orderId 150.00 --event-id evt_42 --send
```

The script reads only `TOMATO_LOCAL_TEST_SECRET` for signing. It posts to `127.0.0.1` on port 8080. Use `--port` for another local port. Repeating that command returns 409. Omit `--event-id` for a new random event ID. Omit `--send` to print the header and body for inspection. Treat the signed request as sensitive while it is valid.

## Build and test locally

Install a JDK 21 and set `JAVA_HOME`. The wrapper downloads Maven. Use `.\mvnw.cmd` on Windows or `./mvnw` on Linux and macOS.

```powershell
.\mvnw.cmd clean verify
```

Tests generate independent JWT and webhook keys and use isolated H2 databases in PostgreSQL mode by default. They apply Flyway migrations and exercise Spring Security with MockMvc. Day 1 tests roll back. Checkout tests commit independent requests and clean up their own rows, including the 50-request races. Tests do not require Docker or a local `.env`. For a PostgreSQL run, set `TEST_DATABASE_URL` to a JDBC URL for an **empty test database** and supply `TEST_DATABASE_USER` and `TEST_DATABASE_PASSWORD` through the environment. Run the same command again. Flyway's schema changes persist in that database.

The executable is `target/tomato-live.jar`. For a local JVM, run `docker compose up -d --wait postgres redis rabbitmq`, export the variables from your private configuration into your shell and run `java -jar target/tomato-live.jar`. Compose reads `.env` automatically. A direct Java process uses shell variables and Spring Boot's `SERVER_PORT` for the HTTP port.

## Interview questions

**What if the customer taps Place Order twice?** Both requests use the same customer ID and key. The database allows only one order for that pair. The other request gets the existing order, even if it reaches a different server.

**Why keep a fingerprint as well as a key?** The key identifies a retry. The fingerprint checks that the customer still wants the same order. Using the old key for a changed basket returns 409.

**Why sign the raw body?** Two JSON messages can mean the same thing and have different bytes. The provider signed those exact bytes. Changing even a space changes the signature.

**Can someone send the same valid payment again?** The clock check rejects old messages. The unique event ID catches recent repeats. A second ID cannot pay an already paid order either.

**What if payment and acceptance happen together?** Both operations lock the same order row. If acceptance gets there first it sees no payment and returns 409. The restaurant can retry after payment commits.

**Why use a transaction for status changes?** The order and its history must agree. If writing the history fails, the change to the order rolls back too.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the class guide and [PROGRESS.md](PROGRESS.md) for verification notes.
