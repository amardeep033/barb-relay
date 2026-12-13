"""Verify committed retry projections and gRPC repair in an isolated Docker smoke stack."""
import json
import subprocess
import time
import uuid


def verify_status_updates(api, root, command, environment, directory, reports):
    def compose(*parts):
        return subprocess.run(command + list(parts), env=environment, check=True, capture_output=True, text=True, timeout=300)

    def sql(query):
        response = compose('exec', '-T', 'postgres', 'sh', '-c',
            'exec psql -X -A -t -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "$1"', 'psql', query)
        return response.stdout.strip()

    def wait_for(check, message, seconds=100):
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            value = check()
            if value:
                return value
            time.sleep(0.2)
        raise AssertionError(message)

    def submit(name, path):
        kind = 'status.' + name
        event_type = api('POST', root + '/event-types', {'name': kind}, 201)
        port = 19094 if name == 'grpc-repair' else 19093
        api('POST', root + '/endpoints', {'name': name, 'url': 'http://127.0.0.1:' + str(port) + path,
            'eventTypeIds': [event_type['id']], 'configuration': {'enabled': True, 'rateLimitPerSecond': 10,
            'concurrencyLimit': 4, 'timeoutMs': 1000, 'maxAttempts': 3}}, 201)
        event = api('POST', root + '/events', {'eventType': kind, 'payload': {'check': name}},
            202, {'Idempotency-Key': uuid.uuid4().hex})
        detail = api('GET', root + '/events/' + event['id'])
        return detail['deliveries'][0]['id']

    def history(delivery):
        return api('GET', root + '/deliveries/' + delivery)

    cases = []
    for name, path, terminal in [('retry', '/retry-twice', 'SUCCEEDED'), ('exhausted', '/always-fail', 'DEAD')]:
        delivery = submit(name, path)
        observed = []
        for number in (1, 2):
            def intermediate():
                current = history(delivery)
                state = current['delivery']
                return current if state['status'] == 'RETRY_SCHEDULED' and state['attemptCount'] == number else None
            current = wait_for(intermediate, name + ' intermediate attempt ' + str(number) + ' not projected')
            assert [attempt['attemptNumber'] for attempt in current['attempts']] == list(range(1, number + 1))
            assert current['delivery']['httpStatus'] == 503
            assert current['delivery']['nextAttemptAt'] is not None
            assert current['delivery']['maxAttempts'] == 3
            observed.append({'status': 'RETRY_SCHEDULED', 'attempts': number, 'next_retry': current['delivery']['nextAttemptAt']})
        final = wait_for(lambda: (current if (current := history(delivery))['delivery']['status'] == terminal else None), name + ' not finalized')
        assert final['delivery']['attemptCount'] == 3 and len(final['attempts']) == 3
        assert final['delivery']['nextAttemptAt'] is None
        cases.append({'delivery_id': delivery, 'intermediate': observed, 'terminal': terminal, 'attempts': 3})
        print('PASS status snapshots: ' + name + ' showed attempts 1/3 and 2/3 before ' + terminal, flush=True)

    # Withhold both status and retry publication, then repair the first failed attempt through gRPC alone.
    override = directory / 'reconciliation.yml'
    command.extend(['-f', str(override)])
    def configure(reconciliation, publishing):
        override.write_text('services:\n  core:\n    environment:\n      RECONCILIATION_ENABLED: "' + str(reconciliation).lower() + '"\n      RECONCILIATION_INITIAL_DELAY_MS: "2000"\n      RECONCILIATION_POLL_DELAY_MS: "2000"\n  delivery:\n    environment:\n      APP_OUTBOX_ENABLED: "' + str(publishing).lower() + '"\n')
    configure(False, False)
    compose('stop', 'webhook')
    compose('up', '-d', '--no-deps', '--wait', 'delivery')
    compose('up', '-d', '--no-deps', '--force-recreate', '--wait', 'webhook')
    delivery = submit('grpc-repair', '/always-fail')
    delivery = str(uuid.UUID(delivery))
    def source_attempt():
        value = sql("SELECT attempt_count FROM barb_relay_delivery.deliveries WHERE id='" + delivery + "'")
        return value == '1'
    wait_for(source_attempt, 'First recovery attempt did not commit')
    assert history(delivery)['delivery']['status'] == 'PENDING'
    assert history(delivery)['attempts'] == []
    def snapshot():
        return json.loads(sql("SELECT json_build_object('core_status',p.status,'core_attempts',p.attempt_count,'delivery_attempts',d.attempt_count,'next_retry',p.next_attempt_at,'pending_status_messages',(SELECT count(*) FROM barb_relay_delivery.outbox_messages o WHERE o.aggregate_id=p.id AND o.routing_key='delivery.status.updated' AND o.published_at IS NULL)) FROM barb_relay_core.delivery_projections p JOIN barb_relay_delivery.deliveries d ON d.id=p.id WHERE p.id='" + delivery + "'"))
    before = snapshot()
    assert before['pending_status_messages'] == 1
    configure(True, False)
    compose('up', '-d', '--no-deps', '--wait', 'core')
    wait_for(lambda: history(delivery)['delivery']['status'] == 'RETRY_SCHEDULED', 'gRPC did not repair nonterminal projection')
    repaired = snapshot()
    assert repaired['core_attempts'] == repaired['delivery_attempts'] == 1
    assert repaired['pending_status_messages'] == 1 and repaired['next_retry'] is not None
    assert len(history(delivery)['attempts']) == 1
    print('PASS gRPC: repaired RETRY_SCHEDULED and attempt history while status publication remained disabled', flush=True)
    configure(True, True)
    compose('stop', 'webhook')
    compose('up', '-d', '--no-deps', '--wait', 'delivery')
    compose('up', '-d', '--no-deps', '--force-recreate', '--wait', 'webhook')
    wait_for(lambda: history(delivery)['delivery']['status'] == 'DEAD', 'Recovered retry flow did not finalize')
    final = history(delivery)
    assert final['delivery']['attemptCount'] == 3 and len(final['attempts']) == 3
    assert sql("SELECT count(*) FROM barb_relay_core.delivery_attempt_projections WHERE delivery_id='" + delivery + "'") == '3'
    assert sql("SELECT count(*) FROM barb_relay_core.status_inbox WHERE delivery_id='" + delivery + "'") == '3'
    result = {'broker_cases': cases, 'grpc_repair': {'delivery_id': delivery, 'before': before, 'after': repaired},
        'duplicate_and_cumulative_attempts_verified': True, 'otel_enabled': False}
    (reports / 'status-updates-smoke.json').write_text(json.dumps(result, indent=2) + '\n')
    print('PASS recovered retry: later broker duplicate caused no extra attempt/history row', flush=True)
