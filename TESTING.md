# Testing

## Maven

```powershell
.\mvnw.cmd test
.\mvnw.cmd verify
```

The existing suite uses Spring test contexts and, where appropriate, H2 or infrastructure test containers. Destructive concurrency tests must not target a development or production database.

## Docker

```powershell
docker compose config --quiet
docker compose up -d --build --wait
docker compose ps
```

## HTTP smoke checks

```powershell
Invoke-WebRequest http://localhost:18080/docs
Invoke-RestMethod http://localhost:18080/v3/api-docs
```

The evaluation actors endpoint is published only when `ENABLE_EVAL_HOOKS=true`.

## Simulator

```powershell
cd simulator
python -m pip install -r requirements.txt
$env:PAYMENT_WEBHOOK_SECRET="<private local webhook secret>"
python simulator.py --base-url http://localhost:18080 --orders 200 --riders 100
```

The simulator's report is written to `reports/simulation-summary.json`. It records no actor tokens or secrets. Treat offer/SSE portions not implemented in the simulator as unverified.
