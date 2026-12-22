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

## Data and service boundaries

Flyway runs `V1__create_accounts_and_riders.sql`. Hibernate validates the result on startup. The database enforces unique normalized emails and checks roles, valid coordinate ranges and positive capacity. An evaluation account has neither email nor password hash. The foreign key from `rider_profiles.id` to `user_accounts.id` permits at most one profile per account.

Flyway also applies `V2__orders_and_payments.sql`. It creates `orders`, `order_items`, `order_status_history` and `payment_events` without altering V1. Redis and RabbitMQ retain their Day 1 configuration and health checks. There is no dispatch, tracking, support or refund worker.

### What happens when a customer retries?

1. The customer ID comes from the JWT. The restaurant ID must identify a restaurant account. The service validates the order, sums item prices with `BigDecimal` and expresses money at two decimal places. PostgreSQL stores `NUMERIC(14,2)`. The mock checkout has no server-side catalogue to verify the customer's prices.
2. The service hashes the normalized request using SHA-256. JSON property order and decimal spelling do not matter. Restaurant, item order, names, quantities, prices, total and address do matter. If the lines are present, an optional matching total is equivalent to the calculated total.
3. The database enforces a unique pair of customer ID and idempotency key. With `INSERT ... ON CONFLICT DO NOTHING`, only the winner inserts lines and the PLACED history row. If any of those writes fails the whole transaction rolls back.
4. A subsequent locked read under [PostgreSQL Read Committed](https://www.postgresql.org/docs/16/transaction-iso.html#XACT-READ-COMMITTED) sees the committed winner. The service returns 409 on a fingerprint mismatch. Matching retries get the current order with HTTP 200. Keys remain reserved for the lifetime of the order.

### Who can change an order?

The service matches both JWT role and UUID to the corresponding owner column. Only the ordering customer and the named restaurant may read an order. The restaurant advances it one step at a time through `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`. Either owner can move PLACED or ACCEPTED to CANCELLED. Both final states reject further changes. This is the Day 2 policy while rider assignment is out of scope.

Status updates and payments use `SELECT ... FOR UPDATE` on the same order. A competing operation waits, then evaluates the committed state. A restaurant must see a recorded success before it can accept. The status update and history entry commit together. History rows carry the actor and time, ordered by a database sequence. A unique order and status pair prevents repeated entries. GET uses a read-only, repeatable-read transaction so its separate queries see one consistent snapshot.

### Why are there two replay checks?

The timestamp limits how long a captured request remains valid. A second delivery can still arrive inside that window, so a database constraint also enforces event uniqueness.

1. `POST /api/payments/webhook` accepts up to 16 KiB of JSON. A blank `PAYMENT_WEBHOOK_SECRET` disables processing. The verifier parses one timestamp and one 64-digit hexadecimal signature from `X-Signature` and permits 300 seconds of clock skew in either direction.
2. A fresh JCA `Mac` uses the literal UTF-8 secret and HmacSHA256. It processes the original timestamp text, a period and the body bytes. `MessageDigest.isEqual` compares digests. Only then does Jackson decode the event and reject malformed or ambiguous JSON.
3. For `payment.succeeded`, the service locks the referenced order and checks PLACED and exact amount equality. A single insert records the event ID, order ID, amount, signed time and receipt time. The event ID is the primary key. A separate unique constraint on order ID blocks another success under a different event ID. A duplicate returns 409 without a second effect. Rejected invalid events consume no ID.
4. A success row means the order is paid. No second payment flag needs synchronization. Payment leaves the restaurant's decision pending. If cancellation commits first, later payment fails. If payment commits first, cancellation preserves that record.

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
