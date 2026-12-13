#!/usr/bin/env python3
"""Start a disposable production-shaped stack and verify HTTPS UI and two webhook deliveries."""
import argparse
import base64
import http.cookiejar
import json
import os
from pathlib import Path
import re
import secrets
import ssl
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[1]
REPORTS = ROOT / '.local/security/reports'


def certificate(directory, name, hostname):
    subprocess.run(['openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1',
                    '-subj', '/CN=' + hostname, '-addext', 'subjectAltName=DNS:' + hostname,
                    '-keyout', str(directory / (name + '.key')), '-out', str(directory / (name + '.crt'))],
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    for suffix in ('.key', '.crt'):
        (directory / (name + suffix)).chmod(0o644)


def verify(address, certificate_file, observability=None):
    cookies = http.cookiejar.CookieJar()
    opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies),
        urllib.request.HTTPSHandler(context=ssl.create_default_context(cafile=str(certificate_file))))

    def api(method, path, body=None, expected=200, headers=None):
        request_headers = {'Content-Type': 'application/json', **(headers or {})}
        if method not in ('GET', 'HEAD'):
            csrf = api('GET', '/api/v1/auth/csrf')
            request_headers[csrf['headerName']] = csrf['token']
        request = urllib.request.Request(address + path, method=method, headers=request_headers,
            data=json.dumps(body).encode() if body is not None else None)
        try:
            response = opener.open(request, timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            data = response.read()
            if response.status != expected:
                raise AssertionError(f'{method} {path}: expected {expected}, received {response.status}')
            return json.loads(data) if data else None

    for route in ('/', '/applications/client-route'):
        with opener.open(address + route, timeout=20) as response:
            assert response.status == 200 and b'<div id="root">' in response.read(), 'UI/SPA routing failed'
    user = api('POST', '/api/v1/users', {'name': 'Container smoke', 'companyName': 'Disposable smoke tenant',
        'email': 'smoke-' + uuid.uuid4().hex + '@example.com', 'password': secrets.token_urlsafe(24)}, 201)
    assert api('GET', '/api/v1/auth/me')['user']['id'] == user['id']
    assert any(cookie.name == 'ER_ACCESS' and cookie.secure for cookie in cookies), 'Secure session cookie missing'
    application = api('POST', '/api/v1/users/' + user['id'] + '/applications', {'name': 'Container smoke'}, 201)
    root = '/api/v1/applications/' + application['id']
    event_type = api('POST', root + '/event-types', {'name': 'container.checked'}, 201)
    for destination_number, port in enumerate((19093, 19094), 1):
        api('POST', root + '/endpoints', {'name': 'Destination ' + str(destination_number),
            'url': f'http://127.0.0.1:{port}/webhook', 'eventTypeIds': [event_type['id']]}, 201)
    body = {'eventType': 'container.checked', 'payload': {'smoke': True}}
    headers = {'Idempotency-Key': uuid.uuid4().hex}
    event = api('POST', root + '/events', body, 202, headers)
    assert event['deliveryCount'] == 2
    assert api('POST', root + '/events', body, 202, headers)['id'] == event['id'], 'Idempotency failed'
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        detail = api('GET', root + '/events/' + event['id'])
        if len(detail['deliveries']) == 2 and all(delivery['status'] == 'SUCCEEDED' for delivery in detail['deliveries']):
            break
        time.sleep(0.5)
    else:
        raise AssertionError('Both delivery branches did not complete before the smoke-test deadline')
    for delivery in detail['deliveries']:
        history = api('GET', root + '/deliveries/' + delivery['id'])
        assert len(history['attempts']) == 1, 'Happy path should finish on attempt one'
    if observability is not None:
        observability(api, root, event, detail)
    return {'https_ui': True, 'spa_fallback': True, 'secure_cookie': True, 'csrf_writes': True,
            'idempotency': True, 'deliveries_succeeded': 2, 'attempts_per_delivery': 1}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--tag', default='ci', help='Existing local image tag; this test never builds images')
    checks = parser.add_mutually_exclusive_group()
    checks.add_argument('--artifact-runtime', action='store_true', help='Verify compiled source-free production Compose and data-preserving redeployment')
    checks.add_argument('--observability', action='store_true', help='Also verify lifecycle logs, traces, finalization metrics and retry outcomes')
    checks.add_argument('--operations', action='store_true', help='Verify throttling, switches, graceful stop, backup restore and TLS installation')
    checks.add_argument('--status-updates', action='store_true', help='Verify pending attempt snapshots and gRPC repair with OTel off')
    checks.add_argument('--lifecycle', action='store_true', help='Verify cancellation, expiration, replay and cross-application isolation')
    arguments = parser.parse_args()
    if not re.fullmatch(r'[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}', arguments.tag):
        parser.error('Invalid image tag')
    os.umask(0o077)
    REPORTS.mkdir(parents=True, exist_ok=True)
    (REPORTS / 'container-smoke.json').unlink(missing_ok=True)
    if arguments.artifact_runtime:
        (REPORTS / 'artifact-runtime-smoke.json').unlink(missing_ok=True)
    if arguments.operations:
        (REPORTS / 'operations-smoke.json').unlink(missing_ok=True)
    if arguments.status_updates:
        (REPORTS / 'status-updates-smoke.json').unlink(missing_ok=True)
    if arguments.observability:
        (REPORTS / 'observability-smoke.json').unlink(missing_ok=True)
    if arguments.lifecycle:
        (REPORTS / 'lifecycle-smoke.json').unlink(missing_ok=True)
    project = 'barb-relay-smoke-' + uuid.uuid4().hex[:12]
    with tempfile.TemporaryDirectory(prefix=project + '-') as temporary:
        directory = Path(temporary)
        for name in ('signing', 'auth', 'internal', 'grafana-admin'):
            key = base64.urlsafe_b64encode(os.urandom(32)).decode()
            (directory / (name + '.key')).write_text(key + '\n')
            (directory / (name + '.key')).chmod(0o644)
        # Encryption/JWT readers expect the standard Base64 alphabet.
        for name in ('signing', 'auth'):
            (directory / (name + '.key')).write_text(base64.b64encode(os.urandom(32)).decode() + '\n')
        certificate(directory, 'grpc', 'delivery')
        certificate(directory, 'public', 'localhost')
        (directory / 'acme').mkdir()
        (directory / 'acme').chmod(0o755)
        settings = {'ACME_WEBROOT': str(directory / 'acme'), 'DOMAIN_NAME': 'localhost', 'POSTGRES_DB': 'barbrelay', 'POSTGRES_USER': 'smoke',
            'POSTGRES_PASSWORD': secrets.token_urlsafe(32), 'RABBITMQ_USERNAME': 'smoke',
            'RABBITMQ_PASSWORD': secrets.token_urlsafe(32), 'REDIS_PASSWORD': secrets.token_urlsafe(32),
            'IMAGE_TAG': arguments.tag, 'IMAGE_REPOSITORY_PREFIX': '', 'COMPOSE_PROFILES': '',
            'OTEL_JAVAAGENT_ENABLED': 'false', 'OTEL_LOGS_EXPORTER': 'none',
            'OTEL_TRACES_EXPORTER': 'none', 'OTEL_METRICS_EXPORTER': 'none'}
        if arguments.lifecycle:
            settings['DELIVERY_MAX_AGE_SECONDS'] = '10'
        if arguments.observability or arguments.lifecycle:
            settings.update(COMPOSE_PROFILES='observability', OTEL_JAVAAGENT_ENABLED='true',
                OTEL_LOGS_EXPORTER='otlp', OTEL_TRACES_EXPORTER='otlp', OTEL_METRICS_EXPORTER='otlp',
                OTEL_TRACES_SAMPLER='always_on', OTEL_METRIC_EXPORT_INTERVAL='1000')
        if arguments.operations:
            settings.update(REGISTRATION_RATE_LIMIT_REQUESTS='3', REGISTRATION_RATE_LIMIT_WINDOW_SECONDS='300')
        for variable, filename in [('SIGNING_KEY_FILE', 'signing.key'), ('AUTH_KEY_FILE', 'auth.key'),
                ('INTERNAL_KEY_FILE', 'internal.key'), ('GRAFANA_ADMIN_PASSWORD_FILE', 'grafana-admin.key'),
                ('GRPC_CERTIFICATE_FILE', 'grpc.crt'), ('GRPC_PRIVATE_KEY_FILE', 'grpc.key'),
                ('TLS_CERTIFICATE_FILE', 'public.crt'), ('TLS_PRIVATE_KEY_FILE', 'public.key')]:
            settings[variable] = str(directory / filename)
        environment_file = directory / '.env'
        environment_file.write_text(''.join(key + '=' + value + '\n' for key, value in settings.items()))
        override = directory / 'smoke.yml'
        override.write_text('''services:
  nginx:
    ports: !override ["127.0.0.1::443"]
  core:
    environment:
      WEBHOOK_ALLOW_LOOPBACK: "true"
      INGESTION_RATE_PER_SECOND: "100"
      RABBITMQ_RETRY_DELAY_MS: "1000"
  delivery:
    environment:
      WEBHOOK_ALLOW_LOOPBACK: "true"
      RABBITMQ_RETRY_DELAY_MS: "1000"
      APP_DELIVERY_EXPIRATION_POLL_MS: "500"
  webhook:
    image: python:3.13-alpine
    network_mode: service:delivery
    volumes:
      - ''' + json.dumps(str(ROOT / 'scripts/tests/smoke_webhook.py') + ':/receiver.py:ro') + '''
    command: [python, -u, /receiver.py]
    depends_on:
      delivery: {condition: service_healthy}
    healthcheck:
      test: [CMD, python, -c, "import urllib.request; [urllib.request.urlopen('http://127.0.0.1:'+str(port)+'/health') for port in (19093,19094)]"]
      interval: 2s
      timeout: 3s
      retries: 20
''')
        if arguments.lifecycle:
            override.write_text(override.read_text().replace('RABBITMQ_RETRY_DELAY_MS: "1000"', 'RABBITMQ_RETRY_DELAY_MS: "30000"'))
        if arguments.observability or arguments.lifecycle:
            with override.open('a') as config:
                config.write('''  collector:
    ports: !override []
  prometheus:
    ports: !override []
  grafana:
    ports: !override []
''')
        if arguments.status_updates:
            override.write_text(override.read_text().replace('INGESTION_RATE_PER_SECOND: "100"',
                'INGESTION_RATE_PER_SECOND: "100"\n      RECONCILIATION_ENABLED: "false"')
                .replace('RABBITMQ_RETRY_DELAY_MS: "1000"', 'RABBITMQ_RETRY_DELAY_MS: "10000"'))
        command = ['docker', 'compose', '--env-file', str(environment_file), '-p', project,
            '-f', str(ROOT / 'infra/compose.yml'), '-f', str(ROOT / 'infra/compose.prod.yml'), '-f', str(override)]
        environment = {**os.environ, **settings}
        if arguments.artifact_runtime:
            from release import runtime_config
            runtime = directory / 'compose.runtime.json'
            runtime.write_text(json.dumps(runtime_config(ROOT, {
                component: 'barb-relay-' + component + ':' + arguments.tag
                for component in ('core', 'delivery', 'ui')})))
            environment['BARB_RELAY_RELEASE_DIR'] = str(ROOT)
            command = ['docker', 'compose', '--env-file', str(environment_file), '-p', project,
                '--project-directory', str(ROOT / 'infra'), '-f', str(runtime), '-f', str(override)]


        def compose(*parts, **options):
            return subprocess.run(command + list(parts), env=environment, cwd=ROOT, **options)

        try:
            # Verify the release model before applying this disposable test's loopback exception.
            production = subprocess.run(command[:-2] + ['config', '--format', 'json'],
                env=environment, cwd=ROOT, check=True, capture_output=True, text=True)
            services = json.loads(production.stdout)['services']
            assert services['nginx']['image'] == services['ui']['image'], 'Edge must use the scanned patched Nginx runtime'
            for name in ('core', 'delivery'):
                assert services[name]['environment']['WEBHOOK_ALLOW_LOOPBACK'] == 'false', name + ' permits local destinations in release configuration'
                assert not services[name].get('ports'), name + ' publishes an application/management port'
            assert services['core']['environment']['AUTH_COOKIE_SECURE'] == 'true'
            arguments_ui = services['ui'].get('build', {}).get('args') or {}
            assert str(arguments_ui.get('VITE_WEBHOOK_ALLOW_LOOPBACK', 'false')).lower() == 'false'
            assert re.search(r'^ARG VITE_WEBHOOK_ALLOW_LOOPBACK=false$',
                (ROOT / 'barb-relay-ui/Dockerfile').read_text(), re.MULTILINE)
            print('PASS release defaults: strict destinations, private application ports and secure cookies', flush=True)
            compose('up', '-d', '--no-build', '--wait', '--wait-timeout', '240', check=True)
            address = compose('port', 'nginx', '443', capture_output=True, text=True, check=True).stdout.strip()
            image_ids = {}
            for service in ('core', 'delivery', 'ui'):
                container = compose('ps', '-q', service, capture_output=True, text=True, check=True).stdout.strip()
                actual = subprocess.check_output(['docker', 'inspect', '--format', '{{.Image}}', container], env=environment).decode().strip()
                expected = subprocess.check_output(['docker', 'image', 'inspect', '--format', '{{.Id}}',
                    'barb-relay-' + service + ':' + arguments.tag], env=environment).decode().strip()
                if actual != expected:
                    raise RuntimeError('Image tag changed during smoke test: ' + service)
                image_ids[service] = actual
            def backend(url):
                response = compose('exec', '-T', 'ui', 'wget', '-qO-', url, capture_output=True, text=True, check=True)
                return json.loads(response.stdout)

            def observe(api, root, event, detail):
                from urllib.parse import quote

                def wait_for(check, message):
                    deadline = time.monotonic() + 120
                    while time.monotonic() < deadline:
                        value = check()
                        if value:
                            return value
                        time.sleep(1)
                    raise AssertionError(message)

                cases = [(event, detail)]
                for name, path, expected_status in [('retry', '/retry-twice', 'SUCCEEDED'), ('exhausted', '/always-fail', 'DEAD')]:
                    event_type = api('POST', root + '/event-types', {'name': 'observability.' + name}, 201)
                    api('POST', root + '/endpoints', {'name': name, 'url': 'http://127.0.0.1:19093' + path,
                        'eventTypeIds': [event_type['id']], 'configuration': {'enabled': True, 'rateLimitPerSecond': 10,
                        'concurrencyLimit': 4, 'timeoutMs': 1000, 'maxAttempts': 3}}, 201)
                    accepted = api('POST', root + '/events', {'eventType': 'observability.' + name, 'payload': {'check': name}},
                        202, {'Idempotency-Key': uuid.uuid4().hex})
                    def completed():
                        current = api('GET', root + '/events/' + accepted['id'])
                        return current if len(current['deliveries']) == 1 and current['deliveries'][0]['status'] == expected_status else None
                    final = wait_for(completed, name + ' did not reach its expected terminal outcome')
                    history = api('GET', root + '/deliveries/' + final['deliveries'][0]['id'])
                    assert len(history['attempts']) == 3, name + ' must contain three attempts'
                    cases.append((accepted, final))

                def query(expression):
                    return backend('http://prometheus:9090/api/v1/query?query=' + quote(expression, safe=''))['data']['result']
                def counters():
                    observed = {row['metric']['outcome']: float(row['value'][1]) for row in query('sum by (outcome) (barb_relay_delivery_finalized_total)')}
                    # This scenario never cancels a delivery; OTLP may omit that unobserved series.
                    # Success and dead must still be present with their exact expected counts.
                    observed.setdefault('cancelled', 0.0)
                    return observed
                try:
                    wait_for(lambda: counters() == {'success': 3.0, 'dead': 1.0, 'cancelled': 0.0}, 'Expected exactly three successful and one dead finalizations')
                except AssertionError:
                    print('Observed finalization counters: ' + json.dumps(counters()), flush=True)
                    raise
                # Re-publish the original dispatch messages after terminal completion.
                delivery_ids = [str(uuid.UUID(delivery['id'])) for _, final in cases for delivery in final['deliveries']]
                identifiers = ','.join("'" + delivery_id + "'" for delivery_id in delivery_ids)
                def sql(statement):
                    response = compose('exec', '-T', 'postgres', 'sh', '-c',
                        'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -c "$1"', 'psql', statement,
                        capture_output=True, text=True, check=True)
                    return response.stdout.strip()
                sql('UPDATE barb_relay_core.outbox_messages SET published_at=NULL WHERE aggregate_id IN (' + identifiers + ')')
                wait_for(lambda: sql('SELECT count(*) FROM barb_relay_core.outbox_messages WHERE aggregate_id IN (' + identifiers + ') AND published_at IS NULL') == '0', 'Duplicate dispatch messages were not republished')
                # Allow broker processing and at least one Prometheus scrape after republishing.
                time.sleep(20)
                assert counters() == {'success': 3.0, 'dead': 1.0, 'cancelled': 0.0}, 'Duplicates changed finalization counters'
                assert sql('SELECT count(*) FROM barb_relay_delivery.delivery_attempts') == '8', 'Duplicates repeated webhook attempts'
                observations = []
                for accepted, final in cases:
                    event_id = accepted['id']
                    def find_trace():
                        result = backend('http://tempo:3200/api/search?q=' + quote('{ span.barb_relay.event.id = "' + event_id + '" && span.barb_relay.delivery.id != nil }', safe=''))
                        return result.get('traces')
                    traces = wait_for(find_trace, 'Trace not found for event ' + event_id)
                    assert len(traces) == 1, 'Expected one trace ID across the complete event flow'
                    trace_id = traces[0]['traceID']
                    trace = backend('http://tempo:3200/api/traces/' + trace_id)
                    batches = trace.get('batches', trace.get('resourceSpans', []))
                    services, names = set(), []
                    for batch in batches:
                        for attribute in batch.get('resource', {}).get('attributes', []):
                            if attribute['key'] == 'service.name': services.add(attribute['value']['stringValue'])
                        for scope in batch.get('scopeSpans', batch.get('instrumentationLibrarySpans', [])):
                            names.extend(span['name'] for span in scope.get('spans', []))
                    assert {'barb-relay-core', 'barb-relay-delivery'} <= services
                    assert names.count('webhook.attempt') == (2 if len(final['deliveries']) == 2 else 3)
                    assert names.count('outbox.process') >= 4
                    def records():
                        log_query = '{service_name=~"barb-relay-(core|delivery)"} | trace_id="' + trace_id + '"'
                        return backend('http://loki:3100/loki/api/v1/query_range?since=1h&limit=1000&query=' + quote(log_query, safe=''))['data']['result']
                    def complete_logs():
                        rows = records()
                        # Native OTLP stores SLF4J key/value attributes as structured metadata.
                        events = []
                        for row in rows:
                            for value in row['values']:
                                metadata = dict(row['stream'])
                                if len(value) > 2: metadata.update(value[2])
                                events.append((metadata.get('event'), value[1]))
                        return events if sum(name == 'delivery.completed' for name, _ in events) == len(final['deliveries']) else None
                    logs = wait_for(complete_logs, 'Correlated completion logs not found for ' + event_id)
                    assert sum(name == 'event.accepted' for name, _ in logs) == 1
                    expected_attempts = 2 if len(final['deliveries']) == 2 else 3
                    assert sum(name == 'webhook.attempt.completed' for name, _ in logs) == expected_attempts
                    observations.append({'event_id': event_id, 'trace_id': trace_id, 'lifecycle_logs': len(logs)})
                result_path = REPORTS / 'observability-smoke.json'
                result_path.write_text(json.dumps({'scenarios': observations, 'finalizations': counters(), 'duplicate_dispatch_verified': True}, indent=2) + '\n')
                print('PASS observability: happy path, retry success, retry exhaustion, correlated lifecycle logs and committed finalization counters', flush=True)

            def observe_lifecycle(api, root, event, detail):
                def sql(statement):
                    response = compose('exec', '-T', 'postgres', 'sh', '-c',
                        'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -c "$1"', 'psql', statement,
                        capture_output=True, text=True, check=True)
                    return response.stdout.strip()

                def wait_for(check, description):
                    deadline = time.monotonic() + 90
                    while time.monotonic() < deadline:
                        value = check()
                        if value: return value
                        time.sleep(0.25)
                    raise AssertionError(description)

                event_type = api('POST', root + '/event-types', {'name': 'lifecycle.checked'}, 201)
                api('POST', root + '/endpoints', {'name': 'Lifecycle receiver', 'url': 'http://127.0.0.1:19093/always-fail',
                    'eventTypeIds': [event_type['id']], 'configuration': {'enabled': True, 'rateLimitPerSecond': 10,
                    'concurrencyLimit': 4, 'timeoutMs': 1000, 'maxAttempts': 20}}, 201)

                def submit():
                    receipt = api('POST', root + '/events', {'eventType': 'lifecycle.checked', 'payload': {'lifecycle': True}},
                        202, {'Idempotency-Key': uuid.uuid4().hex})
                    deliveries = api('GET', root + '/events/' + receipt['id'])['deliveries']
                    return str(uuid.UUID(deliveries[0]['id']))

                selected = [submit(), submit()]
                for delivery_id in selected:
                    wait_for(lambda: sql("SELECT status FROM barb_relay_delivery.deliveries WHERE id='" + delivery_id + "'") == 'RETRY_SCHEDULED', 'Expected a pending webhook retry')
                requests = api('POST', root + '/deliveries/cancel', {'deliveryIds': selected}, 202)
                assert {row['deliveryId'] for row in requests} == set(selected)
                api('POST', root + '/deliveries/cancel', {'deliveryIds': selected}, 202)
                for delivery_id in selected:
                    wait_for(lambda: api('GET', root + '/deliveries/' + delivery_id)['delivery']['status'] == 'CANCELLED', 'Cancellation did not reach Core')
                    cancelled = api('GET', root + '/deliveries/' + delivery_id)
                    assert cancelled['delivery']['error'] == 'USER_CANCELLED'
                    assert len(cancelled['attempts']) == 1
                    assert cancelled['delivery']['canReplay']

                already_succeeded = detail['deliveries'][0]['id']
                assert api('POST', root + '/deliveries/' + already_succeeded + '/cancel', expected=202)['status'] == 'SUCCEEDED'
                api('POST', root + '/deliveries/cancel', {'deliveryIds': []}, 400)
                api('POST', root + '/deliveries/cancel', {'deliveryIds': [str(uuid.uuid4())]}, 404)

                expiring = submit()
                wait_for(lambda: api('GET', root + '/deliveries/' + expiring)['delivery']['status'] == 'DEAD', 'Expiration did not reach Core')
                expired = api('GET', root + '/deliveries/' + expiring)
                assert expired['delivery']['error'] == 'DELIVERY_EXPIRED'
                assert len(expired['attempts']) == 1
                assert expired['attempts'][0]['error'] == 'HTTP 503'

                summary = api('GET', root + '/activity-summary')
                assert summary['cancelled'] == 2 and summary['failed'] == 1 and summary['succeeded'] == 2
                from urllib.parse import quote
                def finalization_metrics():
                    rows = backend('http://prometheus:9090/api/v1/query?query=' + quote('sum by (outcome) (barb_relay_delivery_finalized_total)', safe=''))['data']['result']
                    return {row['metric']['outcome']: float(row['value'][1]) for row in rows}
                wait_for(lambda: finalization_metrics() == {'success': 2.0, 'dead': 1.0, 'cancelled': 2.0}, 'Lifecycle finalization metrics did not match committed outcomes')
                for delivery_id in selected + [expiring]:
                    expression = '{service_name="barb-relay-core"} | event="delivery.completed" | delivery_id="' + delivery_id + '"'
                    def correlated_completion():
                        rows = backend('http://loki:3100/loki/api/v1/query_range?since=1h&query=' + quote(expression, safe=''))['data']['result']
                        return rows if rows and all(row['stream'].get('trace_id') for row in rows) else None
                    wait_for(correlated_completion, 'Correlated terminal lifecycle log was not exported')
                replay = api('POST', root + '/deliveries/' + selected[0] + '/replay', expected=202,
                    headers={'Idempotency-Key': uuid.uuid4().hex})
                replay_id = str(uuid.UUID(replay['id']))
                assert replay_id != selected[0]
                deadline_seconds = sql("SELECT extract(epoch FROM (payload->>'expiresAt')::timestamptz-(payload->>'createdAt')::timestamptz)::int FROM barb_relay_core.outbox_messages WHERE aggregate_id='" + replay_id + "' AND routing_key='delivery.requested'")
                assert deadline_seconds == '10', 'Replay must capture a fresh configured lifetime'
                assert api('GET', root + '/deliveries/' + selected[0])['delivery']['status'] == 'CANCELLED'
                (REPORTS / 'lifecycle-smoke.json').write_text(json.dumps({'cancelled': selected, 'expired': expiring,
                    'replay': replay_id, 'preserved_attempt_history': True, 'duplicate_cancel_verified': True, 'otlp_metrics_and_logs_verified': True}, indent=2) + '\n')
                print('PASS lifecycle: individual/bulk cancellation, retry history, expiration, duplicate controls and fresh replay lifetime', flush=True)

            def observe_status(api, root, event, detail):
                from tests.status_updates_smoke import verify_status_updates
                verify_status_updates(api, root, command, environment, directory, REPORTS)

            def observe_operations(api, root, event, detail):
                from tests.operations_smoke import verify_operations
                verify_operations(api, root, command, environment, directory, REPORTS, environment_file)

            result = verify('https://localhost:' + address.rsplit(':', 1)[1], directory / 'public.crt', observe if arguments.observability else observe_lifecycle if arguments.lifecycle else observe_status if arguments.status_updates else observe_operations if arguments.operations else None)
            if arguments.artifact_runtime:
                assert set(services) == {'postgres', 'rabbitmq', 'redis', 'core', 'delivery', 'ui', 'nginx'}
                assert all('build' not in service and 'extends' not in service for service in services.values())
                def preserved_state():
                    rows = compose('exec', '-T', 'postgres', 'sh', '-ec',
                        '''exec psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tAc "SELECT id::text || ':' || status FROM barb_relay_core.delivery_projections ORDER BY id"''',
                        check=True, capture_output=True, text=True).stdout.strip()
                    volumes = {}
                    for name in ('postgres', 'rabbitmq', 'redis'):
                        container = compose('ps', '-q', name, check=True, capture_output=True, text=True).stdout.strip()
                        mounts = json.loads(subprocess.check_output(['docker', 'inspect', '--format', '{{json .Mounts}}', container]))
                        volumes[name] = [mount['Name'] for mount in mounts if mount['Type'] == 'volume']
                    return rows, volumes
                before = preserved_state()
                assert before[0].count('SUCCEEDED') == 2
                compose('up', '-d', '--no-deps', '--force-recreate', '--no-build', '--wait',
                        '--wait-timeout', '240', 'core', 'delivery', 'ui', 'nginx', check=True)
                assert preserved_state() == before, 'Redeployment changed business data or persistent volumes'
                address = compose('port', 'nginx', '443', capture_output=True, text=True, check=True).stdout.strip()
                with urllib.request.urlopen('https://localhost:' + address.rsplit(':', 1)[1],
                        context=ssl.create_default_context(cafile=str(directory / 'public.crt')), timeout=20) as response:
                    assert response.status == 200
                result['artifact_runtime'] = True
                result['redeployment_preserved_data'] = True
                print('PASS artifact runtime: no source/build/monitoring services; redeployment preserved data and volume identities', flush=True)
            result['images'] = image_ids
            result['image_tag'] = arguments.tag
            (REPORTS / 'container-smoke.json').write_text(json.dumps(result, indent=2) + '\n')
            if arguments.artifact_runtime:
                (REPORTS / 'artifact-runtime-smoke.json').write_text(json.dumps(result, indent=2) + '\n')
            print('PASS container smoke: HTTPS UI, secure auth, CSRF, two signed webhook deliveries and both completions', flush=True)
        except Exception as failure:
            print('FAIL container smoke: ' + str(failure), flush=True)
            raise
        finally:
            logs = compose('logs', '--no-color', '--tail', '150', capture_output=True, text=True)
            redacted = logs.stdout + logs.stderr
            for key, value in settings.items():
                if 'PASSWORD' in key:
                    redacted = redacted.replace(value, '[REDACTED]')
            (REPORTS / 'container-smoke.log').write_text(redacted)
            mode = 'artifact-runtime' if arguments.artifact_runtime else 'operations' if arguments.operations else 'status-updates' if arguments.status_updates else 'observability' if arguments.observability else 'lifecycle' if arguments.lifecycle else None
            if mode:
                (REPORTS / (mode + '-smoke.log')).write_text(redacted)
            compose('down', '--volumes', '--remove-orphans', check=True)


if __name__ == '__main__':
    main()
