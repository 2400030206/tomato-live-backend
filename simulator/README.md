# Tomato Live simulator

The simulator calls the real HTTP APIs. It does not insert records directly into PostgreSQL.

```powershell
cd simulator
python -m pip install -r requirements.txt
$env:PAYMENT_WEBHOOK_SECRET = "<private local testing secret>"
python simulator.py --orders 200 --riders 100
```

The default report is `reports/simulation-summary.json`. The process stores actor IDs and tokens only in memory and the report contains no credentials or tokens.

For SSRF safety, the simulator is intentionally limited to the trusted local base URL `http://localhost:18080`. A deployment URL must be added explicitly as reviewed configuration in `simulator.py`, not supplied as a tainted CLI argument.

This implementation currently exercises actor creation, order creation, mock payments and restaurant acceptance/READY transitions. Offer polling, acceptance, SSE and rider movement require dedicated follow-up scenarios and are reported as limitations rather than represented as successful measurements.
