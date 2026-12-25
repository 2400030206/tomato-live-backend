# Day 5 Implementation Audit

Date: 2026-12-25

Scope: repository-wide inventory and targeted source/configuration/documentation review, baseline and post-change Maven tests, Docker Compose validation, live OpenAPI checks, and live evaluation endpoint probes against `http://localhost:18080`.

Status vocabulary:

- **PASSED**: supported by tests or live evidence.
- **FAILED**: a verified requirement failure.
- **PARTIAL**: implemented and partly evidenced, but not fully verified.
- **UNVERIFIED**: not exercised with sufficient evidence.

No official competition rubric was present in the supplied workspace, so no official-rubric mark estimate is claimed.

## Repository and baseline

| Requirement | Current implementation | Evidence | Problem identified | Correction made | Test result | Remaining limitations |
|---|---|---|---|---|---|---|
| Repository audit | Spring Boot 3.5.16/Java 21 project with Maven, Flyway, JPA/JDBC, Redis, RabbitMQ and feature packages. | Repository inventory: 60 Java sources under `src/main/java`, 15 `*Test*.java` test classes plus `OpenAiSmokeIT.java`, 6 Flyway SQL locations/variants, Docker Compose/Dockerfile and project documentation. | The audit required every relevant source, configuration, migration and test to be considered; line-by-line evidence is distributed across the repository. | Repository-wide mapping was performed for controllers, mappings, conditions, migrations and test suites; core flows and configurations were inspected directly. | Baseline: 92 tests, 0 failures/errors. | Full live infrastructure coverage was not completed for every requirement. |

## Mandatory requirements

| Requirement | Current implementation | Evidence | Problem identified | Correction made | Test result | Remaining limitations |
|---|---|---|---|---|---|---|
| M1 — Authentication and authorization | JWT roles include CUSTOMER, RESTAURANT, RIDER and ADMIN; validation and ownership checks are implemented across auth/order/rider/tracking/support; security paths and problem responses are configured. | `SecurityConfiguration`, `JwtConfiguration`, auth and owner-checking controllers/services; test suites. Live generated rider, restaurant and customer JWTs each resolved to the expected role via `/api/auth/me`. | Local evaluation hook was enabled neither in the private `.env` nor locally visible in OpenAPI before the audit. | Set `ENABLE_EVAL_HOOKS=true` in the private local `.env` and rebuilt/recreated the app. Corrected README Swagger wording. | PASSED for baseline/post-change Maven suite (92/92). Live `/api/auth/me` checks: all three roles PASSED. | Public evaluation hook remains intentionally dangerous and should stay isolated. |
| M2 — Order state machine | `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`, cancellation logic, payment gate and idempotency/fingerprint logic are in order services/repository. | Order controllers/services/repository, migrations and order/concurrency tests. | No verified source defect was identified from the repository-wide mapping. | No architecture-changing correction was necessary. | PARTIAL — 8 `OrderTest`, 4 checkout concurrency tests and 92-suite pass evidence. | Exact live transition sequence and cancellation edge cases were not all exercised against running Compose. |
| M3 — Rider location | PostgreSQL heartbeat plus Redis GEO, stale cutoff, cleanup and GEOSEARCH selection are implemented. | Rider location/geo services and dispatch integration tests. | Live every-5-second client cadence and 60-second stale behavior were not fully observed in this audit. | No verified code defect requiring correction was identified. | PARTIAL — tests and dispatch integration pass. | 5-second cadence is client responsibility; Redis and 60-second stale behavior need dedicated live soak evidence. |
| M4 — Asynchronous dispatch | Durable dispatch outbox, RabbitMQ publish/listener, expiry/reassignment and offer/capacity constraints are implemented. | Dispatch classes/migrations and 8 `DispatchIntegrationTest` tests. | Recovery behavior can only be fully proved with controlled broker, worker and Redis failure injection. | No verified source defect requiring correction was identified. | PARTIAL — 8 dispatch tests pass. | Live broker outage/recovery and worker crash/recovery were not fully exercised. |
| M5 — Live tracking | Authenticated SSE, customer ownership, snapshots, live tracking bus/streams and ETA are implemented. | Tracking controller/services/tests and 13 `LiveTrackingTest` tests. | Full live disconnection cleanup/stale-location observation was not completed. | No verified source defect requiring correction was identified. | PARTIAL — 13 tracking tests pass. | Live stream disconnect cleanup and stale handling need dedicated runtime evidence. |
| M6 — Payments | Raw-body HMAC verification, timestamp checks, replay/event constraints and atomic payment service are implemented. | Payment controller/verifier/service and 5 webhook tests. | No verified source defect requiring correction was identified. | No correction necessary beyond the existing implementation. | PASSED — 5 `PaymentWebhookTest` tests plus suite pass. | Exact live signed replay/timestamp/amount cases were not run against Compose in this audit. |
| M7 — AI support | LangChain4j/OpenAI support, tool definitions and grounded fallback components exist. | Support and LangChain4j classes plus support tests. | Hosted-model availability, tool-call behavior and customer isolation need live-key/runtime evidence. | No source correction was made without runtime evidence. | PARTIAL — support unit/API tests pass. | No live hosted OpenAI tool-call result is claimed. |

## Exact endpoint and OpenAPI verification

| Endpoint | Result |
|---|---|
| `POST /api/orders` | Mapping confirmed in `OrderController`; live/full flow not separately probed in this audit. |
| `POST /api/orders/{id}/status` | Mapping confirmed. |
| `POST /api/riders/{id}/location` | Mapping confirmed. |
| `POST /api/riders/{id}/offers/{offerId}/accept` | Mapping confirmed. |
| `GET /api/riders/{id}/offers` | Mapping confirmed. |
| `GET /api/orders/{id}` | Mapping confirmed. |
| `GET /api/orders/{id}/track` | Mapping and live OpenAPI route confirmed. |
| `POST /api/payments/webhook` | Mapping confirmed. |
| `POST /api/support/ask` | Mapping confirmed. |
| `POST /api/eval/actors` | Mapping absent in live OpenAPI before correction; present and callable after enabling the private local switch and recreating the app. |
| `GET /docs` | Swagger UI was available; Compose app health is healthy. |

No duplicate controller mappings were found for the required endpoint paths.

## Evaluation hook verification

The exact batch request was sent successfully:

```json
{"riders":100,"restaurants":10,"customers":50,"near":{"lat":16.5062,"lng":80.6480},"rider_capacity":2}
```

Live response counts were: 100 riders, 10 restaurants and 50 customers. The response shape was as required: riders have `id`, `token`, `capacity`; restaurants and customers have `id`, `token`. The first rider had capacity `2`.

A 1-rider/1-restaurant/1-customer probe also succeeded. `/api/auth/me` returned:

- rider: role `RIDER`
- restaurant: role `RESTAURANT`
- customer: role `CUSTOMER`

Restaurant discovery through a generated customer token returned 200 and 12 current restaurant records in the live database. Exact role/API authorization and response shape are therefore supported by live evidence.

## Bonus requirements

| Requirement | Evidence/status | Remaining limitation |
|---|---|---|
| Intelligent order batching | Dispatch/batching code and configuration exist. | Runtime batch behavior was not fully live-probed. |
| Surge-aware assignment | Surge and dispatch code/configuration exist. | Live surge scenarios were not measured. |
| Redis distributed rate limiting | Redis rate-limit implementation and tests exist. | Distributed, multi-instance live behavior was not fully measured. |

Overall bonus status: **PARTIAL**.

## Test results

- Baseline: `mvnw.cmd test` completed with 92 tests, 0 failures, 0 errors.
- Post-change: `mvnw.cmd test` completed with 92 tests, 0 failures, 0 errors.
- Docker Compose configuration validation: passed.
- Compose app: healthy at `http://localhost:18080`.
- Live OpenAPI: required tracking and evaluation routes present after local enablement.
- Live exact evaluation batch: passed with 100/10/50 counts.
- Live generated JWT role checks: passed.
- Live restaurant discovery with generated customer JWT: passed.

## Audit findings and corrections

1. **Evaluation switch/local binding** — before the audit the private local `.env` did not enable the hook and live OpenAPI omitted `/api/eval/actors`. The switch is bound from `ENABLE_EVAL_HOOKS` through `tomato.evaluation-enabled`, and the live app now shows and serves the route after private local enablement.
2. **README Swagger statement** — README said the enabled/disabled hook was absent from Swagger. Updated to describe enabled publication and disabled absence accurately.
3. **No verified duplicate required mappings** — repository mapping searches found one mapping per required path.
4. **No source correction was made where no verified defect was found** — this avoids speculative architecture changes or migration/data deletion.

## Remaining limitations

- The official competition rubric text was not supplied, so official mark estimates cannot be supported.
- No live full order/payment/dispatch/track lifecycle was completed in this audit.
- No broker/Redis outage recovery, crash recovery or disconnection soak was completed.
- Hosted OpenAI tool calling was not claimed from a live successful model/tool-call session.
- The 100-rider exact batch created actors in the live database; generated test data should be removed or isolated according to evaluator environment procedures.
