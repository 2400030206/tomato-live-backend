# Day 1 progress

## Implemented

- Java 21, Maven Wrapper and Spring Boot packages for accounts, authentication, security, evaluation and errors.
- PostgreSQL schema for users and rider profiles, Flyway migration and Hibernate schema validation.
- Configuration for PostgreSQL, Redis and RabbitMQ, a two-stage Dockerfile and Compose health checks.
- Four roles, registration and login, JWT verification, a protected identity endpoint and opt-in evaluation actor creation.
- Input validation, problem details and Swagger UI at `/docs`.

## Verification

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

## Evaluation contract

The actor route, JSON fields and environment switch match a [public copy of the challenge statement](https://github.com/user-no-18/Tomato-Live/blob/5cb716ac14643756bde3e85a29d89e56d2b79e32/Problem-statement.txt#L10-L12). Check the organizer's original before submission. The public copy does not specify a success status or count limits.

No order, payment, dispatch, live tracking or later milestone logic was added.
