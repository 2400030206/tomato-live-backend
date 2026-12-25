# Tomato Live — Final Competition Audit

This is an **unofficial** evaluation estimate based on evidence in this workspace and the supplied Round 2 rubric. It does not replace organizer scoring.

Status values: `PASSED`, `FAILED`, or `UNVERIFIED`.

## Score estimate

| Category | Maximum | Estimate | Basis |
|---|---:|---:|---|
| API design and authentication | 10 | 8 | Live evaluation/OpenAPI/JWT checks and authentication tests provide strong evidence; full live authorized API matrix remains incomplete. |
| Order state machine and idempotency | 15 | 12 | State and concurrency tests pass in the suite, but no complete live 50/100-request and rollback lifecycle was measured here. |
| Location management | 10 | 7 | Redis GEO/location implementation and tests exist; live 60-second/offline soak and measured 100-rider latency remain unverified. |
| Dispatch under concurrency | 20 | 13 | Dispatch integration tests and database constraints exist, but PostgreSQL/Redis/RabbitMQ race recovery and restart scenarios are not fully live verified. |
| Real-time tracking and ETA | 15 | 10 | SSE/tracking tests exist and live route is published; authenticated live SSE movement/cleanup/latency is unverified. |
| Payment webhook | 10 | 8 | Raw-body HMAC/payment tests pass in the Maven suite; exact live forged/replay/concurrency cases were not completed here. |
| AI support | 10 | 5 | LangChain4j/tool/fallback code and tests exist; real hosted tool calling and quota/credentials are not verified. |
| Engineering and deployment | 10 | 5 | Docker Compose is healthy locally and CI/production configuration now exist, but no public HTTPS deployment or remote verification exists. |
| Bonus features | 30 | 12 | Batching, surge and Redis limiting code/tests exist, but several bonus runtime demonstrations and distributed behavior remain unverified. |
| **Total** | **130** | **80** | Unofficial estimate: 68 mandatory plus 12 bonus; excludes individual organizer-defined bonus weights. |

## Mandatory acceptance evidence

| Requirement | Status | Evidence | Remaining risks |
|---|---|---|---|
| API design/authentication | PASSED | Live `/docs` and OpenAPI load; live evaluation actors yield usable rider/restaurant/customer JWT roles; required route mappings exist. | Complete role/ownership matrix against every endpoint and public deployment remains to be verified. |
| Order state machine/idempotency | UNVERIFIED | State/concurrency test classes are in the Maven suite and suite passes. | Live 50/100 parallel requests and live rollback/retry scenario not measured. |
| Redis location | UNVERIFIED | Location/dispatch implementation and tests. | Live 5-second cadence, 60-second offline transition and update latency not measured. |
| Dispatch concurrency | UNVERIFIED | Existing dispatch integration tests and database constraints. | Full real infrastructure race/restart suite and invariants not completed here. |
| SSE/ETA | UNVERIFIED | SSE route and 13 tracking tests. | Authenticated Docker SSE movement and measured delivery latency not completed here. |
| Payments | UNVERIFIED | 5 webhook tests and suite pass. | Live forged/raw/replay/concurrency cases not completed. |
| AI support | UNVERIFIED | Support unit/API tests pass and code contains LangChain4j tools/fallback. | Real hosted tool-call smoke test and customer-isolation/live delay evidence not completed. |
| Engineering/deployment | UNVERIFIED | Local Compose healthy; Docker and CI/production files now present. | No public HTTPS deployment and no remote HTTP verification. |

## Evaluation actors

Live exact 100/10/50 request passed after enabling `ENABLE_EVAL_HOOKS=true` locally. Live response:

- 100 riders
- 10 restaurants
- 50 customers
- rider capacity `2`
- required `id`/`token`/`capacity` response shape

A 1/1/1 probe verified `/api/auth/me` role assignment and restaurant discovery using a generated customer JWT.

## Tests

- Baseline: 92 tests, 0 failures, 0 errors.
- Post-change before FINAL_AUDIT additions: 92 tests, 0 failures, 0 errors.
- Docker Compose configuration: passed.
- Docker image build: passed (`tomato-live:audit`).
- Live app: healthy at `http://localhost:18080`.
- Live Swagger: HTTP 200.
- Live evaluation route in OpenAPI: present.

Post-change Maven tests: 92 tests, 0 failures, 0 errors.
Docker/graceful-shutdown and Compose configuration changes were validated by Docker build and Compose config.

## Deployment

No public deployment URL is claimed. `docker-compose.prod.yml`, Caddy configuration and private environment placeholders are prepared, but server/domain/TLS credentials and public reachability were not available and remain unverified.

## Major automated-evaluator risks

- Evaluation hook must be enabled in the deployed environment and `ENABLE_EVAL_HOOKS` must reach Spring.
- Public HTTPS/SSE reverse-proxy behavior must be verified.
- Full real infrastructure concurrency tests should be run before relying on dispatch claims.
- Local `.env` contains a real-looking OpenAI credential and must be rotated; it is ignored and no common secret pattern was found in tracked worktree/history.
- No public deployment or remote commit/push evidence is claimed.
