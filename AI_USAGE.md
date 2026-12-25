# AI usage

## Day 5/6 combined audit additions

Copilot inspected the repository, Git state and official-rubric paste, ran Maven and Docker checks, enabled the private local evaluation hook, verified live OpenAPI/evaluation actors and role JWTs, and prepared CI, production Compose/Caddy, simulator and audit documentation. It did not claim a public deployment or GitHub push. The real OpenAI credential found in ignored local `.env` was not printed or committed and requires rotation.

The participant remains responsible for reviewing every change, understanding the implementation, rotating credentials, supplying authorized deployment access and validating infrastructure that cannot be reproduced locally.

## Day 4 — tracking, dispatch improvements and Tomato Support Agent

Codex inspected the existing application, migrations, tests and previous contracts, ran a baseline and implemented the Java, SQL, configuration, documentation and tests in this update. It used the [OpenAI model description](https://developers.openai.com/api/docs/models/gpt-4.1-mini), [function calling guide](https://developers.openai.com/api/docs/guides/function-calling) and [LangChain4j tool documentation](https://docs.langchain4j.dev/tutorials/tools/) to check model capabilities and Java integration. It also inspected the selected Java library signatures locally.

The runtime agent has seven read-only tools. An optional hosted model chooses which tool to request. Java verifies order ownership, limits input vocabulary, enforces empty arguments, checks actual execution and builds the public answer from stored or calculated facts. A separate fallback uses those same facts. No new model was trained.

Tests used controlled ChatModel responses and a loopback HTTP server with the OpenAI adapter. They covered actual tool methods, bad arguments, unsupported model claims, provider failures and customer isolation. The available credential failed the model access check with HTTP 401. A live model response remains unverified. Normal tests require no paid API call.

During verification Codex corrected a PostgreSQL numeric conversion and a route that would have sent a rider too far back after pickup. It reran the full suite and verified cross-instance behavior on isolated Docker services. The user chose to preserve checkout UUIDs. Configuration, geographic assumptions, fallback rendering and route heuristics are documented in the repository for review.

### Day 3 quality check follow-up

Codex traced the failed GitHub check to three SonarCloud findings. It scoped the migration update and restricted the local signer's destination. SonarCloud still flagged the equivalent `CHARACTER` spelling, so Codex changed the column to `VARCHAR(64)` and added an exact-length check in V5. Because two SQL files had already run, Codex checked the original and revised Flyway checksums and tested a targeted compatibility script on an isolated upgrade. It left Flyway validation and the SonarCloud quality gate enabled.

## Day 3 — rider locations and dispatch

The developer requested M3 and M4, transaction and concurrency safeguards, real container tests, documentation, one commit and a push to the configured repository. Codex inspected the existing Spring Boot project, Flyway migrations, JWT rules, actor creation, order state machine, tests and Git history. The developer confirmed that offers should return the same order UUID as checkout. Offer IDs use a database sequence.

- Codex added the rider APIs, a five-second browser GPS helper, Redis GEO indexing, pickup coordinates, PostgreSQL reservations and deadlines, a transactional outbox, RabbitMQ workers and dead-letter routing. Existing clients can keep using the restaurant-managed pickup and delivery steps.
- The repository had no restaurant coordinates. Codex chose the evaluation batch's `near` point and an optional registration `pickup`, with a configurable default for older accounts. The system offers an order to each rider at most once. An unassigned READY order retries when capacity or availability changes.
- Codex chose to reserve a slot at offer creation. Acceptance keeps the reservation and delivery closes it. The same SQL transaction changes the offer and capacity, with independent constraints on active offers, time and capacity. The expiration check uses PostgreSQL's wall clock after waiting for locks.
- An early run overlapped edits to the registration request and returned HTTP 415 while the new coordinate type was incomplete. A clean rebuild after completing the type passed the registration and restaurant tests. Codex also tested rollback, competing requests, duplicate deliveries, a blocked acceptance across the full deadline, stale riders, Redis restoration, lost messages and dead-letter routing. [PROGRESS.md](PROGRESS.md) records verification results.

## Day 2 — orders and payments

The developer requested M2 and M6, compatibility with Day 1, concurrent request tests, a signing example, updated documentation and one Git commit. Codex read the existing code and documentation. The working tree already contained an order controller, service, repository, request and response records, state rules, security edits and a V2 migration. Codex reviewed and extended that work, implemented the payment webhook, added a Python test signer and wrote integration tests and documentation.

- No separate master requirements file was available in the project. Codex checked the [challenge copy linked by the Day 1 README](https://github.com/user-no-18/Tomato-Live/blob/5cb716ac14643756bde3e85a29d89e56d2b79e32/Problem-statement.txt#L5-L25) for the event structure, signing input and API paths. It leaves cancellation timing and the detailed order payload open. The project keeps the draft's cancellation cutoff at READY, customer-scoped order keys and restaurant-managed progression.
- The 300-second clock window, 16 KiB event limit and 409 response for payment replays are implementation decisions. Codex consulted [PostgreSQL transaction isolation](https://www.postgresql.org/docs/16/transaction-iso.html) and [Stripe's webhook verification guidance](https://docs.stripe.com/webhooks#verify-manually) for the concurrency and raw-body checks. The verifier uses Java's standard cryptography library. Test runs used generated keys.
- The first history assertion failed because of the test's JSON path comparison. Codex changed the test to check every status in the returned array. Inspection of the generated OpenAPI document also found that error responses inherited the success schema. Codex corrected the schema and added regression assertions.
- Codex exercised real HTTP traffic against the packaged JAR and a temporary PostgreSQL instance. The local Python signer and the Java verifier agreed on the exact bytes. See [PROGRESS.md](PROGRESS.md) for results.

## Day 1

The developer supplied the milestone, technology stack, security rules, scope and commit message. OpenAI Codex generated the Java code, migration, Compose files, tests and documentation. It ran Maven, exercised HTTP requests against a local PostgreSQL instance and reviewed the Git staging area. The Maven Wrapper scripts came from the Apache Maven Wrapper plugin.

## Decisions and checks

- Spring Security handles JWT signing and verification through its OAuth2 resource server and Nimbus integration. BCrypt hashes the passwords. The signing key and service passwords are generated or provided outside Git.
- The first authorization test returned 404 for the admin probe. Explicitly importing the test-only controller allowed the suite to check successful admin access and denied non-admin access.
- The initial actor examples used public API descriptions in [An-Orchids-whisper's README](https://github.com/An-Orchids-whisper/tomato-live/blob/HEAD/README.md) and [abhranil1113's README](https://github.com/abhranil1113/Tomato-Live-order-dispatch-and-live-tracking-backend/blob/HEAD/README.md). Codex later checked the route, request and response fields and environment switch against a [third-party copy of the problem statement](https://github.com/user-no-18/Tomato-Live/blob/5cb716ac14643756bde3e85a29d89e56d2b79e32/Problem-statement.txt#L10-L12). The organizer's original was unavailable. The copy leaves the success status and limits unspecified.
- The application uses a configurable one-hour JWT lifetime, a 1,000 actor limit per group and an opt-in evaluation switch. These are implementation choices.
- Docker Desktop's storage became read-only during initial setup, so the first verification used PostgreSQL 17 and the executable JAR. Once Docker was writable, Codex built the app, started a fresh Compose project and checked every token from a 310-actor batch. It removed the temporary project and its volumes afterward.
- Codex added HTTP and OpenAPI tests for both settings of `ENABLE_EVAL_HOOKS`. The two Spring contexts initially reused an H2 database with different generated passwords. Giving each context its own in-memory database resolved the conflict.
- The PostgreSQL duplicate-registration test revealed a BCrypt hash and email in the application log and the email in the database log. Codex changed the driver and Compose logging settings and added a regression check for password and hash disclosure in application output. See [ARCHITECTURE.md](ARCHITECTURE.md) for the logging tradeoffs.

## References

- [Spring Security JWT resource server](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html)
- [Spring Security password storage](https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html)
- [springdoc OpenAPI FAQ](https://springdoc.org/faq.html)
