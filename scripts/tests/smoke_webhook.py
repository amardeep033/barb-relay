"""Controlled receiver for smoke tests and opt-in local request inspection."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
import threading
import time
from datetime import datetime, timezone
from urllib.parse import urlsplit

PRINT_REQUESTS = os.environ.get("WEBHOOK_PRINT_REQUESTS") == "true"
OUTPUT_LOCK = threading.Lock()
SLOW_STARTED = threading.Event()


class Receiver(BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200 if self.path == '/health' or self.path == '/slow-started' and SLOW_STARTED.is_set() else 404)
        self.end_headers()

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get('Content-Length', '0')))
        signed = bool(self.headers.get('webhook-signature'))
        attempt = int(self.headers.get('X-Barb-Relay-Attempt', '1'))
        fails = self.path == '/always-fail' or (self.path == '/retry-twice' and attempt < 3)
        status = 400 if not signed else 503 if fails else 200
        if PRINT_REQUESTS:
            # Local inspection is opt-in; CI stays quiet and credentials/signatures are omitted.
            truncated = len(body) > 4096
            preview = body[:4096].decode('utf-8', errors='replace')
            try:
                payload = json.loads(preview) if not truncated else preview
            except ValueError:
                payload = preview
            received = {
                'received_at': datetime.now(timezone.utc).isoformat(),
                'path': urlsplit(self.path).path,
                'event_id': self.headers.get('X-Barb-Relay-Event-Id'),
                'delivery_id': self.headers.get('webhook-id'),
                'attempt': attempt,
                'response_status': status,
                'payload': payload,
                'payload_truncated': truncated,
            }
            with OUTPUT_LOCK:
                print(json.dumps(received, indent=2, ensure_ascii=True), flush=True)
        if self.path == '/slow':
            SLOW_STARTED.set()
            time.sleep(12)
        self.send_response(status)
        self.end_headers()
        self.wfile.write(b'{"received":true}')

    def log_message(self, *_arguments):
        pass


servers = [ThreadingHTTPServer(('127.0.0.1', port), Receiver) for port in (19093, 19094)]
for server in servers:
    threading.Thread(target=server.serve_forever, daemon=True).start()
threading.Event().wait()
