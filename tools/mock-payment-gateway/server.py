import argparse
import json
import threading
import time
import uuid

from decimal import Decimal, InvalidOperation
from http.server import BaseHTTPRequestHandler
from http.server import ThreadingHTTPServer
from urllib.parse import urlparse


# ====================================================
# MOCK GATEWAY STATE
# ====================================================

LOCK = threading.Lock()

STATE = {
    "mode": "SUCCESS",
    "delaySeconds": 5,
    "requests": 0,
    "charges": 0,
    "duplicates": 0,
    "lookups": 0,
    "transactions": {}
}

VALID_MODES = {
    "SUCCESS",
    "DECLINED",
    "TIMEOUT",
    "ERROR",
    "UNAVAILABLE",
    "INVALID_RESPONSE"
}


# ====================================================
# HTTP HANDLER
# ====================================================

class PaymentGatewayHandler(BaseHTTPRequestHandler):

    def send_json(self, status_code, body):

        payload = json.dumps(body).encode("utf-8")

        try:

            self.send_response(status_code)

            self.send_header(
                "Content-Type",
                "application/json"
            )

            self.send_header(
                "Content-Length",
                str(len(payload))
            )

            self.end_headers()

            self.wfile.write(payload)

        except (
            BrokenPipeError,
            ConnectionResetError
        ):

            # The HTTP client may have timed out
            # before the gateway finished processing.
            print(
                "[GATEWAY] Client disconnected "
                "before receiving response"
            )

    def read_json(self):
        # Java HTTP clients may stream JSON using chunked transfer encoding.
        # Bound both framing metadata and decoded body size for this local mock.
        limit = 65536
        encoding = self.headers.get("Transfer-Encoding", "").strip().lower()
        lengths = self.headers.get_all("Content-Length", [])
        if encoding:
            if encoding != "chunked" or lengths:
                raise ValueError("Unsupported or ambiguous request framing")
            chunks = bytearray()
            while True:
                line = self.rfile.readline(1025)
                if len(line) > 1024 or not line.endswith(b"\r\n"):
                    raise ValueError("Invalid chunk header")
                size_text = line[:-2].split(b";", 1)[0]
                if not size_text or any(c not in b"0123456789abcdefABCDEF" for c in size_text):
                    raise ValueError("Invalid chunk size")
                size = int(size_text, 16)
                if size == 0:
                    # Consume bounded trailers and the final empty line.
                    trailer_bytes = 0
                    while True:
                        trailer = self.rfile.readline(1025)
                        trailer_bytes += len(trailer)
                        if (len(trailer) > 1024 or trailer_bytes > 8192
                                or not trailer.endswith(b"\r\n")):
                            raise ValueError("Invalid chunk trailers")
                        if trailer == b"\r\n":
                            break
                    break
                if size > limit - len(chunks):
                    raise ValueError("Request body too large")
                chunk = self.rfile.read(size)
                if len(chunk) != size or self.rfile.read(2) != b"\r\n":
                    raise ValueError("Incomplete chunk")
                chunks.extend(chunk)
            raw = bytes(chunks)
        else:
            if len(lengths) != 1 or not lengths[0].isascii() or not lengths[0].isdigit():
                raise ValueError("Invalid Content-Length")
            length = int(lengths[0])
            if not 0 < length <= limit:
                raise ValueError("Invalid request body length")
            raw = self.rfile.read(length)
            if len(raw) != length:
                raise ValueError("Incomplete request body")
        if not raw:
            raise ValueError("Empty request body")
        return json.loads(raw.decode("utf-8"), parse_float=Decimal)

    # ================================================
    # POST ROUTES
    # ================================================

    def do_POST(self):

        path = urlparse(self.path).path

        if path == "/payments":

            self.handle_payment()

        elif path == "/admin/mode":

            self.handle_mode_change()

        elif path == "/admin/reset":

            self.handle_reset()

        else:

            self.send_json(
                404,
                {"error": "NOT_FOUND"}
            )

    # ================================================
    # GET ROUTES
    # ================================================

    def do_GET(self):

        path = urlparse(self.path).path

        if path == "/health":

            self.send_json(
                200,
                {"status": "UP"}
            )

        elif path == "/payments/status":

            self.handle_lookup()

        elif path == "/admin/stats":

            self.handle_stats()

        else:

            self.send_json(
                404,
                {"error": "NOT_FOUND"}
            )

    # ================================================
    # CHARGE PAYMENT
    # ================================================

    def handle_payment(self):
        print("[GATEWAY] POST /payments framing: "
              f"Content-Length={self.headers.get('Content-Length', 'absent')}, "
              f"Transfer-Encoding={self.headers.get('Transfer-Encoding', 'absent')}",
              flush=True)

        key = self.headers.get(
            "Idempotency-Key"
        )

        if not key or not key.strip():

            self.send_json(
                400,
                {"error": "IDEMPOTENCY_KEY_REQUIRED"}
            )

            return

        try:

            body = self.read_json()

            payment_id = str(
                uuid.UUID(body["paymentId"])
            )

            order_id = str(
                uuid.UUID(body["orderId"])
            )

            amount = Decimal(
                str(body["amount"])
            )

            currency = body["currency"]

            if (
                not amount.is_finite()
                or amount <= 0
                or currency != "VND"
            ):

                raise ValueError(
                    "Invalid amount or currency"
                )

        except (
            ValueError,
            KeyError,
            TypeError,
            InvalidOperation
        ) as exc:

            print(f"[GATEWAY] Invalid payment request: {type(exc).__name__}", flush=True)
            self.send_json(
                400,
                {"error": "INVALID_PAYMENT_REQUEST"}
            )

            return

        # The same idempotency key must always
        # refer to the same payment parameters.
        fingerprint = (
            payment_id,
            order_id,
            amount,
            currency
        )

        delay = 0

        # The critical section makes checking the
        # idempotency key and recording a charge atomic
        # within this mock gateway process.
        with LOCK:

            STATE["requests"] += 1

            existing = STATE["transactions"].get(key)

            if existing is not None:

                if existing["fingerprint"] != fingerprint:

                    code = 409

                    response = {
                        "error": "IDEMPOTENCY_KEY_CONFLICT"
                    }

                else:

                    STATE["duplicates"] += 1

                    code = 200

                    response = existing["response"]

            else:

                mode = STATE["mode"]

                if mode == "ERROR":

                    code = 500

                    response = {
                        "error": "INTERNAL_SERVER_ERROR"
                    }

                elif mode == "UNAVAILABLE":

                    code = 503

                    response = {
                        "error": "SERVICE_UNAVAILABLE"
                    }

                elif mode == "INVALID_RESPONSE":

                    code = 200

                    response = {
                        "unexpectedField": "invalid"
                    }

                elif mode == "DECLINED":

                    code = 200

                    response = {
                        "status": "FAILED",
                        "transactionId": None,
                        "reason": "INSUFFICIENT_FUNDS"
                    }

                    STATE["transactions"][key] = {
                        "fingerprint": fingerprint,
                        "response": response
                    }

                else:

                    code = 200

                    transaction_id = (
                        "GW-" + str(uuid.uuid4())
                    )

                    response = {
                        "status": "SUCCEEDED",
                        "transactionId": transaction_id,
                        "reason": None
                    }

                    # Record the charge BEFORE returning
                    # the HTTP response.
                    STATE["charges"] += 1

                    STATE["transactions"][key] = {
                        "fingerprint": fingerprint,
                        "response": response
                    }

                    if mode == "TIMEOUT":

                        delay = STATE["delaySeconds"]

        # Never hold the lock while sleeping or
        # performing network output.
        if delay > 0:

            print(
                "[GATEWAY] Payment recorded. "
                f"Delaying response by {delay}s"
            )

            time.sleep(delay)

        self.send_json(
            code,
            response
        )

    # ================================================
    # RECONCILIATION
    # ================================================

    def handle_lookup(self):

        key = self.headers.get(
            "Idempotency-Key"
        )

        if not key:

            self.send_json(
                400,
                {"error": "IDEMPOTENCY_KEY_REQUIRED"}
            )

            return

        with LOCK:

            STATE["lookups"] += 1

            mode = STATE["mode"]

            existing = STATE["transactions"].get(key)

        if mode == "ERROR":

            self.send_json(
                500,
                {"error": "INTERNAL_SERVER_ERROR"}
            )

        elif mode == "UNAVAILABLE":

            self.send_json(
                503,
                {"error": "SERVICE_UNAVAILABLE"}
            )

        elif existing is None:

            self.send_json(
                404,
                {"error": "TRANSACTION_NOT_FOUND"}
            )

        else:

            self.send_json(
                200,
                existing["response"]
            )

    # ================================================
    # ADMIN OPERATIONS
    # ================================================

    def handle_mode_change(self):

        try:

            body = self.read_json()

            mode = body["mode"]

            delay = float(
                body.get("delaySeconds", 5)
            )

            if (
                mode not in VALID_MODES
                or not 0 <= delay <= 60
            ):

                raise ValueError(
                    "Invalid gateway mode"
                )

        except (
            ValueError,
            KeyError,
            TypeError,
            OverflowError
        ):

            self.send_json(
                400,
                {"error": "INVALID_MODE"}
            )

            return

        with LOCK:

            STATE["mode"] = mode

            STATE["delaySeconds"] = delay

        self.send_json(
            200,
            {
                "mode": mode,
                "delaySeconds": delay
            }
        )

    def handle_stats(self):

        with LOCK:

            response = {
                "mode": STATE["mode"],
                "requests": STATE["requests"],
                "charges": STATE["charges"],
                "duplicates": STATE["duplicates"],
                "lookups": STATE["lookups"],
                "storedTransactions": len(
                    STATE["transactions"]
                )
            }

        self.send_json(
            200,
            response
        )

    def handle_reset(self):

        with LOCK:

            STATE["mode"] = "SUCCESS"
            STATE["delaySeconds"] = 5
            STATE["requests"] = 0
            STATE["charges"] = 0
            STATE["duplicates"] = 0
            STATE["lookups"] = 0
            STATE["transactions"].clear()

        self.send_json(
            200,
            {"status": "RESET"}
        )


# ====================================================
# SERVER STARTUP
# ====================================================

def main():

    parser = argparse.ArgumentParser()

    parser.add_argument(
        "--port",
        type=int,
        default=8089
    )

    args = parser.parse_args()

    server = ThreadingHTTPServer(
        ("127.0.0.1", args.port),
        PaymentGatewayHandler
    )

    print("=" * 48)
    print("FLASHCOMMERCE MOCK PAYMENT GATEWAY")
    print("=" * 48)

    print(
        f"URL: http://127.0.0.1:{args.port}"
    )

    print("Mode: SUCCESS")
    print("Press Ctrl+C to stop")
    print("=" * 48)

    try:

        server.serve_forever()

    except KeyboardInterrupt:

        print("\nStopping payment gateway...")

    finally:

        server.server_close()


if __name__ == "__main__":

    main()
