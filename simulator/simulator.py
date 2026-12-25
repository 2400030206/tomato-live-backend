import argparse
import asyncio
import hashlib
import hmac
import json
import os
import secrets
import statistics
import time
import uuid
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlparse

import aiohttp


def validated_base_url(value):
    parsed = urlparse(value)
    if parsed.scheme not in ("http", "https") or parsed.username or parsed.password:
        raise argparse.ArgumentTypeError("base URL must be HTTP(S) without credentials")
    hostname = (parsed.hostname or "").lower().rstrip(".")
    if not hostname or parsed.query or parsed.fragment:
        raise argparse.ArgumentTypeError("base URL must not contain a query or fragment")
    if hostname not in ("localhost", "127.0.0.1", "::1") and not hostname.endswith(".onrender.com"):
        raise argparse.ArgumentTypeError("base URL must be localhost or an *.onrender.com HTTPS deployment")
    if parsed.scheme == "http" and hostname not in ("localhost", "127.0.0.1", "::1"):
        raise argparse.ArgumentTypeError("non-local deployments must use HTTPS")
    return value.rstrip("/")


def validated_report_path(value):
    report_root = (Path(__file__).resolve().parent.parent / "reports").resolve()
    candidate = (Path(__file__).resolve().parent.parent / value).resolve()
    if not candidate.is_relative_to(report_root):
        raise argparse.ArgumentTypeError("report path must be inside reports/")
    if candidate.suffix.lower() != ".json":
        raise argparse.ArgumentTypeError("report path must have a .json suffix")
    return value


def percentile(values, p):
    if not values:
        return None
    values = sorted(values)
    index = max(0, min(len(values) - 1, round((p / 100) * (len(values) - 1))))
    return values[index]


async def request(session, method, url, headers=None, json_body=None, data=None, raw=False):
    started = time.perf_counter()
    async with session.request(method, url, headers=headers, json=json_body, data=data) as response:
        body = await response.read()
        elapsed_ms = (time.perf_counter() - started) * 1000
        if raw:
            return response.status, body, elapsed_ms
        text = body.decode("utf-8", "replace")
        parsed = json.loads(text) if text else None
        return response.status, parsed, elapsed_ms


async def run(args):
    secret = os.environ.get("PAYMENT_WEBHOOK_SECRET", "")
    if not secret:
        raise SystemExit("PAYMENT_WEBHOOK_SECRET is required")

    secure_random = secrets.SystemRandom()
    latencies = []
    statuses = Counter()
    unexpected = 0
    metrics = Counter()
    timeout = aiohttp.ClientTimeout(total=args.timeout)
    connector = aiohttp.TCPConnector(limit=args.concurrency)

    async with aiohttp.ClientSession(timeout=timeout, connector=connector) as session:
        actor_body = {
            "riders": args.riders,
            "restaurants": args.restaurants,
            "customers": args.customers,
            "near": {"lat": 16.5062, "lng": 80.6480},
            "rider_capacity": args.rider_capacity,
        }
        status, actors, elapsed = await request(session, "POST", args.base_url + "/api/eval/actors",
                                                {"Content-Type": "application/json"}, actor_body)
        latencies.append(elapsed)
        statuses[status] += 1
        if status != 200 or not isinstance(actors, dict):
            raise SystemExit(f"Evaluation actor creation failed: HTTP {status}")

        if len(actors.get("riders", [])) != args.riders:
            raise SystemExit("Evaluation response did not contain the requested riders")

        for index in range(args.orders):
            customer = actors["customers"][index % len(actors["customers"])]
            restaurant = actors["restaurants"][index % len(actors["restaurants"])]
            amount = "100.00"
            key = f"sim-{args.seed}-{index}-{uuid.uuid4()}"
            order_body = {
                "restaurant_id": restaurant["id"],
                "total": amount,
                "delivery_address": f"Simulator destination {index}",
                "delivery_location": {
                    "lat": 16.5062 + (secure_random.random() - 0.5) * 0.02,
                    "lng": 80.6480 + (secure_random.random() - 0.5) * 0.02,
                },
            }
            headers = {
                "Authorization": "Bearer " + customer["token"],
                "Idempotency-Key": key,
                "Content-Type": "application/json",
            }
            status, order, elapsed = await request(session, "POST", args.base_url + "/api/orders",
                                                   headers, order_body)
            latencies.append(elapsed)
            statuses[status] += 1
            if status not in (200, 201) or not isinstance(order, dict):
                unexpected += status >= 500
                continue
            metrics["created"] += 1

            event = {
                "id": f"evt-{args.seed}-{index}-{uuid.uuid4()}",
                "type": "payment.succeeded",
                "data": {"order_id": order["id"], "amount": amount},
            }
            raw = json.dumps(event, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
            timestamp = str(int(time.time()))
            digest = hmac.new(secret.encode("utf-8"), (timestamp + ".").encode("utf-8") + raw,
                              hashlib.sha256).hexdigest()
            payment_status, _, payment_elapsed = await request(
                session, "POST", args.base_url + "/api/payments/webhook",
                {"Content-Type": "application/json", "X-Signature": f"t={timestamp},v1={digest}"},
                data=raw, raw=True)
            latencies.append(payment_elapsed)
            statuses[payment_status] += 1
            if payment_status == 200:
                metrics["payments"] += 1

            accepted = await request(
                session, "POST", args.base_url + f"/api/orders/{order['id']}/status",
                {"Authorization": "Bearer " + restaurant["token"], "Content-Type": "application/json"},
                {"status": "ACCEPTED"})
            statuses[accepted[0]] += 1
            latencies.append(accepted[2])
            if accepted[0] == 200:
                metrics["accepted"] += 1
                ready = await request(
                    session, "POST", args.base_url + f"/api/orders/{order['id']}/status",
                    {"Authorization": "Bearer " + restaurant["token"], "Content-Type": "application/json"},
                    {"status": "READY"})
                statuses[ready[0]] += 1
                latencies.append(ready[2])
                if ready[0] == 200:
                    metrics["ready"] += 1

    report = {
        "test_date": datetime.now(timezone.utc).isoformat(),
        "base_url": args.base_url,
        "workload": {"orders": args.orders, "riders": args.riders,
                     "restaurants": args.restaurants, "customers": args.customers,
                     "rider_capacity": args.rider_capacity, "seed": args.seed},
        "http_status_counts": dict(statuses),
        "metrics": dict(metrics),
        "unexpected_server_errors": unexpected,
        "latency_ms": {
            "average": round(statistics.fmean(latencies), 2) if latencies else None,
            "p50": percentile(latencies, 50),
            "p95": percentile(latencies, 95),
            "p99": percentile(latencies, 99),
        },
        "limitations": ["This simulator creates and advances a sample of orders; dispatch offer polling and SSE subscription require dedicated follow-up scenarios."],
    }
    destination = (Path(__file__).resolve().parent.parent / args.report).resolve()
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, indent=2))


def main():
    parser = argparse.ArgumentParser(description="Tomato Live HTTP workload simulator")
    parser.add_argument("--base-url", default="http://localhost:18080", type=validated_base_url)
    parser.add_argument("--orders", type=int, default=200)
    parser.add_argument("--riders", type=int, default=100)
    parser.add_argument("--restaurants", type=int, default=10)
    parser.add_argument("--customers", type=int, default=50)
    parser.add_argument("--rider-capacity", type=int, default=2)
    parser.add_argument("--duration", type=int, default=120)
    parser.add_argument("--concurrency", type=int, default=20)
    parser.add_argument("--timeout", type=float, default=30)
    parser.add_argument("--seed", type=int, default=2026)
    parser.add_argument("--report", default="reports/simulation-summary.json", type=validated_report_path)
    args = parser.parse_args()
    asyncio.run(run(args))


if __name__ == "__main__":
    main()
