# AI use on Day 1

The developer supplied the milestone, technology stack, security rules, scope and commit message. OpenAI Codex generated the Java code, migration, Compose files, tests and documentation. It ran Maven, exercised HTTP requests against a local PostgreSQL instance and reviewed the Git staging area. The Maven Wrapper scripts came from the Apache Maven Wrapper plugin.

## Decisions and checks

- Spring Security handles JWT signing and verification through its OAuth2 resource server and Nimbus integration. BCrypt hashes the passwords. The signing key and service passwords are generated or provided outside Git.
- The first authorization test returned 404 for the admin probe. Explicitly importing the test-only controller allowed the suite to check successful admin access and denied non-admin access.
- The actor examples were checked against public API descriptions in [An-Orchids-whisper's README](https://github.com/An-Orchids-whisper/tomato-live/blob/HEAD/README.md) and [abhranil1113's README](https://github.com/abhranil1113/Tomato-Live-order-dispatch-and-live-tracking-backend/blob/HEAD/README.md). These are third-party descriptions. The original master brief was unavailable in the workspace. Confirm the actor contract, including response status and limits, against the organizer's copy.
- The application uses a configurable one-hour JWT lifetime, a 1,000 actor limit per group and an opt-in evaluation switch. These are implementation choices.
- Docker Desktop's storage became read-only during setup. Verification used an isolated PostgreSQL 17 instance and the executable JAR. See [PROGRESS.md](PROGRESS.md) for the boundaries of that verification.

## References

- [Spring Security JWT resource server](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html)
- [Spring Security password storage](https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html)
- [springdoc OpenAPI FAQ](https://springdoc.org/faq.html)
