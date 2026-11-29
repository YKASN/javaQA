"""Isolated real-data batch/outage/duplicate/crash evidence; no production fault hooks."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import threading
import time
import psutil
import direct_async_llama as a

R=Path('D:/javaqa-runtime/MQ-RELIABILITY-20261103-V1')
a.RUN=R
a.DB='javaqa_llama_mq_20261103_v1'
a.JAR=Path('D:/javaqa-runtime/DIRECT-ASYNC-LLAMA-20261103-V1/build/backend-0.1.0-SNAPSHOT.jar')
TOPIC='javaqa_mq_reliability_kb_v1'
GROUP='javaqa_mq_reliability_v1'

def save(path,value):
    path.write_text(json.dumps(value,indent=2),encoding='utf-8')

def setup():
    a.setup()
    p=R/'private/configuration.json';c=json.loads(p.read_text(encoding='utf-8'))
    c['env'].update(JAVA_VECTOR_EVIDENCE_COLLECTION='javaqa_mq_reliability_20261103_evidence',
        JAVA_VECTOR_SECTION_COLLECTION='javaqa_mq_reliability_20261103_sections',
        MILVUS_COLLECTION='javaqa_mq_reliability_20261103_evidence',SECTION_MILVUS_COLLECTION='javaqa_mq_reliability_20261103_sections',
        JAVAQA_ASYNC_KB_TOPIC=TOPIC,JAVAQA_ASYNC_GROUP=GROUP)
    save(p,c)
    for name in ['broker.properties','proxy.json']:
        p=R/'mq/conf'/name
        p.write_text(p.read_text().replace('JavaQADirectInterference','JavaQAMQReliability').replace('javaqa_direct_interference','javaqa_mq_reliability'))

def select_documents():
    ids=a.sql(f"SELECT doc_id FROM {a.DB}.app_kb_documents ORDER BY OCTET_LENGTH(JSON_UNQUOTE(JSON_EXTRACT(payload,'$.content'))) DESC,doc_id LIMIT 20;").split()
    assert len(set(ids))==20
    docs=[a.call('GET','/internal/persistence/documents/'+i)['document'] for i in ids]
    save(R/'private/work-documents.json',docs)
    save(R/'evidence/batch-input.json',{'distinct_documents':20,'selection':'largest UTF-8 content bodies in existing74 real documents','documents':[{'doc_id':d['doc_id'],'bytes':len(d['content'].encode()),'sha256':hashlib.sha256(d['content'].encode()).hexdigest()} for d in docs]})

def submit(doc,label):
    from runtime_support.source_catalog import confluence_snapshot
    seq=a.call('GET','/internal/persistence/jobs/documents/'+doc['doc_id']+'/sequence')['desired_seq']
    body={'document':doc,'source':confluence_snapshot(doc),'expected_seq':seq,'chunk_size':2000,'overlap':100,'idempotency_key':label+'-'+secrets.token_hex(12)}
    start=time.time();tick=time.monotonic()
    r=a.call('POST','/internal/persistence/jobs/documents',expected=202,json=body)
    return {'doc_id':doc['doc_id'],'job_id':r['job_id'],'accepted_epoch':start,'accept_ms':(time.monotonic()-tick)*1000,'http_status':202}

def observe(jobs):
    if not jobs:return []
    import re
    ids=[j['job_id'] for j in jobs];assert all(re.fullmatch('[a-f0-9-]{36}',i) for i in ids)
    rows=a.sql(f"SELECT job_id,status,attempts,fence,created_at,updated_at FROM {a.DB}.app_async_jobs WHERE job_id IN ("+','.join("'"+i+"'" for i in ids)+');').splitlines()
    lookup={j['job_id']:j for j in jobs}
    for row in rows:
        key,state,attempt,fence,created,updated=row.split('\t')
        lookup[key].update(status=state,attempts=int(attempt),fence=int(fence),created_epoch=int(created)/1000,updated_epoch=int(updated)/1000)
        if state in ['SUCCEEDED','FAILED','EXPIRED','CANCELLED','SUPERSEDED']:
            lookup[key]['completed_epoch']=int(updated)/1000
    return jobs

def broker_restart():
    old=json.loads((R/'private/broker-pid.json').read_text())
    a.start('broker',old['command'],{'ROCKETMQ_HOME':str(R/'mq'),'JAVA_TOOL_OPTIONS':'-Dfile.encoding=UTF-8'})
    for _ in range(60):
        try:
            with socket.create_connection(('127.0.0.1',38081),timeout=.5):return
        except OSError:time.sleep(.5)
    raise RuntimeError('broker_port_not_ready')

def duplicates(job,count=20,name='duplicate-send.log'):
    key=job['job_id'];digest=a.sql(f"SELECT input_hash FROM {a.DB}.app_async_jobs WHERE job_id='{key}';").strip()
    cmd=['java','-Xmx256m','-XX:ActiveProcessorCount=2','--add-opens=java.base/java.lang=ALL-UNNAMED','-cp',str(a.LIB/'*'),str(R/'private/SendDuplicates.java'),TOPIC,key,digest,str(count)]
    with (R/'evidence'/name).open('x') as f:
        p=subprocess.run(cmd,stdout=f,stderr=subprocess.STDOUT,timeout=90)
    if p.returncode:raise RuntimeError('broker_duplicate_send_failed')
    return {'epoch':time.time(),'job_id':key,'count':count,'returncode':p.returncode}

def phase(name,busy):
    from real_kb import monitor,observe_gpu
    a.restore_baseline()
    with (R/f'private/{name}-warm.log').open('x') as f:
        p=subprocess.run(a.command(name+'-warm',warm=True),stdout=f,stderr=subprocess.STDOUT)
    if p.returncode:raise RuntimeError('warmup_failed')
    metrics=R/'evidence'/('metrics-'+name);metrics.mkdir()
    save(metrics/'initial.json',a.call('GET','/internal/persistence/jobs/status'))
    tracked=[(n,psutil.Process(json.loads((R/f'private/{n}-pid.json').read_text())['pid'])) for n in ['java','agent','compute','broker','namesrv']]
    stop=threading.Event()
    samplers=[threading.Thread(target=monitor,args=(tracked,metrics/'processes.csv',stop)),threading.Thread(target=observe_gpu,args=(metrics/'gpu.csv',stop))]
    for t in samplers:t.start()
    state={'name':name,'busy':busy,'jobs':[],'events':[],'errors':[]}
    output=R/f'evidence/{name}-workload.json'
    def event(kind,**kw):state['events'].append({'event':kind,'epoch':time.time(),**kw});save(output,state)
    with (R/f'private/{name}-runner.log').open('x') as f:child=subprocess.Popen(a.command(name),stdout=f,stderr=subprocess.STDOUT)
    origin=None;down=False;restarted=False;sent=False;deadline=time.monotonic()+1800
    try:
        while time.monotonic()<deadline:
            path=R/f'evidence/{name}/samples.jtl'
            if origin is None and path.exists():
                with path.open(encoding='utf-8-sig') as f:clock=next((r for r in csv.DictReader(f) if r['label']=='load/clock'),None)
                if clock:
                    origin=(int(clock['timeStamp'])+int(clock['elapsed']))/1000;state['origin_epoch']=origin
                    if busy:
                        a.stop('broker');down=True;event('broker_stopped')
                        state['outage_started_epoch']=time.time()
                        state['batch_submit_started_epoch']=time.time()
                        for doc in json.loads((R/'private/work-documents.json').read_text(encoding='utf-8')):
                            try:state['jobs'].append(submit(doc,name));save(output,state)
                            except Exception as e:state['errors'].append('submit:'+str(e));break
                        state['batch_submit_ended_epoch']=time.time();event('batch_submitted',count=len(state['jobs']))
            observe(state['jobs'])
            if down and time.time()-state['outage_started_epoch']>=60:
                state['outage_states_before_restore']=[{k:j.get(k) for k in ['job_id','status','attempts']} for j in state['jobs']]
                event('broker_restore_started');broker_restart();down=False;restarted=True;event('broker_port_ready')
                state['broker_ready_epoch']=time.time()
            if busy and restarted and not sent:
                active=next((j for j in state['jobs'] if j.get('status')=='RUNNING'),None)
                if active:
                    state['duplicates']=duplicates(active);sent=True;event('duplicates_sent',**state['duplicates'])
            save(output,state)
            if child.poll() is not None and not down and all(j.get('status') in ['SUCCEEDED','FAILED','EXPIRED','CANCELLED','SUPERSEDED'] for j in state['jobs']):break
            time.sleep(2)
        else:state['errors'].append('phase_deadline')
        state['jmeter_exit']=child.poll();state['ended_epoch']=time.time();state['final']=a.call('GET','/internal/persistence/jobs/status');save(output,state)
        if child.poll()!=0 or state['errors'] or any(j.get('status')!='SUCCEEDED' for j in state['jobs']):raise RuntimeError('phase_failed_'+name)
        if busy and (len(state['jobs'])!=20 or not sent):raise RuntimeError('batch_or_duplicate_incomplete')
        return state
    finally:
        if down:broker_restart()
        stop.set()
        for t in samplers:t.join(10)

def crash():
    state={'events':[]};output=R/'evidence/crash.json'
    def event(kind,**kw):state['events'].append({'event':kind,'epoch':time.time(),**kw});save(output,state)
    doc=json.loads((R/'private/work-documents.json').read_text(encoding='utf-8'))[0]
    job=submit(doc,'crash');state['job']=job
    host=json.loads((R/'private/compute-pid.json').read_text());parent=psutil.Process(host['pid']);assert abs(parent.create_time()-host['created'])<.1
    deadline=time.monotonic()+120
    while time.monotonic()<deadline:
        observe([job]);children=[p for p in parent.children(recursive=True) if 'pipeline.async_compute' in ' '.join(p.cmdline())]
        if job.get('status')=='RUNNING' and children:break
        time.sleep(.2)
    else:raise RuntimeError('no_live_compute_to_crash')
    old=a.sql(f"SELECT worker_token,fence,lease_until FROM {a.DB}.app_async_jobs WHERE job_id='{job['job_id']}';").split()
    handle={'job_id':job['job_id'],'token':old[0],'fence':int(old[1])};save(R/'private/old-handle.json',handle)
    event('running_confirmed',old_fence=int(old[1]),lease_until_ms=int(old[2]),compute_children=[p.pid for p in children])
    a.stop('java')
    for p in children:
        try:p.kill();p.wait(10)
        except psutil.NoSuchProcess:pass
    event('java_and_compute_child_crashed')
    a.java();event('java_restored');state['restored_epoch']=time.time()
    deadline=time.monotonic()+300
    while time.monotonic()<deadline:
        observe([job]);save(output,state)
        if job.get('status') in ['SUCCEEDED','FAILED','EXPIRED','CANCELLED','SUPERSEDED']:break
        time.sleep(.5)
    env=a.config()
    with a.requests.Session() as s:
        s.trust_env=False;r=s.post(env['BACKEND_BASE_URL']+'/internal/async/validate',headers={'X-Backend-Internal-Token':env['BACKEND_INTERNAL_TOKEN']},json=handle,timeout=10)
    state['old_handle_http']=r.status_code;state['ended_epoch']=time.time();save(output,state)
    if job.get('status')!='SUCCEEDED' or job['fence']<=int(old[1]) or r.status_code!=409:raise RuntimeError('crash_recovery_failed')
    return state

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('action',choices=['setup','select','idle','batch','crash']);args=p.parse_args()
    if args.action=='setup':setup()
    elif args.action=='select':select_documents()
    elif args.action=='crash':crash()
    else:phase('idle01' if args.action=='idle' else 'batch01',args.action=='batch')
