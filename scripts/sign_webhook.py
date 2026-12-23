"""Sign a test payment and optionally send the exact bytes to a local Tomato Live instance."""

import argparse
import hmac
import http.client
import os
import re
import time
import uuid


def local_port(parser, requested):
    """Select only a known Tomato Live listener, never a port supplied solely by the CLI."""
    if requested == 8080:
        return 8080
    if requested == 18080:
        return 18080
    configured = os.getenv("APP_PORT", "")
    if re.fullmatch(r"[0-9]{1,5}", configured):
        port = int(configured)
        if 1 <= port <= 65535 and requested == port:
            return port
    parser.error("Use port 8080, 18080 or your explicitly configured APP_PORT")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("order_id", type=uuid.UUID)
    parser.add_argument("amount", help="Order total, e.g. 150.00")
    parser.add_argument("--event-id", default="evt_" + uuid.uuid4().hex)
    parser.add_argument("--send", action="store_true", help="POST to 127.0.0.1 instead of printing")
    parser.add_argument("--port", type=int, default=8080, help="8080, 18080 or the configured APP_PORT")
    args = parser.parse_args()

    # Deliberately separate from the server's deployment credentials.
    secret = os.getenv("TOMATO_LOCAL_TEST_SECRET", "")
    if not secret.strip():
        parser.error("Set TOMATO_LOCAL_TEST_SECRET to a fresh local test key first")
    if not re.fullmatch(r"[a-zA-Z0-9_.-]{1,128}", args.event_id):
        parser.error("Use a simple alphanumeric event ID with optional dots, hyphens or underscores")
    if not re.fullmatch(r"(0|[1-9][0-9]{0,11})(\.[0-9]{1,2})?", args.amount) or not args.amount.strip("0."):
        parser.error("Provide a positive amount with at most 12 whole digits and 2 decimal places")

    # Preserve the decimal as a JSON number without a float conversion.
    body = (f'{{"id":"{args.event_id}","type":"payment.succeeded",'
            f'"data":{{"order_id":"{args.order_id}","amount":{args.amount}}}}}').encode("utf-8")
    timestamp = str(int(time.time()))
    digest = hmac.digest(secret.encode("utf-8"), timestamp.encode("ascii") + b"." + body, "sha256")
    signature = f"t={timestamp},v1={digest.hex()}"
    if not args.send:
        print("X-Signature:", signature)
        print(body.decode("utf-8"), end="")
        return

    port = local_port(parser, args.port)
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    try:
        connection.request("POST", "/api/payments/webhook", body,
                           {"Content-Type": "application/json", "X-Signature": signature})
        response = connection.getresponse()
        print(response.status, response.read().decode("utf-8"))
        if response.status != 200:
            raise SystemExit(1)
    finally:
        connection.close()


if __name__ == "__main__":
    main()
