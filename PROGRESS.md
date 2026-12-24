# Tomato Live progress

## Day 4 — M5, M7 and three dispatch and operations bonuses

**24 December 2026**. The initial PostgreSQL run passed all 63 existing tests. The earlier JWT, evaluation, restaurant, checkout, payment, location, queue and concurrency features were present. No pre-existing compilation error blocked this work. Restaurant pickup columns already existed. Customer delivery GPS, ETA baselines, live updates, model tools, route evaluation, demand-aware retries and distributed throttling were added in this milestone.

- Added authenticated SSE and JSON tracking, Redis notices after commit, per-order heartbeats, bounded writes and deterministic ETA and delay evidence.
- Implemented authorized support with seven LangChain4j tools, an optional OpenAI adapter and grounded fallback. Added two-order route evaluation, shared Redis request budgets and five ADMIN metrics routes.
- Kept V1–V5 intact. Backed up the existing database, applied the earlier targeted V2/V3 history alignment, and verified Flyway V5 and V6. Account, order, item, history and payment data matched the pre-upgrade comparison.
- Fixed an aggregate type conversion in surge reporting and added a distance check for an already collected order. The first isolated multi-server check lost the test broker. Repeating with an explicit RabbitMQ readiness check verified the complete flow.

| Verification | Result |
| --- | --- |
| Default and PostgreSQL `clean verify` | 92 passed in each run, zero failures, errors or skips. Both used real PostgreSQL, Redis and RabbitMQ for dispatch and live tracking |
| Test coverage added | 13 live tracking, routing and operations tests, 10 agent tests, 2 support API tests, 3 ETA and delay tests and 1 Redis failure test |
| Python signer | 3 passed |
| Docker and Swagger | Configuration valid, image built, all four services healthy, API docs served. All eight added routes returned 401 without authentication |
| Isolated two-instance Docker test | Signed payment, dispatch, cross-instance tracking and 429, fallback, pickup, movement, delivery, stream completion and zero held slots passed |
| Hosted OpenAI | UNVERIFIED after HTTP 401 on the model access check. Explicit smoke test remains available |

Next validation targets are live provider access, real-world route calibration, sustained peak throughput, reverse-proxy streaming and slow-client load.

### Day 3 quality check follow-up

SonarCloud identified an unqualified rider update, a fixed-width SQL type and a CLI-controlled destination port in the local signer. V3 now updates only legacy profiles with state to clear. V2 uses `VARCHAR(64)` and V5 enforces the exact length for existing and new orders. The signer accepts the two local application ports or a matching trusted `APP_PORT`.

All 63 Maven tests and three Python signer tests passed. The extra regression test rejects a 63-character fingerprint. An isolated Compose upgrade from the original Day 3 image verified the [one-time history alignment](scripts/align_day3_migrations.sql), a second execution, protection of unknown checksums, unchanged rider and order rows, V5 startup validation and authenticated order retrieval.

## Day 3 — M3 and M4

Riders can send authenticated GPS updates, list pending offers and accept their own offers. Redis GEO orders candidates by pickup distance. PostgreSQL checks freshness and reserves a slot before the worker creates an offer. Each slot remains occupied until expiry, withdrawal or delivery. The READY request writes an outbox event alongside the status and history. RabbitMQ workers handle selection, retries and reassignment.

| Check | Result |
| --- | --- |
| Maven `clean verify` with default test settings | 62 passed with zero failures, errors or skips. The 54 earlier tests used H2. All eight dispatch tests used PostgreSQL 16.15, Redis 7 and RabbitMQ 4 in Testcontainers. |
| Maven `clean verify` with PostgreSQL for the earlier tests too | 62 passed with zero failures, errors or skips. The separate regression database had zero accounts, orders, offers and outbox rows after cleanup. |
| Atomic READY and duplicate messages | Rolling back READY removed its history change and outbox work. Stopping the listener allowed publication without an inline offer. Twenty additional copies of the same event produced one offer. |
| Concurrent acceptance and delivery | 24 simultaneous accepts produced one success. 12 simultaneous delivery attempts released one slot. Eight orders competing for a rider with capacity two occupied two slots. One waiting order received the freed slot after delivery. |
| Real deadline | A request blocked by a PostgreSQL row lock across the full 30 seconds returned 409. The expired offer disappeared and the next rider received a different offer ID for the same order. |
| Location and eligibility | Checked rider ownership, invalid coordinates, movement, out-of-order updates, an empty Redis index, stale marker removal, offline rejection and recovery. Verified both evaluation and registered restaurant pickup coordinates. |
| Recovery and database checks | Confirmed redelivery after a lost message, dead-letter routing for malformed input and retry after no rider was available. Assertions checked slot totals, assignment uniqueness, deadlines, order status and outstanding work after each dispatch test. Direct attempts to exceed capacity or insert a second active offer failed. |
| Isolated Docker Compose and live HTTP | Built the image and started all four services. Placed and paid for an order, received the nearest rider's offer, stopped the app and moved both persisted offer timestamps back 31 seconds. On restart the next rider got the offer. The first rider received 409. Acceptance, pickup and delivery left zero occupied slots and zero outstanding events. Removed the isolated project and volumes. |
| Browser helper | A Node check with simulated GPS and HTTP verified an immediate report, the 5,000 ms interval, changed coordinates and stopping. Real-device GPS and mobile background timing were not tested. |

The [dispatch diagrams and recovery guide](ARCHITECTURE.md#rider-location-and-dispatch) explain the lock order and the policy of one attempt per rider per order. [README.md](README.md#try-dispatch-with-two-riders) has a two-rider walkthrough.

## Day 2 — M2 and M6

Order creation, lookup and status changes now enforce bearer roles and ownership. The V2 migration adds durable keys, order items, status history and verified payment events. A restaurant can accept only after a signed success matches the order total. `scripts/sign_webhook.py` uses a separate local test key. Swagger and the README cover the API, retry rules and cancellation policy.

| Check | Result |
| --- | --- |
| Baseline Day 1 suite | 16 passed before implementing the webhook |
| Maven clean verify on H2 in PostgreSQL mode | 33 passed, zero failures, errors or skips |
| Maven clean verify on PostgreSQL 16.15 | 33 passed, zero failures, errors or skips. No test accounts, orders or payment events remained. |
| Concurrent MockMvc tests | One order, line and initial history entry from 50 requests. Conflicting payloads could not overwrite the winner. A single event could not pay two orders. Ten concurrent accept attempts wrote one ACCEPTED entry. |
| Live JAR and isolated PostgreSQL, 50 simultaneous HTTP order requests | One 201 and 49 matching 200 responses, all with one order ID |
| Live JAR, Python signer and 50 simultaneous HTTP webhook requests | One payment and 49 conflicts. Changing one byte returned 401. Reusing the event ID with a fresh signature returned 409. |
| Live lifecycle | Unpaid acceptance returned 409. A valid payment enabled acceptance and the order reached DELIVERED with all five history entries. |
| Other regression checks | Ownership, cancellation, bad transitions, missing key configuration, forged, expired and future signatures, amount checks, JSON validation and Swagger schemas passed. |
| Compose | `docker compose config --quiet` passed. The existing Day 1 services were left running. Day 2 HTTP verification used a separate local JAR and temporary database. |

The [public challenge copy](https://github.com/user-no-18/Tomato-Live/blob/5cb716ac14643756bde3e85a29d89e56d2b79e32/Problem-statement.txt#L5-L25) defines the webhook contract but leaves the cancellation cutoff unspecified. The project permits the ordering customer or named restaurant to cancel while PLACED or ACCEPTED. The clock window is five minutes in either direction. The competition secret belongs in the deployment environment only.

No future milestones were implemented.

## Day 1 progress

### Implemented

- Java 21, Maven Wrapper and Spring Boot packages for accounts, authentication, security, evaluation and errors.
- PostgreSQL schema for users and rider profiles, Flyway migration and Hibernate schema validation.
- Configuration for PostgreSQL, Redis and RabbitMQ, a two-stage Dockerfile and Compose health checks.
- Four roles, registration and login, JWT verification, a protected identity endpoint and opt-in evaluation actor creation.
- Input validation, problem details and Swagger UI at `/docs`.

### Verification

| Check | Result |
| --- | --- |
| Maven clean verify on H2 in PostgreSQL mode | 16 tests passed, including both settings of `ENABLE_EVAL_HOOKS` |
| Maven clean verify on PostgreSQL 16.15 | 16 tests passed on a temporary database using the Compose database image |
| Initial Maven clean verify on PostgreSQL 17.6 | The original 14 tests passed with the same migration |
| Live JAR against PostgreSQL | Registration, login, identity lookup, OpenAPI and Swagger UI passed |
| Docker Compose | `docker compose config --quiet` passed. A fresh `docker compose up --build -d --wait` brought the app, PostgreSQL 16, Redis 7 and RabbitMQ 4 to healthy status. |
| Containerized authentication | Registration, login and identity lookup passed for all three public roles. Duplicate registration returned 409, an incorrect password returned 401 and public admin registration returned 403. |
| Duplicate registration logs | The app and PostgreSQL both recorded the conflict. Neither log contained the test email or a BCrypt hash. |
| Evaluation enabled in isolated Compose project | One call created 100 riders, 10 restaurants and 200 customers. All 310 IDs were unique and every bearer token returned its matching ID and role. SQL confirmed all 100 riders were online at the requested coordinates with capacity two. |
| Evaluation disabled | The actor route returned 404 and was absent from OpenAPI. Swagger UI returned 200 and unauthenticated identity lookup returned 401. |

### Evaluation contract

The actor route, JSON fields and environment switch match a [public copy of the challenge statement](https://github.com/user-no-18/Tomato-Live/blob/5cb716ac14643756bde3e85a29d89e56d2b79e32/Problem-statement.txt#L10-L12). Check the organizer's original before submission. The public copy does not specify a success status or count limits.

Day 1 ended before orders, payments and dispatch.
