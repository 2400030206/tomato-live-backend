# Tomato Live simulator

The simulator calls the real HTTP APIs. It does not insert records directly into PostgreSQL.

```powershell
cd simulator
python -m pip install -r requirements.txt
$env:PAYMENT_WEBHOOK_SECRET = "<private local testing secret>"
python simulator.py --base-url http://localhost:18080 --orders 200 --riders 100
```

The default report is `reports/simulation-summary.json`. The process stores actor IDs and tokens only in memory and the report contains no credentials or tokens.

This implementation currently exercises actor creation, order creation, mock payments and restaurant acceptance/READY transitions. Offer polling, acceptance, SSE and rider movement require dedicated follow-up scenarios and are reported as limitations rather than represented as successful measurements.
