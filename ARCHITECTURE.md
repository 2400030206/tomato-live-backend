# Tomato Live architecture

One Java 21 application runs as a Spring Boot service. Maven builds one executable JAR. The code is grouped by feature under `src/main/java/in/tomato/live`.

## Follow a request

1. Spring Security checks whether the path is public or needs a bearer JWT. It rejects an invalid token with 401 and insufficient permissions with 403.
2. Spring MVC reads the JSON body and runs Jakarta Bean Validation. A bad request returns 400 before the service writes anything.
3. A controller calls a service. The service uses Spring Data JPA repositories to work with PostgreSQL. Registration and evaluation creation each run in one transaction. A failed batch rolls back as a unit.
4. The controller returns just the intended response fields. Password hashes stay inside the application.

## Class guide

| Class or record | Job |
| --- | --- |
| `TomatoLiveApplication` | Starts Spring Boot and discovers the components in the feature packages. |
| `account.Role` | Defines CUSTOMER, RESTAURANT, RIDER and ADMIN. |
| `account.UserAccount` | Holds a UUID, name, role, creation time and optional login credentials. Its factory excludes admins from evaluation. |
| `account.UserAccountRepository` | Saves accounts and finds a login by normalized email. |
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

## Data and service boundaries

Flyway runs `V1__create_accounts_and_riders.sql`. Hibernate validates the result on startup. The database enforces unique normalized emails and checks roles, valid coordinate ranges and positive capacity. An evaluation account has neither email nor password hash. The foreign key from `rider_profiles.id` to `user_accounts.id` permits at most one profile per account.

Redis and RabbitMQ have Spring connection settings and Compose health checks. No cache, queue consumer, order state machine or tracking worker is part of Day 1. Authentication uses PostgreSQL and signed tokens.

## Access and operational limits

- The app accepts JWTs in the Authorization header. It creates no login session. The token carries its role until expiry, so changing a database role or disabling actor creation does not revoke an existing token.
- Provision administrators through a trusted database process with a BCrypt hash. There is no public admin registration endpoint. The admin-only route used to check permissions exists only in test sources.
- Keep evaluation deployments separate from production. The actor endpoint issues real tokens without a login when enabled. It caps the number of actors per request and does not impose a request rate limit.
- Duplicate registrations return 409. The app sets [pgJDBC's `logServerErrorDetail`](https://jdbc.postgresql.org/documentation/use/) to `false` to keep bound values out of batch errors. Compose also sets [PostgreSQL's `log_error_verbosity`](https://www.postgresql.org/docs/16/runtime-config-logging.html#GUC-LOG-ERROR-VERBOSITY) to `terse` to omit the duplicate email from server logs. This also removes diagnostic details and hints from other server errors. External PostgreSQL servers have their own logging settings.
- Configure TLS at the deployment boundary and keep secrets out of Git, build arguments, request logs and screenshots.

## Test classes

`ApiTest` starts the test application, supplies a fresh signing key, registers the test-only `AdminProbe` and wraps each test in a transaction. Each Spring test context gets its own H2 database by default.

`AuthenticationTest` runs with `ENABLE_EVAL_HOOKS=false`. It covers registration, login, Swagger and protected requests, and verifies that the actor route returns 404 and is absent from OpenAPI. `EvaluationTest` enables the hook through the same configuration variable and checks the published request fields, response fields, counts, unique IDs, persisted profiles, invalid inputs and the ability to use every returned token.
