"""Real local-Llama idle/busy asynchronous workflow comparison on isolated stores."""
from pathlib import Path
import argparse
import atexit
import base64
import csv
import hashlib
import json
import os
import secrets
import shutil
import socket
import subprocess
import sys
import threading
import time

import psutil
import requests

ROOT=Path(__file__).resolve().parents[2]
RUN=Path('D:/javaqa-runtime/DIRECT-ASYNC-LLAMA-20261103-V1')
OLD=Path('D:/javaqa-runtime/LOCAL-LLAMA-JMETER-20261102-V1')
DB='javaqa_llama_direct_20261103_v1'
SOURCE_DB='javaqa_llama_20261102_v1'
LIB=ROOT/'.cache/async-document-v3/rocketmq/lib'
JAR=RUN/'build/backend-0.1.0-SNAPSHOT.jar'
sys.path[:0]=[str(ROOT),str(ROOT/'scripts/performance'),str(ROOT/'agent'),str(ROOT/'toolset'),str(ROOT/'data-pipeline')]


def sql(statement):
    password=json.loads((ROOT/'.cache/java-persistence-v1/private.json').read_text(encoding='utf-8'))['mysql_root_password']
    r=subprocess.run(['C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe','--no-defaults','-h127.0.0.1','-P13306','-uroot','-N','-B','--default-character-set=utf8mb4'],input=statement,text=True,encoding='utf-8',capture_output=True,env={**os.environ,'MYSQL_PWD':password})
    if r.returncode:raise RuntimeError('isolated_sql_failed: '+r.stderr[:250])
    return r.stdout


def config():return json.loads((RUN/'private/configuration.json').read_text(encoding='utf-8'))['env']


def start(name,command,env):
    record=RUN/f'private/{name}-pid.json'
    if record.exists():
        old=json.loads(record.read_text())
        try:
            if abs(psutil.Process(old['pid']).create_time()-old['created'])<.1:raise RuntimeError('owned_process_already_running_'+name)
        except psutil.NoSuchProcess:pass
    stamp=time.time_ns()
    with (RUN/f'private/{name}-{stamp}.log').open('x',encoding='utf-8') as log:
        child=subprocess.Popen(command,cwd=ROOT,env={**os.environ,**env},stdout=log,stderr=subprocess.STDOUT,creationflags=subprocess.CREATE_NO_WINDOW)
    record.write_text(json.dumps({'pid':child.pid,'created':psutil.Process(child.pid).create_time(),'command':command,'log':str(RUN/f'private/{name}-{stamp}.log')}))
    print('Started '+name+' PID '+str(child.pid),flush=True)
    return child


def stop(name):
    record=json.loads((RUN/f'private/{name}-pid.json').read_text())
    try:
        child=psutil.Process(record['pid'])
        if abs(child.create_time()-record['created'])>.1:raise RuntimeError('owned_process_identity_changed')
        for p in reversed(child.children(recursive=True)):
            if p.create_time()>=child.create_time():p.terminate()
        child.terminate();child.wait(15)
    except psutil.NoSuchProcess:pass


def call(method,path,expected=200,**kw):
    env=config()
    with requests.Session() as s:
        s.trust_env=False
        r=s.request(method,env['BACKEND_BASE_URL']+path,headers={'X-Backend-Internal-Token':env['BACKEND_INTERNAL_TOKEN'],'X-Catalog-Token':env['BACKEND_CATALOG_TOKEN']},timeout=(3,60),**kw)
    if r.status_code!=expected:raise RuntimeError('rpc_'+str(r.status_code)+'_'+path+': '+r.text[:150])
    return r.json()


def ready():
    with requests.Session() as s:
        s.trust_env=False
        for _ in range(120):
            try:
                if s.get(config()['BACKEND_BASE_URL']+'/ready',timeout=2).status_code==200:return
            except requests.RequestException:pass
            time.sleep(1)
    raise RuntimeError('java_not_ready')


def setup():
    assert not (RUN/'private/configuration.json').exists()
    env=json.loads((OLD/'private/configuration.json').read_text(encoding='utf-8'))['env']
    env.update(BACKEND_DATABASE_URL=f'jdbc:mysql://127.0.0.1:13306/{DB}?useUnicode=true&characterEncoding=UTF-8&serverTimezone=UTC',
               JAVA_VECTOR_EVIDENCE_COLLECTION='javaqa_direct_online_20261103_evidence',JAVA_VECTOR_SECTION_COLLECTION='javaqa_direct_online_20261103_sections',
               MILVUS_COLLECTION='javaqa_direct_online_20261103_evidence',SECTION_MILVUS_COLLECTION='javaqa_direct_online_20261103_sections',
               KB_ASYNC_INDEX_ENABLED='true',DOCUMENT_MQ_ENABLED='true',DOCUMENT_IDEMPOTENCY_REDIS_ENABLED='true',
               DOCUMENT_MQ_ENDPOINTS='127.0.0.1:38081',JAVAQA_ASYNC_KB_TOPIC='javaqa_direct_interference_kb_v1',JAVAQA_ASYNC_GROUP='javaqa_direct_interference_v1',
               ASYNC_COMPUTE_URL='http://127.0.0.1:28112',ASYNC_COMPUTE_PORT='28112',ASYNC_COMPUTE_TOKEN=secrets.token_hex(32),ASYNC_CPU_THREADS='2',ASYNC_MEMORY_BYTES=str(6*1024**3),
               REDIS_HOST='127.0.0.1',REDIS_PORT='36379',SSO_GATEWAY_SECRET=secrets.token_hex(32),
               TEMP=str(RUN/'temp'),TMP=str(RUN/'temp'),DEBUG='false')
    assert sql(f"SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME='{DB}';").strip()=='0'
    sql(f"CREATE DATABASE {DB} CHARACTER SET utf8mb4 COLLATE utf8mb4_bin; GRANT ALL PRIVILEGES ON {DB}.* TO 'javaqa'@'127.0.0.1';")
    (RUN/'private/configuration.json').write_text(json.dumps({'env':env,'database':DB},indent=2),encoding='utf-8')
    shutil.copy2(OLD/'private/queries.txt',RUN/'private/queries.txt')
    texts=[p.read_text(encoding='utf-8') for p in sorted((OLD/'inputs/confluence').rglob('index.md'))]
    assert len(texts)==74
    raw='\n\n'.join(texts).encode('utf-8');(RUN/'private/corpus-export.txt').write_bytes(raw)
    (RUN/'evidence/attachment-workload.json').write_text(json.dumps({'origin':'74 real RAG Markdown exports joined once; derived UTF-8 text, not PDF/OCR','bytes':len(raw),'sha256':hashlib.sha256(raw).hexdigest()},indent=2))
    mq=RUN/'mq'
    (mq/'conf/namesrv.properties').write_text('listenPort=39876\n')
    (mq/'conf/broker.properties').write_text(f'brokerClusterName=JavaQADirectInterference\nbrokerName=javaqa_direct_interference\nbrokerId=0\nbrokerIP1=127.0.0.1\nlistenPort=31911\nnamesrvAddr=127.0.0.1:39876\nmappedFileSizeCommitLog=16777216\nmappedFileSizeConsumeQueue=600000\nbrokerRole=ASYNC_MASTER\nflushDiskType=SYNC_FLUSH\nautoCreateTopicEnable=false\nautoCreateSubscriptionGroup=true\ntransientStorePoolEnable=false\nbindAddress=127.0.0.1\nstorePathRootDir={mq.as_posix()}/store\nstorePathCommitLog={mq.as_posix()}/store/commitlog\n')
    (mq/'conf/proxy.json').write_text(json.dumps({'rocketMQClusterName':'JavaQADirectInterference','grpcServerPort':38081,'remotingListenPort':38082,'grpcServerBindAddress':'127.0.0.1','remotingListenAddress':'127.0.0.1'}))
    print('New isolated configuration/schema prepared.',flush=True)


def java(bootstrap=False):
    env=config()
    if bootstrap:
        env={**env,'JAVA_VECTOR_EVIDENCE_COLLECTION':'javaqa_llama_20261102_v1_evidence','JAVA_VECTOR_SECTION_COLLECTION':'javaqa_llama_20261102_v1_sections','KB_ASYNC_INDEX_ENABLED':'false','DOCUMENT_MQ_ENABLED':'false'}
    start('java',['java','-Xmx1024m','-Djavaqa.test.run=direct-online-20261103','-jar',str(JAR)],env);ready()


def copy_corpus():
    assert sql(f'SELECT COUNT(*) FROM {DB}.app_kb_documents;').strip()=='0'
    sql(f'''START TRANSACTION;
INSERT INTO {DB}.app_kb_documents SELECT * FROM {SOURCE_DB}.app_kb_documents;
INSERT INTO {DB}.app_kb_chunks SELECT * FROM {SOURCE_DB}.app_kb_chunks;
INSERT INTO {DB}.app_document_sources SELECT * FROM {SOURCE_DB}.app_document_sources;
COMMIT;''')
    counts={}
    for alias in ['evidence','sections']:
        rows=[]
        for offset in range(0,10000,500):
            page=call('GET',f'/internal/persistence/vectors/{alias}/export',params={'offset':offset})['rows'];rows.extend(page)
            if len(page)<500:break
        (RUN/f'private/{alias}-vectors.json').write_text(json.dumps(rows),encoding='utf-8');counts[alias]=len(rows)
    assert counts=={'evidence':548,'sections':572},counts
    stop('java')
    env=config();env.update(KB_ASYNC_INDEX_ENABLED='false',DOCUMENT_MQ_ENABLED='false')
    start('java',['java','-Xmx1024m','-Djavaqa.test.run=direct-online-20261103','-jar',str(JAR)],env);ready()
    for alias in ['evidence','sections']:
        rows=json.loads((RUN/f'private/{alias}-vectors.json').read_text(encoding='utf-8'))
        call('POST',f'/internal/persistence/vectors/{alias}/initialize',json={'dimension':384})
        for offset in range(0,len(rows),128):call('POST',f'/internal/persistence/vectors/{alias}/upsert',json={'rows':rows[offset:offset+128]})
    # mysql -B escapes JSON backslashes; obtain canonical payloads through Java instead.
    ids=sql(f'SELECT doc_id FROM {DB}.app_kb_documents ORDER BY LENGTH(payload) DESC LIMIT 3;').split()
    docs=[call('GET','/internal/persistence/documents/'+key)['document'] for key in ids]
    (RUN/'private/work-documents.json').write_text(json.dumps(docs),encoding='utf-8')
    sql(f'CREATE TABLE {DB}.qa_baseline_documents LIKE {DB}.app_kb_documents; INSERT INTO {DB}.qa_baseline_documents SELECT * FROM {DB}.app_kb_documents;')
    (RUN/'evidence/corpus-copy.json').write_text(json.dumps({'documents':74,'chunks':548,'vectors':counts,'source_schema_read_only':SOURCE_DB,'target_schema':DB,'work_documents':[{'doc_id':d['doc_id'],'bytes':len(d['content'].encode()),'content_sha256':hashlib.sha256(d['content'].encode()).hexdigest()} for d in docs]},indent=2))
    stop('java');print('Copied corpus through MySQL CLI and Java vector SDK.',flush=True)


def mq():
    home=RUN/'mq';common=['java','-Xms128m','-Xmx512m','-XX:ActiveProcessorCount=2','--add-opens=java.base/java.nio=ALL-UNNAMED','--add-opens=java.base/sun.nio.ch=ALL-UNNAMED','--add-opens=java.base/java.lang=ALL-UNNAMED','-Duser.home='+str(home/'home'),'-cp',str(LIB/'*')]
    env={'ROCKETMQ_HOME':str(home),'JAVA_TOOL_OPTIONS':'-Dfile.encoding=UTF-8'}
    start('namesrv',common+['org.apache.rocketmq.namesrv.NamesrvStartup','-c',str(home/'conf/namesrv.properties')],env)
    time.sleep(3)
    start('broker',common+['org.apache.rocketmq.proxy.ProxyStartup','-pm','local','-bc',str(home/'conf/broker.properties'),'-pc',str(home/'conf/proxy.json'),'-n','127.0.0.1:39876'],env)
    print('Started fresh isolated MQ; use admin readiness/topic creation before Java consumers.',flush=True)


def services():
    env=config();start('compute',[str(ROOT/'.venv/Scripts/python.exe'),str(ROOT/'scripts/async_compute_service.py')],env)
    start('agent',[env['AGENT_PYTHON_EXECUTABLE'],str(ROOT/'agent/serve.py')],env)
    from enterprise_fixture import sign_in
    people=[]
    for n in range(10):
        s,p=sign_in(env['BACKEND_BASE_URL'],env['SSO_GATEWAY_SECRET'],n);s.close();people.append(p)
    site=sql(f'SELECT DISTINCT site FROM {DB}.app_document_sources;').strip();assert site=='huifengagent.atlassian.net'
    call('POST','/internal/python/catalog/grants',json={'grants':[{'user_id':p['user_id'],'site':site,'space_id':'1867781','can_read':True} for p in people]})
    (RUN/'private/identities.json').write_text(json.dumps(people))


class Workload:
    def __init__(self,label):
        self.label=label;self.records=[];self.errors=[];self.lock=threading.Lock();self.stop_event=threading.Event()
        self.docs=json.loads((RUN/'private/work-documents.json').read_text(encoding='utf-8'))
        self.person=json.loads((RUN/'private/identities.json').read_text())[9]
        self.raw=(RUN/'private/corpus-export.txt').read_bytes();self.client=requests.Session();self.client.trust_env=False
        self.client.cookies.update({'JAVAQA_SESSION':self.person['session'],'csrf-token':self.person['csrf']})
        self.csrf={'x-csrf-token':self.person['csrf']}

    def submit(self,kind,number,duplicate=False):
        start=time.time();stamp=time.monotonic()
        if kind=='KB':
            from runtime_support.source_catalog import confluence_snapshot
            doc=self.docs[number%len(self.docs)]
            seq=call('GET','/internal/persistence/jobs/documents/'+doc['doc_id']+'/sequence')['desired_seq']
            payload={'document':doc,'source':confluence_snapshot(doc),'expected_seq':seq,'chunk_size':2000,'overlap':100,'idempotency_key':self.label+'-'+str(number)+'-'+secrets.token_hex(8)}
            # Timed acceptance excludes fetching the resource sequence.
            stamp=time.monotonic();start=time.time()
            result=call('POST','/internal/persistence/jobs/documents',expected=202,json=payload)
            accept_ms=(time.monotonic()-stamp)*1000
            same=True
            if duplicate:same=call('POST','/internal/persistence/jobs/documents',expected=202,json=payload)['job_id']==result['job_id']
            assert same
        else:
            r=self.client.post(config()['BACKEND_BASE_URL']+'/api/attachment-batches',headers=self.csrf,json={'scope':'draft'},timeout=15);r.raise_for_status();batch=r.json()
            stamp=time.monotonic();start=time.time()
            r=self.client.post(config()['BACKEND_BASE_URL']+'/api/attachment-batches/'+batch['id']+'/files',headers={**self.csrf,'Content-Type':'text/plain','X-File-Name-B64':base64.urlsafe_b64encode(b'corpus-export.txt').decode().rstrip('=')},data=self.raw,timeout=185)
            elapsed=(time.monotonic()-stamp)*1000;completed=time.time()
            if r.status_code!=200:raise RuntimeError('attachment_direct_http_'+str(r.status_code))
            attachment=r.json()
            if attachment.get('job_id') is not None or attachment['status']!='ready':raise RuntimeError('attachment_direct_contract_'+attachment['status'])
            evidence=self.client.get(config()['BACKEND_BASE_URL']+'/api/attachments/'+attachment['id']+'/evidence',timeout=10);evidence.raise_for_status()
            texts=[x['content'] for x in evidence.json()['items']]
            if not texts or not all(text.strip() for text in texts):raise RuntimeError('attachment_empty_text')
            record={'kind':'ATTACHMENT_DIRECT','attachment_id':attachment['id'],'accepted_epoch':start,'completed_epoch':completed,'request_ms':elapsed,'complete_ms':elapsed,'status':'SUCCEEDED','http_status':200,'text_chars':sum(len(t) for t in texts),'text_sha256':hashlib.sha256(''.join(texts).encode()).hexdigest(),'index':number}
            with self.lock:self.records.append(record)
            return record
        record={'kind':kind,'job_id':result['job_id'],'accepted_epoch':start,'accept_ms':accept_ms,'duplicate_same_job':same,'index':number}
        with self.lock:self.records.append(record)
        return record

    def wait(self,record):
        if record['kind']=='ATTACHMENT_DIRECT':return record
        deadline=time.monotonic()+600
        while time.monotonic()<deadline:
            item=call('GET','/internal/persistence/jobs/'+record['job_id'])
            if item['status'] in ['SUCCEEDED','FAILED','EXPIRED','SUPERSEDED','CANCELLED']:
                completed_ms=sql(f"SELECT updated_at FROM {DB}.app_async_jobs WHERE job_id='{record['job_id']}';").strip()
                record.update(status=item['status'],attempts=item['attempts'],error_code=item['error_code'],result=item['result'],completed_epoch=int(completed_ms)/1000,observed_epoch=time.time())
                record['complete_ms']=(record['completed_epoch']-record['accepted_epoch'])*1000
                return item
            time.sleep(.5)
        raise RuntimeError('job_deadline_600s_'+record['kind'])

    def producer(self,kind):
        number=0
        try:
            while not self.stop_event.is_set():
                tick=time.monotonic()
                record=self.submit(kind,number);result=self.wait(record)
                with self.lock:
                    (RUN/f'evidence/tasks-{self.label}.json').write_text(json.dumps({'jobs':self.records,'errors':self.errors},indent=2))
                if result['status']!='SUCCEEDED':raise RuntimeError(kind+'_'+result['status']+'_'+result['error_code'])
                number+=1
                if kind=='ATTACHMENT':self.stop_event.wait(max(0,2-(time.monotonic()-tick)))
        except Exception as exc:
            with self.lock:self.errors.append(str(exc))
            self.stop_event.set()


def restore_baseline():
    assert all(x['pending_count']==0 and x['pending_bytes']==0 for x in call('GET','/internal/persistence/jobs/status')['budgets'])
    docs=json.loads((RUN/'private/work-documents.json').read_text(encoding='utf-8'))
    ids=[d['doc_id'] for d in docs]
    import re
    assert all(re.fullmatch('[a-f0-9]{32}',key) for key in ids)
    selected=','.join("'"+key+"'" for key in ids)
    sql(f'''START TRANSACTION;
UPDATE {DB}.app_kb_documents d JOIN {DB}.qa_baseline_documents b ON d.doc_id=b.doc_id
LEFT JOIN {DB}.app_kb_builds legacy ON legacy.build_id=d.doc_id
SET d.active_build_id=CASE WHEN legacy.build_id IS NULL THEN '' ELSE d.doc_id END,d.payload=b.payload,d.content_hash=b.content_hash,d.active=b.active,d.revision=d.revision+1 WHERE d.doc_id IN ({selected});
DELETE FROM {DB}.app_kb_chunks WHERE doc_id IN ({selected});
INSERT INTO {DB}.app_kb_chunks SELECT * FROM {SOURCE_DB}.app_kb_chunks WHERE doc_id IN ({selected});
UPDATE {DB}.app_persistence_state SET revision=revision+1 WHERE id=1;
UPDATE {DB}.app_chat_cache_state SET catalog_version=catalog_version+1 WHERE id=1;
COMMIT;''')
    assert sql(f'SELECT COUNT(*) FROM {DB}.app_kb_documents; SELECT COUNT(*) FROM {DB}.app_kb_chunks;').split()==['74','548']


def command(name,*,warm=False):
    return [sys.executable,str(ROOT/'scripts/performance/jmeter/run.py'),'--track','real-chat','--base-url',config()['BACKEND_BASE_URL'],
            '--identities-file',str(RUN/'private/identities.json'),'--runtime-config',str(RUN/'private/configuration.json'),'--queries',str(RUN/'private/queries.txt'),
            '--users','10' if not warm else '1','--output',str(RUN/'evidence'/name),'--private-answers',str(RUN/'private'/('answers-'+name)),
            *(['--model','closed','--loops','6'] if warm else ['--model','arrival','--rate','0.1','--duration-seconds','300','--drain-seconds','30'])]


def run_stage(name,busy):
    from real_kb import monitor,observe_gpu
    restore_baseline()
    with (RUN/f'private/{name}-warm.log').open('x') as log:
        warm=subprocess.run(command(name+'-warm',warm=True),stdout=log,stderr=subprocess.STDOUT)
    if warm.returncode:raise RuntimeError('real_warmup_failed_'+name)
    metrics=RUN/'evidence'/('metrics-'+name);metrics.mkdir(exist_ok=False)
    (metrics/'initial.json').write_text(json.dumps(call('GET','/internal/persistence/jobs/status'),indent=2))
    work=Workload(name);workers=[];stop_sampling=threading.Event();tracked=[]
    for role in ['java','agent','compute','namesrv','broker']:
        rec=json.loads((RUN/f'private/{role}-pid.json').read_text());tracked.append((role,psutil.Process(rec['pid'])))
    samplers=[threading.Thread(target=monitor,args=(tracked,metrics/'processes.csv',stop_sampling)),threading.Thread(target=observe_gpu,args=(metrics/'gpu.csv',stop_sampling))]
    def statuses():
        with (metrics/'jobs-status.jsonl').open('x') as f:
            while not stop_sampling.is_set():
                try:value={'epoch':time.time(),**call('GET','/internal/persistence/jobs/status')}
                except Exception as exc:value={'epoch':time.time(),'observation_error':str(exc)}
                f.write(json.dumps(value)+'\n');f.flush();stop_sampling.wait(2)
    samplers.append(threading.Thread(target=statuses))
    for thread in samplers:thread.start()
    if busy:
        for kind in ['KB','ATTACHMENT']:
            thread=threading.Thread(target=work.producer,args=(kind,));thread.start();workers.append(thread)
    with (RUN/f'private/{name}-runner.log').open('x') as log:
        child=subprocess.Popen(command(name),stdout=log,stderr=subprocess.STDOUT)
    origin=None;production_stop=None
    try:
        while child.poll() is None:
            path=RUN/f'evidence/{name}/samples.jtl'
            if origin is None and path.exists():
                with path.open(encoding='utf-8-sig') as f:
                    clock=next((row for row in csv.DictReader(f) if row['label']=='load/clock'),None)
                if clock:origin=(int(clock['timeStamp'])+int(clock['elapsed']))/1000
            if origin and time.time()>=origin+300 and production_stop is None:
                production_stop=time.time();work.stop_event.set()
            time.sleep(.5)
        if production_stop is None:production_stop=time.time();work.stop_event.set()
        for thread in workers:thread.join(650)
        if any(t.is_alive() for t in workers):raise RuntimeError('worker_drain_incomplete')
        final=call('GET','/internal/persistence/jobs/status')
        if not all(x['pending_count']==0 and x['pending_bytes']==0 for x in final['budgets']):raise RuntimeError('durable_budget_not_drained')
        jobs=[r['job_id'] for r in work.records if r['kind']=='KB']
        attempts=[]
        if jobs:
            for row in sql(f"SELECT j.job_id,j.kind,a.status,a.started_at,COALESCE(a.finished_at,0) FROM {DB}.app_async_attempts a JOIN {DB}.app_async_jobs j ON j.job_id=a.job_id WHERE j.job_id IN ("+','.join("'"+key+"'" for key in jobs)+') ORDER BY a.started_at;').splitlines():
                key,kind,status,start_ms,end_ms=row.split('\t');attempts.append({'job_id':key,'kind':kind,'status':status,'started_epoch':int(start_ms)/1000,'finished_epoch':int(end_ms)/1000})
        attachment_jobs=int(sql(f"SELECT COUNT(*) FROM {DB}.app_async_jobs WHERE kind='ATTACHMENT';").strip())
        if attachment_jobs:raise RuntimeError('attachment_created_mq_job')
        for r in work.records:
            if r['kind']=='ATTACHMENT_DIRECT':attempts.append({'job_id':r['attachment_id'],'kind':'ATTACHMENT_DIRECT','status':r['status'],'started_epoch':r['accepted_epoch'],'finished_epoch':r['completed_epoch'],'interval_meaning':'entire upload HTTP call, not pure parser CPU'})
        result={'name':name,'busy':busy,'origin_epoch':origin,'production_stopped_epoch':production_stop,'drained_epoch':time.time(),
                'jobs':work.records,'errors':work.errors,'attempt_intervals':attempts,'final':final,'jmeter_exit_code':child.returncode}
        (metrics/'workload.json').write_text(json.dumps(result,indent=2))
        if work.errors:raise RuntimeError('background_producer_failed_'+str(work.errors))
        if child.returncode:raise RuntimeError('online_runner_failed_'+name)
        print(json.dumps({'stage':name,'busy':busy,'jmeter_exit':child.returncode,'jobs_completed':len(work.records),'budgets_drained':True}),flush=True)
        return result
    finally:
        work.stop_event.set();stop_sampling.set()
        for t in samplers:t.join(10)


def campaign(label=''):
    import re
    if label and not re.fullmatch('[a-z][a-z0-9-]{0,20}',label):raise ValueError('safe_label_required')
    prefix=label+'-' if label else ''
    record=RUN/('evidence/'+prefix+'campaign.json');assert not record.exists()
    stages=[('r1-idle',False),('r1-busy',True),('r2-busy',True),('r2-idle',False),('r3-idle',False),('r3-busy',True)]
    history=[]
    for name,busy in stages:
        name=prefix+name
        history.append({'name':name,'busy':busy,'status':'running','started_epoch':time.time()});record.write_text(json.dumps(history,indent=2))
        try:
            result=run_stage(name,busy);history[-1].update(status='finished',ended_epoch=time.time(),jobs=len(result['jobs']),jmeter_exit=result['jmeter_exit_code'])
        except Exception as exc:
            history[-1].update(status='failed',error=str(exc));record.write_text(json.dumps(history,indent=2));raise
        record.write_text(json.dumps(history,indent=2))


def preflight():
    status=call('GET','/internal/persistence/jobs/status');assert status['kb_enabled'] and status['attachment_mode']=='direct-tool'
    work=Workload('preflight');records=[work.submit('KB',0,duplicate=True),work.submit('ATTACHMENT',0)]
    for record in records:
        value=work.wait(record);assert value['status']=='SUCCEEDED',value
    final=call('GET','/internal/persistence/jobs/status')
    assert all(x['pending_count']==0 and x['pending_bytes']==0 for x in final['budgets']),final
    (RUN/'evidence/preflight.json').write_text(json.dumps({'jobs':records,'final':final,'classification':'real document MQ/Redis/MySQL/CPU embedding/Java vector publication plus direct authenticated attachment text tool; no generation in preflight'},indent=2))
    print(json.dumps({'jobs':records,'final':final}),flush=True)


if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('action',choices=['setup','mq','java-bootstrap','copy','java','services','preflight','campaign']);p.add_argument('--label',default='');args=p.parse_args();action=args.action
    if action=='setup':setup()
    elif action=='mq':mq()
    elif action=='copy':copy_corpus()
    elif action=='services':services()
    elif action=='preflight':preflight()
    elif action=='campaign':campaign(args.label)
    else:java(action=='java-bootstrap')
