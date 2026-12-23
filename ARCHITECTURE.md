# Tomato Live architecture

One Java 21 application runs as a Spring Boot service. Maven builds one executable JAR. The code is grouped by feature under `src/main/java/in/tomato/live`.

## Follow a request

1. Spring Security checks the path and bearer role. It rejects an invalid token with 401 and insufficient permissions with 403. The payment provider authenticates with a signed webhook instead.
2. Spring MVC reads JSON and runs Jakarta Bean Validation. The webhook controller first checks the signature against the raw bytes. Invalid input stops before the service writes anything.
3. A controller calls a service. Accounts and evaluation use Spring Data JPA. Orders and payments use Spring JDBC for explicit inserts and row locks on the same data source. Registration, evaluation creation, order creation, status changes and payment recording each have a transaction boundary.
4. The controller returns just the intended response fields. Password hashes stay inside the application.

## Class guide

| Class or record | Job |
| --- | --- |
| `TomatoLiveApplication` | Starts Spring Boot and discovers the components in the feature packages. |
| `account.Role` | Defines CUSTOMER, RESTAURANT, RIDER and ADMIN. |
| `account.UserAccount` | Holds a UUID, name, role, creation time and optional login credentials. Its factory excludes admins from evaluation. |
| `account.UserAccountRepository` | Saves accounts, finds a login by normalized email and selects restaurant IDs and names from the existing `user_accounts` table. |
| `restaurant.RestaurantController` | Requires a customer JWT. `GET /api/restaurants` takes no parameters. `GET /api/restaurants/search` requires a nonblank `name` and returns 400 for missing or blank input. |
| `restaurant.RestaurantService` | Runs read-only queries for the RESTAURANT role. Search trims the query and matches any part of the name. Matching and sorting ignore case. UUID breaks ties. |
| `restaurant.RestaurantResponse` | Projects only the account UUID and name into each result. The query does not load credentials. |
| `account.RiderProfile` | Stores a rider's capacity, initial location and online flag under the same UUID as the account. Public registrations start offline. |
| `account.RiderProfileRepository` | Saves and looks up rider profiles. |
| `auth.RegisterRequest` | Validates the name, email, password and requested role. |
| `auth.LoginRequest` | Validates the email and password supplied to login. |
| `auth.AuthController` | Receives registration and login requests. Its `Identity` record returns the ID and role from a verified token for `/api/auth/me`. |
| `auth.AuthService` | Blocks public admins, normalizes emails, hashes and checks passwords, creates rider profiles and requests tokens. |
| `auth.AuthResponse` | Returns the ID, role and token after authentication. |
| `security.SecurityConfiguration` | Defines URL permissions, BCrypt hashing, JSON security errors, the Swagger authorization scheme and JWT role mapping. |
| `security.JwtConfiguration` | Loads the environment key and configures signing and verification. Checks issuer, expiry, UUID subject and known role. |
| `security.TokenService` | Signs an HS256 token with the user ID as subject, role, issuer, issue time, expiry and a unique token ID. |
| `evaluation.EvaluationController` | Exposes the actor route when the operator enables the evaluation switch. |
| `evaluation.ActorRequest` | Checks actor counts, capacity and the nested `Location` latitude and longitude. |
| `evaluation.EvaluationService` | Creates the requested accounts and rider profiles, then issues tokens through the same service as login. |
| `evaluation.ActorResponse` | Groups results into three arrays. `Actor` holds an ID and token. `Rider` also includes capacity. |
| `error.GlobalExceptionHandler` | Returns HTTP problem details, per-field validation messages and a generic response for unexpected errors. |
| `error.ProblemDetailDocumentation` | Shows the problem details schema for declared HTTP errors in Swagger. |
| `order.OrderController` | Reads the verified actor, key, order request and status request. Returns 201 and a Location header on first creation. |
| `order.OrderJsonConfiguration` | Rejects duplicate keys, unrecognized properties and trailing JSON for order requests. |
| `order.CreateOrderRequest` | Checks line quantities and prices, calculates totals and normalizes decimals. |
| `order.OrderService` | Checks ownership, fingerprints requests and enforces legal changes and payment before acceptance. |
| `order.OrderStatus` | Defines legal next states, including cancellation. |
| `order.OrderRepository` | Inserts orders, locks rows, writes history and assembles `OrderResponse` with items, payment flag and history. |
| `payment.PaymentController` | Bounds the raw body, requests verification, then parses and validates a `PaymentEvent`. |
| `payment.WebhookVerifier` | Checks the signature format, timestamp and HMAC over the exact request bytes. |
| `payment.PaymentService` | Locks the order and stores a verified success once, only for the exact amount. |
| `rider.RiderController` | Checks the rider UUID against the verified JWT and exposes location, offer listing and acceptance. |
| `rider.RiderLocationService` | Records the last fix in PostgreSQL, expires stale riders and restores the Redis index. |
| `rider.RiderGeoIndex` | Applies committed coordinates to Redis, cleans old markers and runs distance-ordered GEOSEARCH. |
| `dispatch.DispatchOutbox` | Stores the current event for a READY order and leases it for publishing. |
| `dispatch.DispatchMessaging` | Configures durable queues and bindings, publishes with confirms, receives messages and schedules cleanup. |
| `dispatch.DispatchService` | Coordinates the order lock, event consumption, expiry and acceptance transactions. |
| `dispatch.OfferRepository` | Reserves and releases capacity, keeps the deadline and changes the offer into an assignment. |

## Data and service boundaries

Flyway runs `V1__create_accounts_and_riders.sql`. Hibernate validates the result on startup. The database enforces unique normalized emails and checks roles, valid coordinate ranges and positive capacity. An evaluation account has neither email nor password hash. The foreign key from `rider_profiles.id` to `user_accounts.id` permits at most one profile per account.

Flyway also applies `V2__orders_and_payments.sql`. It creates `orders`, `order_items`, `order_status_history` and `payment_events` without altering V1. V3 adds restaurant pickup coordinates, rider freshness and capacity accounting, `dispatch_outbox` and `delivery_offers`. It queues existing READY orders and clears positions with no heartbeat timestamp. V4 adds a PostgreSQL partial unique index for active offers. The H2 regression contexts load only the common migrations.

V5 standardizes the fingerprint column on `VARCHAR(64)` and adds an exact-length constraint. A short value fails instead of receiving space padding. Older PostgreSQL installations need the [one-time V2 and V3 history alignment](README.md#run-with-docker-compose) before this upgrade.

### What happens when a customer retries?

1. The customer ID comes from the JWT. The restaurant ID must identify a restaurant account. The service validates the order, sums item prices with `BigDecimal` and expresses money at two decimal places. PostgreSQL stores `NUMERIC(14,2)`. The mock checkout has no server-side catalogue to verify the customer's prices.
2. The service hashes the normalized request using SHA-256. JSON property order and decimal spelling do not matter. Restaurant, item order, names, quantities, prices, total and address do matter. If the lines are present, an optional matching total is equivalent to the calculated total.
3. The database enforces a unique pair of customer ID and idempotency key. With `INSERT ... ON CONFLICT DO NOTHING`, only the winner inserts lines and the PLACED history row. If any of those writes fails the whole transaction rolls back.
4. A subsequent locked read under [PostgreSQL Read Committed](https://www.postgresql.org/docs/16/transaction-iso.html#XACT-READ-COMMITTED) sees the committed winner. The service returns 409 on a fingerprint mismatch. Matching retries get the current order with HTTP 200. Keys remain reserved for the lifetime of the order.

### Who can change an order?

The service matches both JWT role and UUID to the corresponding owner column. Only the ordering customer and the named restaurant may read an order. The restaurant advances it one step at a time through `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`. Either owner can move PLACED or ACCEPTED to CANCELLED. Both final states reject further changes. Restaurant acceptance and rider acceptance are separate decisions. Rider acceptance leaves the order READY until the restaurant records pickup.

Status updates and payments use `SELECT ... FOR UPDATE` on the same order. A competing operation waits, then evaluates the committed state. A restaurant must see a recorded success before it can accept. The status update and history entry commit together. History rows carry the actor and time, ordered by a database sequence. A unique order and status pair prevents repeated entries. GET uses a read-only, repeatable-read transaction so its separate queries see one consistent snapshot.

### Why are there two replay checks?

The timestamp limits how long a captured request remains valid. A second delivery can still arrive inside that window, so a database constraint also enforces event uniqueness.

1. `POST /api/payments/webhook` accepts up to 16 KiB of JSON. A blank `PAYMENT_WEBHOOK_SECRET` disables processing. The verifier parses one timestamp and one 64-digit hexadecimal signature from `X-Signature` and permits 300 seconds of clock skew in either direction.
2. A fresh JCA `Mac` uses the literal UTF-8 secret and HmacSHA256. It processes the original timestamp text, a period and the body bytes. `MessageDigest.isEqual` compares digests. Only then does Jackson decode the event and reject malformed or ambiguous JSON.
3. For `payment.succeeded`, the service locks the referenced order and checks PLACED and exact amount equality. A single insert records the event ID, order ID, amount, signed time and receipt time. The event ID is the primary key. A separate unique constraint on order ID blocks another success under a different event ID. A duplicate returns 409 without a second effect. Rejected invalid events consume no ID.
4. A success row means the order is paid. No second payment flag needs synchronization. Payment leaves the restaurant's decision pending. If cancellation commits first, later payment fails. If payment commits first, cancellation preserves that record.

## Rider location and dispatch

### Which rider gets the offer?

The rider client sends a new GPS measurement every five seconds. PostgreSQL records the point and server time in one update. After commit, a Lua script applies GEOADD in longitude, latitude order and updates a second sorted set with the same rider's timestamp. Both keys share the Redis hash tag `{riders}`. The script ignores older updates so a delayed recovery scan cannot reverse a rider's movement.

At an age of **60 seconds** the rider is ineligible. Dispatch, the pending list and acceptance enforce this cutoff in SQL. Every second a cleanup job marks stale profiles offline, clears their coordinates and removes old entries from both Redis sets. Redis checks and removes each batch atomically so a new heartbeat can survive a concurrent sweep. The last timestamp remains available for diagnosis. A fresh report brings the rider back online.

The pickup point comes from the restaurant's optional registration field, the evaluation batch's `near`, or the configured default. The existing evaluation API accepts geographic latitudes up to ±90. Its Redis projection clips polar points to ±85.05112878. New GPS requests and restaurant pickup fields validate against the Redis range directly.

GEOSEARCH orders candidates by straight-line distance. There is no delivery radius in this milestone. The worker requests global coverage, then passes the UUIDs to PostgreSQL with their distance ranks. SQL excludes stale, offline, full and previously attempted riders. A locked rider is skipped for this attempt so another worker can make progress. A large fleet would benefit from widening the search in stages to bound the candidate list.

### From READY to an accepted assignment

```mermaid
sequenceDiagram
    participant R as Restaurant
    participant API
    participant DB as PostgreSQL
    participant P as Publisher
    participant Q as RabbitMQ
    participant W as Worker
    participant G as Redis GEO
    participant D as Rider
    R->>API: Set READY
    API->>DB: Lock order, save READY, history and outbox event
    DB-->>API: Commit all three writes
    API-->>R: 200 READY
    Note over P,W: Independent background work after the commit
    P->>DB: Lease due event and release the SQL lock
    P->>Q: Publish persistent event ID
    Q-->>P: Routing result and publisher confirm
    P->>DB: Record confirmation if still outstanding
    Q->>W: Deliver event ID
    W->>DB: Lock order and consume this event once
    W->>G: GEOSEARCH around pickup, ascending
    G-->>W: Rider IDs by distance
    W->>DB: Lock eligible rider, reserve one slot and insert PENDING
    DB-->>W: Commit offer and event removal
    W-->>Q: Acknowledge
    D->>API: GET offers, then POST accept
    API->>DB: Lock order, offer and rider, check time and freshness
    DB-->>API: Change PENDING to ACCEPTED, keep the slot
    API-->>D: 200 with offer ID and order UUID
    R->>API: PICKED_UP, then DELIVERED
    API->>DB: On delivery, close assignment and release one slot
```

The READY transaction makes one durable promise to look for a rider. A crash before commit leaves neither the status nor the promise. After commit, the broker can be down and the promise still exists. A fast worker may finish before the HTTP response reaches the restaurant. The request never invokes that worker.

### Timeout and reassignment

```mermaid
sequenceDiagram
    participant A as First rider
    participant DB as PostgreSQL
    participant S as Expiry job
    participant W as Publisher and queue worker
    participant B as Next rider
    Note over A,DB: expires_at = offered_at + 30 seconds
    S->>DB: Lock a READY order with a due PENDING offer
    S->>DB: Recheck deadline, mark EXPIRED, release slot, enqueue new event
    DB-->>S: Commit together
    A->>DB: Late acceptance through API
    DB-->>A: 409 even if cleanup was delayed
    W->>DB: Consume new event, exclude previous riders
    alt Eligible rider found
        W->>DB: Reserve capacity and create a new 30-second offer
        B->>DB: Poll through API
        DB-->>B: New offer ID, same order UUID
    else No eligible rider
        W->>DB: Save another event due in two seconds
    end
```

The deadline is an absolute PostgreSQL timestamp. A scheduled job polls every 250 ms, processing up to 50 orders in separate transactions per pass. The acceptance window is exactly 30 seconds even if the next poll runs late. Reassignment also takes time for the outbox, broker and worker. Each rider gets one attempt per order. An order can wait for a newly eligible rider after all existing candidates have timed out.

### Lock order and race prevention

All operations that change an existing order or its offers acquire the **order row first** with `FOR UPDATE`. An initial ID lookup takes no lock. Next come the existing outbox or offer row as applicable, then at most one rider. A new offer is inserted only after locking the rider. Heartbeats and stale cleanup touch only riders. The publisher takes only an outbox lease and commits before contacting RabbitMQ. A worker never holds the previous rider while it looks for the next one.

| Competing operations | What decides the outcome |
| --- | --- |
| Two consumers receive one event | After locking the order, only one transaction can delete the matching event ID. The other returns without changing capacity. A rollback restores the event. |
| Two orders need one free slot | A distance-ordered `FOR UPDATE SKIP LOCKED` selects one available rider. A conditional increment and the offer insert share a SQL statement. A database check enforces `0 <= occupied <= capacity`. |
| Two offers target one order | A partial unique index covers PENDING and ACCEPTED together. A separate unique pair prevents a second attempt for the same order and rider. |
| Two accept taps or a timeout | The winner holds the order and offer locks. Acceptance locks the rider too, then samples `clock_timestamp()` once for freshness, deadline and acceptance time. A request queued before expiry can still be late. Only PENDING can transition. The database also checks the exact window and acceptance timestamp. |
| Delivery retries or manual pickup | The status machine and locked offer permit one transition. ACCEPTED becomes DELIVERED with one decrement. Manual pickup withdraws a still-pending offer and frees its slot or discards unconsumed work. A mismatch rolls back the order and history as well. |

`occupied` counts PENDING reservations plus ACCEPTED assignments. Accepting transfers the same slot. A rider with capacity two may hold two offers for different orders. Going offline does not discard a delivery already accepted.

### Failure recovery

| Failure | Recovery |
| --- | --- |
| RabbitMQ unreachable, negative confirm or unroutable publish | The publisher checks mandatory returns and correlated confirms. A failed attempt becomes due again in two seconds. A crash during publish leaves a 30-second lease that expires automatically. |
| Broker loses a confirmed message | The outbox row survives confirmation. If unconsumed when the lease expires, the publisher sends the same ID again. Compose also persists broker state in a named volume. |
| Worker fails before commit | PostgreSQL rolls back consumption and reservations. The listener tries up to three times before rejection to `tomato.dispatch.dead`. Outstanding work remains recoverable through the SQL lease. Inspect the dead-letter queue and fix the cause before replaying valid messages. Malformed messages need no replay. |
| Worker dies after commit but before acknowledgement | A redelivery finds the old ID absent. The committed offer or next event already exists. |
| Redis loses data or a heartbeat callback fails | Fresh SQL positions are reindexed at startup and every 15 seconds. Redis query failures roll back consumption. With no matching positions, the two-second retry keeps the order waiting. |
| Restart during an offer | The deadline and reserved slot survive in PostgreSQL. The expiry job processes overdue rows at startup. Restarting never grants extra acceptance time. |

For diagnosis, inspect due rows in `dispatch_outbox` and run `docker compose exec rabbitmq rabbitmqctl list_queues name messages_ready messages_unacknowledged`. A pending order should have one outbox row or one live offer. This query should return no rows after concurrent work.

```sql
SELECT r.id, r.occupied, r.capacity, count(f.id) AS held_slots
FROM rider_profiles r
LEFT JOIN delivery_offers f ON f.rider_id = r.id AND f.state IN ('PENDING', 'ACCEPTED')
GROUP BY r.id, r.occupied, r.capacity
HAVING r.occupied <> count(f.id) OR r.occupied > r.capacity OR r.occupied < 0
```

## Access and operational limits

- The app accepts JWTs in the Authorization header. It creates no login session. The token carries its role until expiry, so changing a database role or disabling actor creation does not revoke an existing token.
- Provision administrators through a trusted database process with a BCrypt hash. There is no public admin registration endpoint. The admin-only route used to check permissions exists only in test sources.
- Keep evaluation deployments separate from production. The actor endpoint issues real tokens without a login when enabled. It caps the number of actors per request and does not impose a request rate limit.
- Duplicate registrations return 409. The app sets [pgJDBC's `logServerErrorDetail`](https://jdbc.postgresql.org/documentation/use/) to `false` to keep bound values out of batch errors. Compose also sets [PostgreSQL's `log_error_verbosity`](https://www.postgresql.org/docs/16/runtime-config-logging.html#GUC-LOG-ERROR-VERBOSITY) to `terse` to omit the duplicate email from server logs. This also removes diagnostic details and hints from other server errors. External PostgreSQL servers have their own logging settings.
- Configure TLS at the deployment boundary and keep secrets out of Git, build arguments, request logs and screenshots.

## Test classes

`ApiTest` starts the test application, supplies a fresh signing key, registers the test-only `AdminProbe` and wraps each test in a transaction. Each Spring test context gets its own H2 database by default.

`AuthenticationTest` runs with `ENABLE_EVAL_HOOKS=false`. It covers registration, login, Swagger and protected requests, and verifies that the actor route returns 404 and is absent from OpenAPI. `EvaluationTest` enables the hook through the same configuration variable and checks the published request fields, response fields, counts, unique IDs, persisted profiles, invalid inputs and the ability to use every returned token.

`CheckoutApiTest` overrides the test transaction so each request commits independently. It creates actors with real JWTs and removes its own rows after each test. `OrderTest` checks ownership, input, retries, cancellation and the full state history. `PaymentWebhookTest` checks raw signatures, timestamps, validation, duplicates and OpenAPI. `CheckoutConcurrencyTest` starts requests behind a barrier and checks both HTTP outcomes and database rows.

`DispatchIntegrationTest` boots PostgreSQL, Redis and RabbitMQ in isolated Testcontainers with the real worker and scheduler enabled. It races committed MockMvc requests, injects duplicates through RabbitMQ, holds an acceptance behind a PostgreSQL lock across the real deadline and checks cross-table invariants after every test.
