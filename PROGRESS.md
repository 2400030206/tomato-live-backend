# Tomato Live progress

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
