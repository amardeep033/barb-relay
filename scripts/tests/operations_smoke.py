"""Bounded operational safeguards against a disposable Compose stack, never the live application."""
import http.cookiejar
import json
from pathlib import Path
import secrets
import ssl
import subprocess
import time
import urllib.error
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[2]


def verify_operations(api, root, command, environment, directory, reports, environment_file):
    def compose(*parts):
        return subprocess.run(command + list(parts), env=environment, check=True,
            text=True, capture_output=True, timeout=300)

    def sql(query):
        return compose('exec', '-T', 'postgres', 'sh', '-c',
            'exec psql -X -A -t -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "$1"',
            'psql', query).stdout.strip()

    def wait_for(check, message, seconds=90):
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            value = check()
            if value:
                return value
            time.sleep(0.3)
        raise AssertionError(message)

    port = compose('port', 'nginx', '443').stdout.strip().rsplit(':', 1)[1]
    address = 'https://localhost:' + port
    cookies = http.cookiejar.CookieJar()
    opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies),
        urllib.request.HTTPSHandler(context=ssl.create_default_context(cafile=str(directory / 'public.crt'))))

    def signup(expected, spoof=None):
        with opener.open(address + '/api/v1/auth/csrf', timeout=15) as response:
            csrf = json.load(response)
        body = {'name': 'Operational test', 'companyName': 'Isolated operational test',
            'email': 'ops-' + uuid.uuid4().hex + '@example.com', 'password': secrets.token_urlsafe(24)}
        headers = {'Content-Type': 'application/json', csrf['headerName']: csrf['token']}
        if spoof:
            headers.update({'X-Forwarded-For': spoof, 'CF-Connecting-IP': spoof,
                'Forwarded': 'for=' + spoof})
        request = urllib.request.Request(address + '/api/v1/users', data=json.dumps(body).encode(), headers=headers)
        try:
            response = opener.open(request, timeout=15)
        except urllib.error.HTTPError as failure:
            response = failure
        with response:
            assert response.status == expected, (expected, response.status)
            if expected in (429, 503):
                assert int(response.headers['Retry-After']) > 0
            return json.load(response)

    signup(201)
    signup(201)
    before = sql('SELECT count(*) FROM barb_relay_core.users')
    signup(429, '198.51.100.1')
    signup(429, '203.0.113.1')
    assert sql('SELECT count(*) FROM barb_relay_core.users') == before
    print('PASS registration: shared IP budget, Retry-After and spoofed proxy headers rejected before writes', flush=True)
    compose('stop', 'redis')
    try:
        signup(503)
        assert sql('SELECT count(*) FROM barb_relay_core.users') == before
    finally:
        compose('up', '-d', '--no-deps', '--wait', '--wait-timeout', '120', 'redis')
    print('PASS registration: Redis outage fails closed without an account write', flush=True)

    event_type = api('POST', root + '/event-types', {'name': 'operations.slow'}, 201)
    api('POST', root + '/endpoints', {'name': 'Slow controlled receiver',
        'url': 'http://127.0.0.1:19093/slow', 'eventTypeIds': [event_type['id']],
        'configuration': {'enabled': True, 'rateLimitPerSecond': 10, 'concurrencyLimit': 2,
            'timeoutMs': 20000, 'maxAttempts': 2}}, 201)
    event = api('POST', root + '/events', {'eventType': 'operations.slow', 'payload': {'shutdown': True}},
        202, {'Idempotency-Key': uuid.uuid4().hex})
    delivery = api('GET', root + '/events/' + event['id'])['deliveries'][0]['id']
    delivery = str(uuid.UUID(delivery))
    def started():
        check = subprocess.run(command + ['exec', '-T', 'webhook', 'python', '-c',
            "import urllib.request; urllib.request.urlopen('http://127.0.0.1:19093/slow-started',timeout=2)"],
            env=environment, capture_output=True, timeout=10)
        return check.returncode == 0
    wait_for(started, 'Slow request did not start')
    container = compose('ps', '-q', 'delivery').stdout.strip()
    stop_started = time.monotonic()
    compose('stop', 'delivery')
    elapsed = time.monotonic() - stop_started
    state = json.loads(subprocess.check_output(['docker', 'inspect', container], text=True))[0]['State']
    assert state['ExitCode'] in (0, 143) and not state.get('OOMKilled'), state
    assert 7 < elapsed < 85, elapsed
    assert sql("SELECT status||':'||attempt_count FROM barb_relay_delivery.deliveries WHERE id='" + delivery + "'") == 'SUCCEEDED:1'
    print('PASS graceful shutdown: active 12-second HTTP completed and committed before Delivery exited', flush=True)

    # Accept work while Delivery is stopped, then prove the ingestion switch does not block its completion.
    queued = api('POST', root + '/events', {'eventType': 'container.checked', 'payload': {'accepted_before_disable': True}},
        202, {'Idempotency-Key': uuid.uuid4().hex})
    extra = directory / 'operations.yml'
    command.extend(['-f', str(extra)])
    def switches(enabled):
        extra.write_text('services:\n  core:\n    environment:\n      REGISTRATION_ENABLED: "' + str(enabled).lower() + '"\n      INGESTION_ENABLED: "' + str(enabled).lower() + '"\n')
    switches(False)
    compose('up', '-d', '--no-deps', '--wait', '--wait-timeout', '180', 'core')
    signup(503)
    count = sql('SELECT count(*) FROM barb_relay_core.received_events')
    rejected = api('POST', root + '/events', {'eventType': 'container.checked', 'payload': {}},
        503, {'Idempotency-Key': uuid.uuid4().hex})
    assert rejected['status'] == 503
    assert sql('SELECT count(*) FROM barb_relay_core.received_events') == count
    # Start the replacement receiver before the new Delivery JVM registers its consumers.
    compose('stop', 'webhook')
    compose('up', '-d', '--no-deps', 'delivery')
    compose('up', '-d', '--no-deps', '--force-recreate', '--wait', '--wait-timeout', '120', 'webhook')
    compose('up', '-d', '--no-deps', '--wait', '--wait-timeout', '180', 'delivery')
    wait_for(lambda: all(item['status'] == 'SUCCEEDED' for item in
        api('GET', root + '/events/' + queued['id'])['deliveries']), 'Accepted work stopped with ingestion disabled')
    wait_for(lambda: api('GET', root + '/deliveries/' + delivery)['delivery']['status'] == 'SUCCEEDED',
        'Gracefully completed delivery was not projected')
    switches(True)
    compose('up', '-d', '--no-deps', '--wait', '--wait-timeout', '180', 'core')
    print('PASS switches: registration/ingestion denied without new records; accepted deliveries still completed', flush=True)

    source_project = command[command.index('-p') + 1]
    script_env = {**environment, 'COMPOSE_PROJECT_NAME': source_project,
        'BARB_RELAY_ENV_FILE': str(environment_file), 'BARB_RELAY_BACKUP_DIR': str(directory / 'backups')}
    subprocess.run(['bash', str(ROOT / 'scripts/backup.sh'), 'backup'], env=script_env,
        check=True, capture_output=True, text=True, timeout=120)
    archive = next((directory / 'backups').glob('*.dump'))
    restored_project = source_project + '-restore'
    restored_env_file = directory / '.env.restore'
    restored_env_file.write_text(environment_file.read_text().replace('POSTGRES_DB=barbrelay', 'POSTGRES_DB=restored'))
    restored_env = {**script_env, 'COMPOSE_PROJECT_NAME': restored_project, 'POSTGRES_DB': 'restored',
        'BARB_RELAY_ENV_FILE': str(restored_env_file)}
    restore_command = ['docker', 'compose', '--env-file', str(restored_env_file), '-p', restored_project,
        '-f', str(ROOT / 'infra/compose.yml'), '-f', str(ROOT / 'infra/compose.prod.yml')]
    tables = ['barb_relay_core.users', 'barb_relay_core.received_events', 'barb_relay_core.delivery_projections',
        'barb_relay_core.delivery_attempt_projections', 'barb_relay_core.outbox_messages',
        'barb_relay_delivery.deliveries', 'barb_relay_delivery.delivery_attempts', 'barb_relay_delivery.outbox_messages']
    counts = {}
    try:
        subprocess.run(restore_command + ['up', '-d', '--no-deps', '--wait', '--wait-timeout', '120', 'postgres'],
            env=restored_env, check=True, capture_output=True, text=True, timeout=180)
        subprocess.run(['bash', str(ROOT / 'scripts/backup.sh'), 'restore', str(archive), '--confirm-replace'],
            env=restored_env, check=True, capture_output=True, text=True, timeout=180)
        for table in tables:
            original = sql('SELECT count(*) FROM ' + table)
            restored = subprocess.check_output(restore_command + ['exec', '-T', 'postgres', 'sh', '-c',
                'exec psql -X -A -t -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "$1"', 'psql', 'SELECT count(*) FROM ' + table],
                env=restored_env, text=True, timeout=20).strip()
            assert original == restored, (table, original, restored)
            counts[table] = int(restored)
    finally:
        subprocess.run(restore_command + ['down', '--volumes', '--remove-orphans'], env=restored_env,
            check=True, capture_output=True, text=True, timeout=120)
    print('PASS backup/restore: actual scripts restored both schemas and matching business-table counts into a separate stack', flush=True)

    # HTTP-01 token path must be served directly rather than redirected into the SPA.
    token_folder = directory / 'acme/.well-known/acme-challenge'
    token_folder.mkdir(parents=True)
    for folder in (token_folder.parent, token_folder): folder.chmod(0o755)
    token = token_folder / 'operations-test'
    token.write_text('acme-path-verified')
    token.chmod(0o644)
    assert compose('exec', '-T', 'ui', 'wget', '-qO-', 'http://nginx/.well-known/acme-challenge/operations-test').stdout == 'acme-path-verified'
    lineage = directory / 'renewed'
    lineage.mkdir()
    subprocess.run(['openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '30',
        '-subj', '/CN=localhost', '-addext', 'subjectAltName=DNS:localhost',
        '-keyout', str(lineage / 'privkey.pem'), '-out', str(lineage / 'fullchain.pem')],
        check=True, capture_output=True, timeout=20)
    # The hook needs the original smoke override only for its isolated ingress port binding.
    hook_env = {**script_env, 'BARB_RELAY_COMPOSE_OVERRIDE': str(directory / 'smoke.yml')}
    subprocess.run(['bash', str(ROOT / 'scripts/install_tls.sh'), str(lineage)], env=hook_env,
        check=True, capture_output=True, text=True, timeout=180)
    new_port = compose('port', 'nginx', '443').stdout.strip().rsplit(':', 1)[1]
    context = ssl.create_default_context(cafile=str(lineage / 'fullchain.pem'))
    with urllib.request.urlopen('https://localhost:' + new_port + '/health', context=context, timeout=15) as response:
        assert response.status == 200
    print('PASS TLS: ACME webroot and validated certificate replacement/recreated Nginx serve the renewed certificate', flush=True)
    result = {'registration_throttle': True, 'spoofed_headers_cannot_bypass': True, 'redis_failure_closed': True,
        'switches_block_without_business_writes': True, 'accepted_work_continues': True,
        'graceful_http_delay_seconds': 12, 'delivery_stop_seconds': round(elapsed, 2),
        'delivery_exit_code': state['ExitCode'], 'committed_attempts_after_stop': 1,
        'backup_restore_counts': counts, 'acme_webroot': True, 'certificate_install_hook': True,
        'live_lets_encrypt_issuance': 'not attempted; requires VPS/domain setup'}
    (reports / 'operations-smoke.json').write_text(json.dumps(result, indent=2) + '\n')
