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
| Maven clean verify on H2 in PostgreSQL mode | 14 tests passed |
| Maven clean verify on PostgreSQL 17.6 | 14 tests passed with the same migration |
| Live JAR against PostgreSQL | Registration, login, identity lookup, OpenAPI and Swagger UI passed |
| Evaluation enabled | One call created 100 riders, 10 restaurants and 200 customers. A bearer token from each group returned the matching ID and role. SQL confirmed all 100 riders were online with capacity two. |
| Evaluation disabled | Actor route returned 404 and was absent from OpenAPI |
| Compose | Configuration validated. PostgreSQL and Redis reached healthy status. RabbitMQ failed to start and Docker reported read-only storage on retry. The full container build and startup still need verification on a writable Docker host. |

## Open checks

Compare the evaluation endpoint against the organizer's original contract. Run `docker compose up --build -d --wait` on a host with writable Docker storage and check all four services.

No order, payment, dispatch, live tracking or later milestone logic was added.
