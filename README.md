# Tomato Live

**Project goal for `tomato-live-backend`**

Real-time food delivery backend with intelligent rider dispatch, live tracking, dynamic ETA, secure payments and AI-powered customer support using Spring Boot, PostgreSQL, Redis, RabbitMQ and LangChain4j.

## Current milestone

Day 1 of the India AI Open Round 2 backend. The application registers users, checks passwords, issues JWTs and creates evaluation actors. Order processing, rider dispatch and live tracking are outside this milestone.

## Run with Docker Compose

Use Docker Desktop or Docker Engine with Compose v2 or later. From the project root, copy `.env.example` to `.env` and fill all four blank values with **different** random secrets. For example, run `openssl rand -base64 32` once per value. Keep the file private. The following PowerShell alternative creates the file without printing any secrets and preserves an existing file.

```powershell
if (Test-Path .env) { throw "Keep your existing .env" }
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
Get-Content .env.example | ForEach-Object {
    if ($_ -match '^(POSTGRES_PASSWORD|REDIS_PASSWORD|RABBITMQ_PASSWORD|JWT_SECRET)=$') {
        $bytes = New-Object byte[] 32
        $rng.GetBytes($bytes)
        $_ + [Convert]::ToBase64String($bytes)
    } else { $_ }
} | Set-Content -Encoding ascii .env
$rng.Dispose()
```

For an isolated competition instance set `ENABLE_EVAL_HOOKS=true` in `.env` **before starting**. Anyone who can reach the enabled hook can create test accounts. Keep it disabled elsewhere. Change `APP_PORT`, `POSTGRES_PORT`, `REDIS_PORT` or `RABBITMQ_PORT` if a host port is occupied.

```sh
docker compose config --quiet
docker compose up --build -d --wait
docker compose ps
```

Open [Swagger UI](http://localhost:8080/docs) or [OpenAPI JSON](http://localhost:8080/v3/api-docs). Use the port in `APP_PORT` if you changed it. Run `docker compose down` to stop the services and keep the PostgreSQL volume. PostgreSQL initializes its credentials when the volume is created.

## Use the APIs

| Method and path | Successful result | Access |
| --- | --- | --- |
| `POST /api/auth/register` | 201 with `id`, `role`, `token` | Public for CUSTOMER, RESTAURANT and RIDER |
| `POST /api/auth/login` | 200 with a new token, account ID and role | Public |
| `GET /api/auth/me` | 200 with the authenticated ID and role | Bearer JWT for any of the four roles |
| `POST /api/eval/actors` | 200 with three arrays | Public only when the evaluation switch is enabled |

1. In Swagger, open register and send a `name`, `email`, `password` and uppercase `role`. Use a fresh password of at least 8 characters and at most 72 UTF-8 bytes.
2. Send just `email` and `password` to login. Each successful call issues a new JWT. The default lifetime is one hour, configured by `JWT_TTL` in ISO 8601 duration format.
3. Copy just the token into **Authorize** in Swagger and call `GET /api/auth/me`. Outside Swagger send `Authorization: Bearer <token>`. Keep tokens private.
4. Try a duplicate email (409), invalid fields (400), an incorrect login (401) and public ADMIN registration (403). Errors use HTTP problem details. No initial admin credentials are shipped.

### Evaluation example

The request and response fields match a [public copy of the Round 2 problem statement](https://github.com/user-no-18/Tomato-Live/blob/5cb716ac14643756bde3e85a29d89e56d2b79e32/Problem-statement.txt#L10-L12). That copy does not specify the success status or batch limits. This implementation returns HTTP 200 and allows up to 1,000 actors per group.

```json
{
  "riders": 2,
  "restaurants": 1,
  "customers": 1,
  "near": {"lat": 17.385, "lng": 78.4867},
  "rider_capacity": 2
}
```

The response contains one entry per requested actor. The values below show the shape only.

```json
{
  "riders": [
    {"id": "<uuid>", "token": "<jwt>", "capacity": 2},
    {"id": "<uuid>", "token": "<jwt>", "capacity": 2}
  ],
  "restaurants": [{"id": "<uuid>", "token": "<jwt>"}],
  "customers": [{"id": "<uuid>", "token": "<jwt>"}]
}
```

Send the token for each role to `/api/auth/me` to verify its identity. Each call creates fresh accounts with no password. Riders start online at the supplied coordinates. Counts must be nonnegative integers and capacity must be a positive integer. The hook is absent from Swagger and returns 404 when disabled. Disabling creation leaves issued tokens valid until expiry.

## Build and test locally

Install a JDK 21 and set `JAVA_HOME`. The wrapper downloads Maven. Use `.\mvnw.cmd` on Windows or `./mvnw` on Linux and macOS.

```powershell
.\mvnw.cmd clean verify
```

Tests generate a signing key and use an isolated H2 database in PostgreSQL mode by default. They apply Flyway migrations, run the Spring Security filter chain with MockMvc and roll back test data. They do not require Docker or a local `.env`. For a PostgreSQL run, set `TEST_DATABASE_URL` to a JDBC URL for an **empty test database** and supply `TEST_DATABASE_USER` and `TEST_DATABASE_PASSWORD` through the environment. Run the same command again. Flyway's schema changes persist in that database.

The executable is `target/tomato-live.jar`. For a local JVM, run `docker compose up -d --wait postgres redis rabbitmq`, export the variables from your private configuration into your shell and run `java -jar target/tomato-live.jar`. Compose reads `.env` automatically. A direct Java process uses shell variables and Spring Boot's `SERVER_PORT` for the HTTP port.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the class guide and [PROGRESS.md](PROGRESS.md) for verification notes.
