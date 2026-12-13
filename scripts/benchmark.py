#!/usr/bin/env python3
"""Run six bounded benchmarks in a disposable Compose project; never use deployment data.

Requires Docker/Compose, OpenSSL and existing application images (--tag local by default).
Results and raw observations go to .local/benchmarks/<run>/; no production secrets are read.
"""
import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import hashlib
import http.cookiejar
import json
import math
import os
from pathlib import Path
import platform
import re
import secrets
import signal
import ssl
import subprocess
import tempfile
import threading
import time
import urllib.error
import urllib.request
import uuid

from container_smoke import certificate

ROOT = Path(__file__).resolve().parents[1]


def percentiles(values):
    ordered = sorted(values)
    if not ordered:
        return None
    return {label: round(ordered[max(0, math.ceil(fraction * len(ordered)) - 1)], 3)
            for label, fraction in [('p50', .50), ('p95', .95), ('p99', .99)]}


def run_command(command, **options):
    return subprocess.run(command, check=True, timeout=options.pop('timeout', 45), **options)


class Benchmark:
    def __init__(self, args, directory, output):
        self.args, self.directory, self.output = args, directory, output
        self.project = 'barb-relay-bench-' + uuid.uuid4().hex[:12]
        self.log = (output / 'operations.log').open('w')
        self.ledger = directory / 'evidence'
        self.ledger.mkdir()
        self.receivers = []
        self.samples, self.errors = [], []
        self.phase = 'setup'
        self.stop_monitor = threading.Event()
        self.requests = []
        self.results = []
        self.completions = {}
        self.containers = []
        self.setup_files()

    def setup_files(self):
        import base64
        for name in ('signing', 'auth', 'internal', 'grafana-admin'):
            encoder = base64.b64encode if name in ('signing', 'auth') else base64.urlsafe_b64encode
            path = self.directory / (name + '.key')
            path.write_text(encoder(os.urandom(32)).decode() + '\n')
            path.chmod(0o644)
        certificate(self.directory, 'grpc', 'delivery')
        certificate(self.directory, 'public', 'localhost')
        self.settings = {'DOMAIN_NAME': 'localhost', 'POSTGRES_DB': 'barbrelay', 'POSTGRES_USER': 'benchmark',
            'POSTGRES_PASSWORD': secrets.token_urlsafe(32), 'RABBITMQ_USERNAME': 'benchmark',
            'RABBITMQ_PASSWORD': secrets.token_urlsafe(32), 'REDIS_PASSWORD': secrets.token_urlsafe(32),
            'IMAGE_TAG': self.args.tag, 'IMAGE_REPOSITORY_PREFIX': '', 'COMPOSE_PROFILES': '',
            'OTEL_JAVAAGENT_ENABLED': 'false', 'OTEL_LOGS_EXPORTER': 'none',
            'OTEL_TRACES_EXPORTER': 'none', 'OTEL_METRICS_EXPORTER': 'none'}
        for variable, filename in [('SIGNING_KEY_FILE', 'signing.key'), ('AUTH_KEY_FILE', 'auth.key'),
                ('INTERNAL_KEY_FILE', 'internal.key'), ('GRAFANA_ADMIN_PASSWORD_FILE', 'grafana-admin.key'),
                ('GRPC_CERTIFICATE_FILE', 'grpc.crt'), ('GRPC_PRIVATE_KEY_FILE', 'grpc.key'),
                ('TLS_CERTIFICATE_FILE', 'public.crt'), ('TLS_PRIVATE_KEY_FILE', 'public.key')]:
            self.settings[variable] = str(self.directory / filename)
        environment_file = self.directory / '.env'
        environment_file.write_text(''.join(key + '=' + value + '\n' for key, value in self.settings.items()))
        override = self.directory / 'benchmark.yml'
        override.write_text('''services:
  nginx:
    ports: !override ["127.0.0.1::443"]
  rabbitmq:
    ports: !override ["127.0.0.1::15672"]
  core:
    environment:
      WEBHOOK_ALLOW_LOOPBACK: "true"
      INGESTION_RATE_PER_SECOND: "100000"
      INGESTION_RATE_BURST_SECONDS: "1"
  delivery:
    environment:
      WEBHOOK_ALLOW_LOOPBACK: "true"
''')
        self.environment = {**os.environ, **self.settings}
        self.command = ['docker', 'compose', '--env-file', str(environment_file), '-p', self.project,
                        '-f', str(ROOT / 'infra/compose.yml'), '-f', str(ROOT / 'infra/compose.prod.yml'),
                        '-f', str(override)]

    def compose(self, *parts, capture=False, timeout=45):
        result = run_command(self.command + list(parts), env=self.environment, cwd=ROOT, timeout=timeout,
                             stdout=subprocess.PIPE if capture else self.log,
                             stderr=subprocess.PIPE if capture else self.log, text=True)
        return result.stdout.strip() if capture else None

    def sql(self, query):
        text = self.compose('exec', '-T', 'postgres', 'psql', '-U', 'benchmark', '-d', 'barbrelay',
                            '-At', '-v', 'ON_ERROR_STOP=1', '-c', query, capture=True)
        return json.loads(text) if text else None

    def api(self, method, path, body=None, expected=200):
        headers = {'Content-Type': 'application/json'}
        if method not in ('GET', 'HEAD'):
            csrf = self.api('GET', '/api/v1/auth/csrf')
            headers[csrf['headerName']] = csrf['token']
        request = urllib.request.Request(self.address + path, method=method, headers=headers,
                    data=None if body is None else json.dumps(body).encode())
        try:
            response = self.opener.open(request, timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            raw = response.read()
            if response.status != expected:
                raise RuntimeError(f'Configuration API {method} {path}: {response.status}, {raw[:300]!r}')
            return json.loads(raw) if raw else None

    def start(self):
        self.compose('up', '-d', '--no-build', '--wait', '--wait-timeout', '240', timeout=300)
        self.address = 'https://localhost:' + self.compose('port', 'nginx', '443', capture=True).rsplit(':', 1)[1]
        self.rabbit_address = 'http://' + self.compose('port', 'rabbitmq', '15672', capture=True)
        self.context = ssl.create_default_context(cafile=str(self.directory / 'public.crt'))
        cookies = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies),
                            urllib.request.HTTPSHandler(context=self.context))
        self.set_receivers()
        self.containers = self.compose('ps', '-q', capture=True).splitlines()
        user = self.api('POST', '/api/v1/users', {'name': 'Benchmark', 'companyName': 'Disposable benchmark',
                 'email': uuid.uuid4().hex + '@example.com', 'password': secrets.token_urlsafe(24)}, 201)
        application = self.api('POST', '/api/v1/users/' + user['id'] + '/applications', {'name': 'Benchmark'}, 201)
        self.root = '/api/v1/applications/' + application['id']
        self.application = application['id']
        self.api_key = self.api('POST', self.root + '/api-keys', {'name': 'Disposable benchmark'}, 201)['secret']
        self.monitor_thread = threading.Thread(target=self.monitor, daemon=True)
        self.stats_thread = threading.Thread(target=self.monitor_stats, daemon=True)
        self.monitor_thread.start()
        self.stats_thread.start()

    def set_receivers(self):
        for receiver in self.receivers:
            subprocess.run(['docker', 'rm', '-f', receiver], stdout=self.log, stderr=self.log, timeout=30)
        self.receivers = []
        workers = self.compose('ps', '-q', 'delivery', capture=True).splitlines()
        for index, worker in enumerate(workers):
            name = self.project + '-receiver-' + str(index)
            self.receivers.append(name)
            run_command(['docker', 'run', '-d', '--name', name, '--network', 'container:' + worker,
                         '--cpus', '.5', '--memory', '128m',
                         '-v', str(ROOT / 'scripts/tests/benchmark_webhook.py') + ':/receiver.py:ro',
                         '-v', str(self.ledger) + ':/evidence', 'python:3.13-alpine',
                         'python', '-u', '/receiver.py'], stdout=self.log, stderr=self.log)
            for retry in range(30):
                check = subprocess.run(['docker', 'exec', name, 'python', '-c',
                         "import urllib.request; urllib.request.urlopen('http://127.0.0.1:19093/health',timeout=2)"],
                         stdout=self.log, stderr=self.log, timeout=5)
                if check.returncode == 0:
                    break
                time.sleep(.25)
            else:
                raise RuntimeError('Controlled receiver did not start')

    def scale(self, count):
        self.phase = 'scale-transition'
        self.compose('up', '-d', '--no-deps', '--no-build', '--scale', 'delivery=' + str(count),
                     '--wait', '--wait-timeout', '180', 'delivery', timeout=220)
        self.set_receivers()
        self.containers = self.compose('ps', '-q', capture=True).splitlines()

    def ledger_rows(self):
        path = self.ledger / 'receiver.jsonl'
        rows = []
        if path.exists():
            for line in path.read_text().splitlines():
                try:
                    rows.append(json.loads(line))
                except json.JSONDecodeError:
                    pass
        return rows

    def snapshot(self):
        return self.sql("""SELECT json_build_object(
          'accepted', (SELECT count(*) FROM barb_relay_core.received_events),
          'terminal', (SELECT count(*) FROM barb_relay_core.delivery_projections WHERE status<>'PENDING'),
          'pending', (SELECT count(*) FROM barb_relay_core.delivery_projections WHERE status='PENDING'),
          'core_outbox', (SELECT count(*) FROM barb_relay_core.outbox_messages WHERE published_at IS NULL),
          'delivery_outbox', (SELECT count(*) FROM barb_relay_delivery.outbox_messages WHERE published_at IS NULL),
          'connections', (SELECT count(*) FROM pg_stat_activity WHERE backend_type='client backend' AND pid<>pg_backend_pid()),
          'active_connections', (SELECT count(*) FROM pg_stat_activity WHERE backend_type='client backend' AND pid<>pg_backend_pid() AND state='active'),
          'idle_in_transaction', (SELECT count(*) FROM pg_stat_activity WHERE pid<>pg_backend_pid() AND state='idle in transaction'),
          'old_transactions', (SELECT count(*) FROM pg_stat_activity WHERE pid<>pg_backend_pid() AND xact_start<clock_timestamp()-interval '1 second'))""")

    def monitor(self):
        import base64
        authorization = base64.b64encode(('benchmark:' + self.settings['RABBITMQ_PASSWORD']).encode()).decode()
        while not self.stop_monitor.is_set():
            begin = time.monotonic()
            sample = {'at': time.time(), 'phase': self.phase}
            try:
                sample.update(self.snapshot())
                request = urllib.request.Request(self.rabbit_address + '/api/queues/%2F',
                                                headers={'Authorization': 'Basic ' + authorization})
                with urllib.request.urlopen(request, timeout=3) as response:
                    queues = json.load(response)
                sample['queues'] = {row['name']: {'ready': row.get('messages_ready', 0),
                    'unacknowledged': row.get('messages_unacknowledged', 0)} for row in queues}
            except Exception as error:
                sample['error'] = type(error).__name__
            self.samples.append(sample)
            self.stop_monitor.wait(max(0, 1 - (time.monotonic() - begin)))

    def monitor_stats(self):
        while not self.stop_monitor.is_set():
            phase, at = self.phase, time.time()
            try:
                result = run_command(['docker', 'stats', '--no-stream', '--format', '{{json .}}',
                                     *self.containers], capture_output=True, text=True, timeout=12)
                rows = [json.loads(line) for line in result.stdout.splitlines() if line]
                self.samples.append({'at': at, 'phase': phase, 'stats': rows})
            except Exception as error:
                self.errors.append({'phase': phase, 'monitor': 'stats', 'error': type(error).__name__})
            self.stop_monitor.wait(3)

    def prepare(self, name, delay_ms, fanout):
        kind = 'bench.' + name.replace('_', '.')
        event_type = self.api('POST', self.root + '/event-types', {'name': kind}, 201)
        if fanout:
            self.api('POST', self.root + '/endpoints', {'name': name,
                'url': f'http://127.0.0.1:19093/{delay_ms}/{name}', 'eventTypeIds': [event_type['id']],
                'configuration': {'enabled': True, 'rateLimitPerSecond': 100000,
                    'concurrencyLimit': 1000, 'timeoutMs': 10000, 'maxAttempts': 3}}, 201)
        return kind

    def post_event(self, kind, index, name):
        body = json.dumps({'eventType': kind, 'payload': {'benchmark': name, 'index': index,
                                                       'padding': 'x' * 256}}, separators=(',', ':')).encode()
        begin, wall = time.monotonic(), time.time()
        row = {'phase': name, 'index': index, 'started_at': wall, 'body_bytes': len(body)}
        request = urllib.request.Request(self.address + self.root + '/events', method='POST', data=body,
            headers={'Content-Type': 'application/json', 'X-API-Key': self.api_key,
                     'Idempotency-Key': name + '-' + str(index)})
        try:
            with urllib.request.urlopen(request, context=self.context, timeout=30) as response:
                receipt = json.load(response)
                row.update(status=response.status, event=receipt['id'], deliveries=receipt['deliveryCount'])
        except urllib.error.HTTPError as error:
            row.update(status=error.code)
            error.close()
        except Exception as error:
            row.update(status=0, error=type(error).__name__)
        row.update(duration_ms=(time.monotonic() - begin) * 1000, finished_at=time.time())
        return row

    def projections(self, kind):
        # The event-type name is generated locally, never user-provided SQL.
        return self.sql("SELECT coalesce(json_agg(row_to_json(rows)), '[]'::json) FROM ("
            "SELECT p.id::text,p.event_id::text,p.status,p.attempt_count,"
            "extract(epoch from d.finalized_at) AS finalized_at "
            "FROM barb_relay_core.delivery_projections p JOIN barb_relay_core.received_events e ON e.id=p.event_id "
            "LEFT JOIN barb_relay_delivery.deliveries d ON d.id=p.id WHERE e.event_type='" + kind + "') rows")

    def observe_completion(self, kind, stop, observations):
        while not stop.is_set():
            try:
                now_rows = self.projections(kind)
                observed = time.time()
                for row in now_rows:
                    if row['status'] != 'PENDING' and row['id'] not in observations:
                        observations[row['id']] = {**row, 'observed_at': observed}
            except Exception as error:
                self.errors.append({'phase': self.phase, 'monitor': 'completion', 'error': type(error).__name__})
            stop.wait(.25)

    def workload(self, name, count, concurrency, delay_ms=0, fanout=True, crash=False):
        kind = self.prepare(name, delay_ms, fanout)
        observations, stopped = {}, threading.Event()
        observer = threading.Thread(target=self.observe_completion, args=(kind, stopped, observations), daemon=True)
        self.phase = name
        observer.start()
        started, begin = time.time(), time.monotonic()
        crash_result = {}
        try:
            with ThreadPoolExecutor(max_workers=concurrency) as pool:
                futures = [pool.submit(self.post_event, kind, index, name) for index in range(count)]
                requests = [future.result(timeout=45) for future in futures]
            submitted_at, submitted_mono = time.time(), time.monotonic()
            accepted = [row for row in requests if row.get('status') == 202]
            expected = sum(row['deliveries'] for row in accepted)
            if crash and expected:
                deadline = time.monotonic() + 30
                event_ids = {row['event'] for row in accepted}
                while time.monotonic() < deadline:
                    seen = [row for row in self.ledger_rows() if row['kind'] == 'accepted' and row['event'] in event_ids]
                    if seen:
                        break
                    time.sleep(.05)
                else:
                    raise RuntimeError('No in-flight receiver request before crash deadline')
                killed_at = time.time()
                self.compose('kill', '-s', 'SIGKILL', 'delivery')
                # Keep the independent receiver alive long enough to finish its external side effect.
                time.sleep(4)
                before = self.projections(kind)
                crash_result.update(killed_at=killed_at, receiver_accepts_at_kill=len(seen),
                                    persisted_attempts_after_kill=sum(row['attempt_count'] for row in before))
                # Production restart policy may already restart SIGKILL'ed containers; use stop/start
                # after observing that automatic recovery, then explicitly restore receiver namespaces.
                self.compose('start', 'delivery')
                self.set_receivers()
                crash_result['restart_requested_at'] = time.time()
                self.containers = self.compose('ps', '-q', capture=True).splitlines()
            deadline = time.monotonic() + (240 if crash else 100)
            while expected and len(observations) < expected and time.monotonic() < deadline:
                time.sleep(.2)
            ended, duration = time.time(), time.monotonic() - begin
        finally:
            stopped.set()
            observer.join(timeout=12)
        final = self.projections(kind)
        by_event = {row['event']: row for row in accepted}
        accepted_ids = set(by_event)
        receiver = [row for row in self.ledger_rows() if row['kind'] == 'accepted' and row['event'] in accepted_ids]
        counts = Counter(row['delivery'] for row in receiver)
        latency = [(row['observed_at'] - by_event[row['event_id']]['started_at']) * 1000
                   for row in observations.values() if row['event_id'] in by_event]
        phase_samples = [row for row in self.samples if row['phase'] == name]
        summary = {'name': name, 'count': count, 'client_concurrency': concurrency, 'delivery_instances': len(self.receivers), 'receiver_delay_ms': delay_ms,
            'fanout': int(fanout), 'started_at': started, 'ended_at': ended, 'submission_seconds': submitted_mono - begin,
            'accepted': len(accepted), 'http_statuses': dict(Counter(row['status'] for row in requests)),
            'ingestion_per_second': len(accepted) / (submitted_mono - begin),
            'ingestion_latency_ms': percentiles([row['duration_ms'] for row in requests]),
            'expected_deliveries': expected, 'statuses': dict(Counter(row['status'] for row in final)),
            'observed_terminal': len(observations), 'completion_observed_latency_ms': percentiles(latency),
            'completion_window_seconds': duration, 'completion_per_second': len(observations) / duration if fanout else None,
            'drain_after_submission_seconds': max(0, max((row['observed_at'] for row in observations.values()), default=submitted_at) - submitted_at),
            'receiver_requests': len(receiver), 'unique_receiver_deliveries': len(counts),
            'duplicate_receiver_requests': sum(value - 1 for value in counts.values()),
            'persisted_attempts': sum(row['attempt_count'] for row in final),
            'peak_pending_sampled': max((row.get('pending', 0) for row in phase_samples), default=0),
            'peak_database_connections': max((row.get('connections', 0) for row in phase_samples), default=0),
            'peak_idle_in_transaction': max((row.get('idle_in_transaction', 0) for row in phase_samples), default=0),
            'peak_old_transactions': max((row.get('old_transactions', 0) for row in phase_samples), default=0),
            'crash': crash_result}
        if crash_result:
            crash_result['recovery_seconds_after_kill'] = max((row['observed_at'] for row in observations.values()), default=ended) - crash_result['killed_at']
        self.completions[name] = list(observations.values())
        self.requests.extend(requests)
        self.results.append(summary)
        self.save()
        print(json.dumps(summary), flush=True)
        self.phase = 'between-runs'
        if len(accepted) != count or (fanout and (len(observations) != expected or any(row['status'] != 'SUCCEEDED' for row in final))):
            raise RuntimeError(name + ': bounded workload did not complete successfully; partial results saved')
        return summary

    def save(self):
        for filename, value in [('results.json', self.results), ('samples.json', self.samples),
                                ('requests.json', self.requests), ('completions.json', self.completions), ('monitor-errors.json', self.errors)]:
            (self.output / filename).write_text(json.dumps(value, indent=2))
        source = self.ledger / 'receiver.jsonl'
        if source.exists():
            (self.output / 'receiver.jsonl').write_bytes(source.read_bytes())

    def metadata(self):
        def command(*args):
            result = subprocess.run(list(args), capture_output=True, text=True, timeout=30)
            return result.stdout.strip() if result.returncode == 0 else None
        source_files = command('git', 'ls-files', '--cached').splitlines()
        digest = hashlib.sha256()
        manifest = {}
        for name in sorted(set(source_files + ['scripts/benchmark.py', 'scripts/tests/benchmark_webhook.py'])):
            path = ROOT / name
            if path.is_file() and not name.startswith(('rough/', '.local/')):
                value = hashlib.sha256(path.read_bytes()).hexdigest()
                manifest[name] = value
                digest.update((name + '\0' + value + '\n').encode())
        (self.output / 'source-manifest.json').write_text(json.dumps(manifest, indent=2))
        metadata = {'recorded_at': datetime.now(timezone.utc).isoformat(), 'project': self.project,
            'commit': command('git', 'rev-parse', '--verify', 'HEAD'), 'source_manifest_sha256': digest.hexdigest(),
            'platform': platform.platform(), 'lscpu': command('lscpu'), 'memory': command('free', '-b'),
            'docker': command('docker', 'version', '--format', '{{json .}}'), 'compose': command('docker', 'compose', 'version'),
            'tag': self.args.tag, 'repetitions': self.args.repetitions, 'containers': [], 'images': {}}
        for name in ('core', 'delivery', 'ui'):
            metadata['images'][name] = json.loads(command('docker', 'image', 'inspect', 'barb-relay-' + name + ':' + self.args.tag))[0]['Id']
        for identifier in self.containers:
            details = json.loads(command('docker', 'inspect', identifier))[0]
            metadata['containers'].append({'name': details['Name'], 'image': details['Image'],
                'memory_limit_bytes': details['HostConfig']['Memory'], 'nano_cpus': details['HostConfig']['NanoCpus']})
        metadata['java'] = subprocess.run(self.command + ['exec', '-T', 'core', 'java', '-version'],
            env=self.environment, capture_output=True, text=True, timeout=30).stderr.strip()
        (self.output / 'metadata.json').write_text(json.dumps(metadata, indent=2))

    def cleanup(self):
        self.stop_monitor.set()
        for thread in (getattr(self, 'monitor_thread', None), getattr(self, 'stats_thread', None)):
            if thread:
                thread.join(timeout=15)
        self.save()
        for receiver in self.receivers:
            subprocess.run(['docker', 'rm', '-f', receiver], stdout=self.log, stderr=self.log, timeout=30)
        self.compose('down', '--volumes', '--remove-orphans', timeout=100)
        self.log.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--tag', default='local')
    parser.add_argument('--repetitions', type=int, default=3, choices=range(1, 4))
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r'[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}', args.tag):
        parser.error('Invalid image tag')
    os.umask(0o077)
    output = args.output or ROOT / '.local/benchmarks' / datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ')
    output.mkdir(parents=True, exist_ok=False)
    print('Evidence directory: ' + str(output), flush=True)
    # SIGTERM follows the same cleanup path as Ctrl+C; Docker always gets an isolated project name.
    signal.signal(signal.SIGTERM, lambda *_: (_ for _ in ()).throw(KeyboardInterrupt()))
    with tempfile.TemporaryDirectory(prefix='barb-relay-bench-') as temporary:
        benchmark = Benchmark(args, Path(temporary), output)
        try:
            benchmark.start()
            benchmark.metadata()
            benchmark.workload('warmup_ingestion', 2000, 16, fanout=False)
            benchmark.workload('warmup', 300, 16)
            for repetition in range(1, args.repetitions + 1):
                benchmark.workload(f'ingestion_{repetition}', 600, 16, fanout=False)
                benchmark.workload(f'fast_{repetition}', 200, 16)
                benchmark.workload(f'slow_one_{repetition}', 200, 16, delay_ms=250)
            benchmark.scale(2)
            benchmark.workload('warmup_two', 300, 16, delay_ms=250)
            for repetition in range(1, args.repetitions + 1):
                benchmark.workload(f'slow_two_{repetition}', 200, 16, delay_ms=250)
            benchmark.scale(1)
            benchmark.workload('warmup_burst', 20, 4, delay_ms=250)
            benchmark.workload('burst', 300, 32, delay_ms=250)
            benchmark.workload('crash', 12, 4, delay_ms=3000, crash=True)
        finally:
            benchmark.cleanup()
    print('Benchmark complete; disposable resources removed.', flush=True)


if __name__ == '__main__':
    main()
