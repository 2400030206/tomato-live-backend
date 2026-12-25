# Deployment preparation

No public URL or server credentials are claimed in this repository.

## Production Compose

`docker-compose.prod.yml` is a private-network Compose topology with PostgreSQL, Redis, RabbitMQ, the Spring application and Caddy for HTTPS. It preserves named volumes and exposes only Caddy's HTTP/HTTPS ports.

Prepare a private environment file containing independent values for:

- `POSTGRES_PASSWORD`
- `REDIS_PASSWORD`
- `RABBITMQ_PASSWORD`
- `JWT_SECRET`
- `PAYMENT_WEBHOOK_SECRET`
- `PUBLIC_HOSTNAME`
- optional OpenAI settings

Start from an isolated Linux host:

```sh
docker compose -f docker-compose.prod.yml --env-file .env.production up -d --build --wait
docker compose -f docker-compose.prod.yml ps
curl -f "https://${PUBLIC_HOSTNAME}/docs"
curl -f "https://${PUBLIC_HOSTNAME}/v3/api-docs"
```

Do not commit `.env.production`, publish database ports, or run destructive volume commands.

## DNS and TLS

Point `PUBLIC_HOSTNAME` at the server and allow ports 80/443. Caddy obtains and renews certificates. Verify Caddy and application logs after startup.

## SSE

The Caddy upstream uses `flush_interval -1` to avoid response buffering. Confirm a real authenticated `/track` stream remains connected and receives frames through HTTPS.

## Remaining actions

- Obtain an authorized server/domain.
- Rotate/replace every private secret.
- Configure production environment values.
- Run smoke, evaluation, SSE and payment tests.
- Configure backups, log rotation and monitoring.
- Verify uptime and restart recovery.
