"""Controlled receiver for the isolated benchmark; record side effects before responding."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
import time

LEDGER = '/evidence/receiver.jsonl'


def record(value):
    descriptor = os.open(LEDGER, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o644)
    try:
        os.write(descriptor, (json.dumps(value) + '\n').encode())
    finally:
        os.close(descriptor)


class Receiver(BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200 if self.path == '/health' else 404)
        self.end_headers()

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get('Content-Length', 0)))
        if not self.headers.get('webhook-signature'):
            self.send_response(400)
            self.end_headers()
            return
        # One append models the external side effect. A repeated delivery remains visible.
        delivery_id = self.headers.get('webhook-id')
        event_id = self.headers.get('X-Barb-Relay-Event-Id')
        record({'kind': 'accepted', 'at': time.time(), 'delivery': delivery_id,
                'event': event_id, 'bytes': len(body), 'path': self.path})
        try:
            delay_ms = int(self.path.strip('/').split('/')[0])
        except ValueError:
            delay_ms = 0
        time.sleep(min(max(delay_ms, 0), 10000) / 1000)
        try:
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b'{"received":true}')
            record({'kind': 'responded', 'at': time.time(), 'delivery': delivery_id, 'event': event_id})
        except (BrokenPipeError, ConnectionResetError):
            pass

    def log_message(self, *_arguments):
        pass


ThreadingHTTPServer(('127.0.0.1', 19093), Receiver).serve_forever()
