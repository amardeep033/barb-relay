"""Cumulative attempt/status messages, private gRPC feed and durable repair checkpoints."""
import json
import time
import uuid
import urllib.request
import urllib.error
import subprocess
from pathlib import Path

def verify_reconciliation(api,sql,wait_for,receiver_url,grpc_port,key_file,calls):
    user=api('POST','/users',{'name':'Reconciliation owner','companyName':'Repair company','email':uuid.uuid4().hex+'@example.com','password':'ExamplePass123!'},201)
    app=api('POST',f'/users/{user["id"]}/applications',{'name':'Repair app'},201)
    root='/applications/'+app['id']
    kind=api('POST',root+'/event-types',{'name':'repair.test'},201)
    # Reconciliation and broker updates both expose committed attempts before the final outcome.
    config={'enabled':True,'rateLimitPerSecond':100,'concurrencyLimit':2,'timeoutMs':1000,'maxAttempts':10}
    issued=api('POST',root+'/endpoints',{'name':'Retry destination','url':receiver_url+'/api-check','eventTypeIds':[kind['id']],'configuration':config},201)
    # The shared receiver's control API lets this test run independently of earlier replay checks.
    urllib.request.urlopen(urllib.request.Request(receiver_url+'/control',data=json.dumps({'path':'/api-check','status':503}).encode(),headers={'Content-Type':'application/json'})).close()
    event=api('POST',root+'/events',{'eventType':'repair.test','payload':{}},202,{'Idempotency-Key':str(uuid.uuid4())})
    delivery=api('GET',root+'/events/'+event['id'])['deliveries'][0]['id']
    wait_for(lambda:sql(f"SELECT status FROM barb_relay_delivery.deliveries WHERE id='{delivery}'"),lambda status:status=='RETRY_SCHEDULED')
    pending=wait_for(lambda:api('GET',root+'/deliveries/'+delivery),lambda data:data['delivery']['attemptCount']>0)
    assert pending['delivery']['status'] in ('RETRY_SCHEDULED','DEAD')
    assert len(pending['attempts'])==pending['delivery']['attemptCount']
    assert pending['delivery']['maxAttempts']==10
    if pending['delivery']['status']=='RETRY_SCHEDULED': assert pending['delivery']['nextAttemptAt'] is not None
    final=wait_for(lambda:api('GET',root+'/deliveries/'+delivery),lambda data:data['delivery']['status']=='DEAD')
    assert len(final['attempts'])==10
    assert sql(f"SELECT is_final FROM barb_relay_delivery.deliveries WHERE id='{delivery}'")=='t'
    assert sql(f"SELECT count(*) FROM barb_relay_delivery.outbox_messages WHERE aggregate_id='{delivery}' AND exchange_name='barb-relay.status'")=='10'
    assert sql(f"SELECT payload->>'status' FROM barb_relay_delivery.outbox_messages WHERE aggregate_id='{delivery}' AND exchange_name='barb-relay.status' ORDER BY (payload->>'sequence')::bigint DESC LIMIT 1")=='DEAD'
    token=key_file.read_text().strip()
    def feed(params=None,auth=True,expected=None):
        proto=Path(__file__).resolve().parents[2]/'barb-relay-contracts/src/main/proto'
        payload={'after':'1970-01-01T00:00:00Z','afterId':'00000000-0000-0000-0000-000000000000','size':20}
        payload.update(params or {})
        cmd=['grpcurl','-plaintext','-import-path',str(proto),'-proto','completions.proto']
        if auth: cmd+=['-H','authorization: Bearer '+token]
        cmd+=['-d',json.dumps(payload),f'127.0.0.1:{grpc_port}','barbrelay.completions.v1.CompletionFeed/ListCompletions']
        result=subprocess.run(cmd,text=True,capture_output=True,timeout=15)
        if expected:
            assert result.returncode != 0 and 'Code: '+expected in result.stderr,(result.stdout,result.stderr)
            return None
        assert result.returncode == 0,(result.stdout,result.stderr)
        return json.loads(result.stdout)
    feed(auth=False,expected='Unauthenticated');feed({'size':21},expected='InvalidArgument')
    cursor={'after':'1970-01-01T00:00:00Z','afterId':'00000000-0000-0000-0000-000000000000','size':1}
    seen=set();found=False
    for _ in range(200):
        batch=feed(cursor).get('items',[])
        if not batch:break
        row=batch[0];assert row['messageId'] not in seen;seen.add(row['messageId'])
        assert row['schemaVersion']==4 and row['status'] in ('RETRY_SCHEDULED','SUCCEEDED','DEAD','CANCELLED')
        assert row.get('maxAttempts',0)>0
        if row['status']=='RETRY_SCHEDULED': assert row.get('nextAttemptAt') is not None
        else: assert row.get('nextAttemptAt') is None
        assert len(row.get('attempts',[]))==row.get('attemptCount',0) and 'command' not in row
        assert issued['signingSecret'] not in json.dumps(row)
        if row['deliveryId']==delivery:found=True
        cursor.update(after=row['updatedAt'],afterId=row['deliveryId'])
    assert found
    # Force one page to fail. Its checkpoint and imported mutations must roll back together.
    other=api('POST',root+'/endpoints',{'name':'Other destination','url':receiver_url+'/other','eventTypeIds':[kind['id']]},201)['endpoint']
    previous_id=str(uuid.UUID(int=uuid.UUID(delivery).int-1))
    sql(f"BEGIN; SELECT 1 FROM barb_relay_core.reconciliation_cursors FOR UPDATE; UPDATE barb_relay_core.delivery_projections SET endpoint_id='{other['id']}' WHERE id='{delivery}'; UPDATE barb_relay_core.reconciliation_cursors SET finalized_at=(SELECT updated_at FROM barb_relay_delivery.deliveries WHERE id='{delivery}'),delivery_id='{previous_id}' WHERE name='barb-relay-delivery-status'; COMMIT;")
    time.sleep(2.5)
    assert sql("SELECT delivery_id FROM barb_relay_core.reconciliation_cursors WHERE name='barb-relay-delivery-status'")==previous_id
    before=sum(path=='/api-check' for path,*_ in calls)
    sql(f"BEGIN; DELETE FROM barb_relay_core.status_inbox WHERE delivery_id='{delivery}'; DELETE FROM barb_relay_core.delivery_attempt_projections WHERE delivery_id='{delivery}'; UPDATE barb_relay_core.delivery_projections SET endpoint_id='{issued['endpoint']['id']}',status='PENDING',last_sequence=0,attempt_count=0,http_status=NULL,last_error=NULL WHERE id='{delivery}'; COMMIT;")
    repaired=wait_for(lambda:api('GET',root+'/deliveries/'+delivery),lambda data:data['delivery']['status']=='DEAD' and len(data['attempts'])==10)
    assert repaired['delivery']['attemptCount']==10
    assert sum(path=='/api-check' for path,*_ in calls)==before
    assert sql("SELECT delivery_id FROM barb_relay_core.reconciliation_cursors WHERE name='barb-relay-delivery-status'")==delivery
    print('Reconciliation passed: per-attempt status outbox, private indexed gRPC pagination, visible retry progress, complete attempt history, failure rollback, cursor resume and missed-event repair without a webhook resend.',flush=True)
