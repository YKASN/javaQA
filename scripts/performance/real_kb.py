"""Real existing KB, independent employees, explicit development grants, JMeter only.

Private config/source snapshots stay in .cache; never export business logs or credentials.
"""
from concurrent.futures import ThreadPoolExecutor
import argparse
import base64
import csv
import hashlib
import json
import math
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import threading
import time

import psutil
import requests

from enterprise_fixture import sign_in
from smoke import ROOT, free_port
from capacity import RATES, assess as assess_capacity
from jmeter.jtl import read_rows


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def monitor(processes, target, stop):
    with target.open('x',encoding='utf-8',newline='') as stream:
        writer=csv.DictWriter(stream,fieldnames=['epoch','host_cpu_percent','service','pid','cpu_one_core_percent','rss_mib','threads'])
        writer.writeheader();cache={};psutil.cpu_percent(None)
        while not stop.is_set():
            host=psutil.cpu_percent(None)
            for name,p in processes:
                try:group=[psutil.Process(p.pid)]+psutil.Process(p.pid).children(recursive=True)
                except psutil.Error:continue
                for proc in group:
                    try:
                        key=(proc.pid,proc.create_time())
                        if key not in cache:cache[key]=proc;proc.cpu_percent(None)
                        writer.writerow(dict(epoch=time.time(),host_cpu_percent=host,service=name,pid=proc.pid,cpu_one_core_percent=cache[key].cpu_percent(None),rss_mib=round(proc.memory_info().rss/1048576,2),threads=proc.num_threads()))
                    except psutil.Error:pass
            stream.flush();stop.wait(2)


def observe_java(base,person,target,stop):
    with requests.Session() as client,target.open('x',encoding='utf-8') as stream:
        client.trust_env=False;client.cookies.update({'JAVAQA_SESSION':person['session'],'csrf-token':person['csrf']})
        while not stop.is_set():
            try:
                response=client.get(base+'/api/performance/runtime',timeout=3);response.raise_for_status()
                value=dict(epoch=time.time(),**response.json())
            except requests.RequestException:value=dict(epoch=time.time(),observation_failed=True)
            stream.write(json.dumps(value)+'\n');stream.flush();stop.wait(2)


def observe_gpu(target,stop):
    fields='utilization.gpu,memory.used,memory.total,power.draw,power.limit,temperature.gpu,clocks.sm,clocks.mem'
    with target.open('x',encoding='utf-8',newline='') as stream:
        writer=csv.writer(stream);writer.writerow(['epoch',*fields.split(','),'ac_connected','battery_percent','error'])
        while not stop.is_set():
            battery=psutil.sensors_battery()
            try:
                run=subprocess.run(['nvidia-smi','--query-gpu='+fields,'--format=csv,noheader,nounits'],capture_output=True,text=True,timeout=5,check=True,
                    creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0)
                values=next(csv.reader(run.stdout.splitlines()));assert len(values)==8
                writer.writerow([time.time(),*values,battery.power_plugged if battery else None,battery.percent if battery else None,''])
            except (OSError,subprocess.SubprocessError,ValueError,AssertionError,StopIteration):
                writer.writerow([time.time(),*['']*8,None,None,'sampling_failed'])
            stream.flush();stop.wait(2)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--existing-runtime',type=Path,required=True)
    parser.add_argument('--private-runtime',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--preparation-only',action='store_true')
    parser.add_argument('--screen-rates',type=float,nargs='+',help='Explicit ascending compute-screen arrival rates')
    parser.add_argument('--rounds',type=int,choices=range(1,4),default=3)
    parser.add_argument('--admission',choices=['off','on'],default='off')
    parser.add_argument('--workload',choices=['normal','overload','enterprise','capacity','compute-screen','compute-confirm','compute-burst'],default='normal')
    parser.add_argument('--rerank-device',choices=['cpu','cuda:0'],default='cpu')
    parser.add_argument('--rerank-dtype',choices=['fp32','fp16'],default='fp32')
    parser.add_argument('--rerank-batch',type=int,choices=[8,16,20],default=8)
    parser.add_argument('--queries-file',type=Path)
    parser.add_argument('--compute-rate',type=float,default=1)
    parser.add_argument('--validate-questions',action='store_true',help='Real authorized TopK preflight, outside JMeter; never a capacity result')
    parser.add_argument('--rerank-concurrency',type=int,choices=range(1,9),default=8)
    parser.add_argument('--java-active',type=int,choices=range(1,129),default=32)
    parser.add_argument('--gpu-stage-scheduling',choices=['on','off'],default='off')
    parser.add_argument('--embedding-workers',type=int,choices=range(1,9),default=4)
    parser.add_argument('--embedding-device',choices=['cpu','cuda:0'],default='cpu')
    parser.add_argument('--embedding-batching',choices=['auto','on','off'],default='auto')
    parser.add_argument('--embedding-batch-size',type=int,choices=range(1,65),default=16)
    parser.add_argument('--embedding-batch-wait-ms',type=float,default=3)
    parser.add_argument('--embedding-queue-size',type=int,choices=range(1,257),default=32)
    parser.add_argument('--embedding-concurrency',type=int,choices=range(1,33),default=4)
    parser.add_argument('--tool-workers',type=int,choices=range(1,129),default=32)
    parser.add_argument('--tokenizer-parallelism',choices=['true','false'],default='false')
    parser.add_argument('--torch-threads',type=int,choices=range(1,33))
    parser.add_argument('--rerank-threads',type=int,choices=range(1,33),default=8)
    parser.add_argument('--employees',type=int,choices=range(2,201),default=10)
    parser.add_argument('--sql-observation',choices=['off','on'],default='off')
    parser.add_argument('--model-guard',choices=['off','on'],default='off',help='Per-attempt protection against the loopback simulator, never real generation')
    parser.add_argument('--quota-redis-port',type=int,default=16380)
    parser.add_argument('--import-existing-corpus',action='store_true',help='Publish the verified existing corpus into the NEW private Java database before Agent startup')
    parser.add_argument('--backend-jar',type=Path,default=ROOT/'backend/target/backend-0.1.0-SNAPSHOT.jar',help='Explicit immutable JAR from an isolated Maven build')
    parser.add_argument('--jmeter-home',type=Path,help='Reuse a verified pinned JMeter installation without copying runtime data')
    parser.add_argument('--measurement-seconds',type=int,help='Explicit measured duration for compute-screen/compute-confirm, recorded in the JMeter workload')
    args=parser.parse_args()
    if not math.isfinite(args.embedding_batch_wait_ms) or not 0<=args.embedding_batch_wait_ms<=20:parser.error('Invalid embedding batch wait')
    if args.embedding_batching=='on' and args.embedding_device=='cpu':parser.error('GPU microbatch requires CUDA embedding')
    embedding_batching=args.embedding_batching=='on' or (args.embedding_batching=='auto' and args.embedding_device.startswith('cuda'))
    torch_threads=args.torch_threads if args.torch_threads is not None else (8 if args.rerank_device.startswith("cuda") else args.rerank_threads)
    if args.screen_rates and (args.workload!='compute-screen' or any(not math.isfinite(x) or not .01<=x<=200 for x in args.screen_rates) or args.screen_rates!=sorted(set(args.screen_rates))):parser.error('Screen rates must be unique ascending finite rates .01..200')
    if not math.isfinite(args.compute_rate) or not .01<=args.compute_rate<=200:parser.error('Invalid compute rate')
    if args.rerank_device=='cpu' and args.rerank_dtype=='fp16':parser.error('CPU fp16 is outside this protocol')
    if args.workload.startswith('compute-') and (args.admission!='on'):parser.error('Compute comparisons require admission on')
    if args.workload in ['enterprise','capacity'] and args.admission!='on':parser.error('Enterprise/capacity requires the measured admission policy enabled')
    if args.model_guard=='on' and (args.admission!='on' or args.preparation_only):parser.error('Model protection needs admission on and complete 3-4s simulated generation')
    if args.measurement_seconds is not None and (args.workload not in ['compute-screen','compute-confirm'] or not 1<=args.measurement_seconds<=3600):parser.error('Measured duration applies to compute-screen/compute-confirm only, 1..3600 seconds')
    old=args.existing_runtime.resolve();private=args.private_runtime.resolve();out=args.output.resolve()
    if not private.is_relative_to(ROOT/'.cache') or not out.is_relative_to(ROOT/'artifacts/performance'):
        raise ValueError('Use project-private .cache and artifacts/performance paths')
    private.mkdir(parents=True,exist_ok=False);out.mkdir(parents=True,exist_ok=False)
    config=json.loads((old/'runtime.json').read_text(encoding='utf-8'))
    # The prior test service group must be stopped before offline copying its H2 database.
    for info in json.loads((old/'pids.json').read_text()):
        try:
            if abs(psutil.Process(info['pid']).create_time()-info['created'])<.1:raise RuntimeError('Stop the prior private service group before cloning its DB')
        except psutil.Error:pass
    db=Path(config['BACKEND_DATABASE_URL'].removeprefix('jdbc:h2:file:').split(';')[0]+'.mv.db')
    shutil.copyfile(db,private/'database.mv.db')
    config['BACKEND_ATTACHMENT_DIR']=str(private/'attachments')
    shutil.copyfile(args.queries_file or old/'questions.en.txt',private/'questions.en.txt')
    source_manifest=json.loads((old/'corpus-manifest.json').read_text())
    docs=Path(config['RESEARCH_DOCUMENTS_DIR'])
    assert len(source_manifest)==85 and sum(r['chunks'] for r in source_manifest)==771
    assert len(list(docs.glob('*.json')))==85
    for row in source_manifest:assert digest(docs/row['file'])==row['sha256'],'Existing corpus changed'
    java_port,agent_port,sim_port=free_port(),free_port(),free_port()
    config.update(BACKEND_DATABASE_URL='jdbc:h2:file:'+(private/'database').as_posix(),
        BACKEND_ATTACHMENT_DIR=str(private/'attachments'),BACKEND_PORT=str(java_port),BACKEND_HOST='127.0.0.1',
        BACKEND_BASE_URL=f'http://127.0.0.1:{java_port}',PYTHON_SERVICE_URL=f'http://127.0.0.1:{agent_port}',
        PORT=str(agent_port),HOST='127.0.0.1',SIMULATOR_PORT=str(sim_port),SIMULATOR_HOST='127.0.0.1',
        PERFORMANCE_SIMULATOR_URL=f'http://127.0.0.1:{sim_port}',SIMULATOR_MIN_DELAY_SECONDS='3',SIMULATOR_MAX_DELAY_SECONDS='4',
        PERFORMANCE_TEST_ENABLED='true',ALLOW_DEV_LOGIN='false',SESSION_COOKIE_SECURE='false',DEBUG='false',
        RERANK_CPU_THREADS='8',RERANK_BATCH_SIZE='8',RERANK_CANDIDATE_K='20',RERANK_SOURCE_SNAPSHOT_DEDUP='true')
    config.update(MODEL_ADMISSION_ENABLED=str(args.admission=='on').lower(),MODEL_ADMISSION_MAX_ACTIVE=str(args.java_active),MODEL_ADMISSION_MAX_QUEUED='16',MODEL_ADMISSION_MAX_PER_USER='3',MODEL_ADMISSION_WAIT_MS='15000',SQL_OBSERVATION_ENABLED=str(args.sql_observation=='on').lower())
    config['QUERY_EMBEDDING_WORKERS']=str(args.embedding_workers)
    config['GPU_STAGE_SCHEDULING_ENABLED']=str(args.gpu_stage_scheduling=='on' and embedding_batching).lower()
    config.update(LOCAL_EMBEDDING_DEVICE=args.embedding_device,QUERY_EMBEDDING_BATCH_ENABLED=str(embedding_batching).lower(),QUERY_EMBEDDING_BATCH_SIZE=str(args.embedding_batch_size),QUERY_EMBEDDING_BATCH_WAIT_MS=str(args.embedding_batch_wait_ms),QUERY_EMBEDDING_QUEUE_SIZE=str(args.embedding_queue_size))
    config['QUERY_EMBEDDING_CONCURRENCY']=str(args.embedding_concurrency)
    config['TOKENIZERS_PARALLELISM']=args.tokenizer_parallelism
    config.update(TOOL_EXECUTOR_MAX_WORKERS=str(args.tool_workers),TOOL_EXECUTOR_MAX_PENDING='16')
    config.update(RERANK_CONCURRENCY=str(args.rerank_concurrency),RERANK_CPU_THREADS=str(args.rerank_threads))
    # Old recorded environments may carry removed switches; never propagate them.
    for obsolete in ('RERANK_SCORE_CACHE_ENABLED','RANK_CACHE_ENABLED','RANK_CACHE_NAMESPACE','RANK_REDIS_HOST','RANK_REDIS_PORT'):
        config.pop(obsolete,None)
    config['PERFORMANCE_PREPARATION_ONLY']=str(args.preparation_only).lower()
    # Never inherit stale live-model or quota switches from a historical private runtime.
    for key in list(config):
        if key.startswith(('MODEL_GUARD_','MODEL_QUOTA_','MODEL_PROVIDER_','MODEL_GATEWAY_')):config.pop(key)
    config.update(MODEL_GUARD_ENABLED=str(args.model_guard=='on').lower(),MODEL_GATEWAY_ENABLED='false')
    if args.model_guard=='on':
        password=os.environ.get('MODEL_QUOTA_REDIS_PASSWORD','')
        if len(password)<32:raise ValueError('Set a private MODEL_QUOTA_REDIS_PASSWORD for the isolated quota instance')
        config.update(MODEL_GUARD_SIMULATOR='true',MODEL_PROVIDER_URL=config['PERFORMANCE_SIMULATOR_URL']+'/v1/generate',
            MODEL_GUARD_MODELS='simulator',MODEL_TOKEN_ACCOUNTING='byte-bpe-upper-bound',MODEL_PROVIDER_WORKERS='32',
            MODEL_QUOTA_REDIS_HOST='127.0.0.1',MODEL_QUOTA_REDIS_PORT=str(args.quota_redis_port),MODEL_QUOTA_REDIS_PASSWORD=password,
            MODEL_QUOTA_NAMESPACE='javaqa:guard-eval:'+secrets.token_hex(8)+':',MODEL_QUOTA_RECOVERY_MS='0',
            MODEL_ATTEMPT_MS='15000',MODEL_IDLE_MS='5000',MODEL_SLOW_MS='6000',MODEL_EXECUTION_MAX_ATTEMPTS='2',
            MODEL_QUOTA_RPM='6000',MODEL_QUOTA_MODEL_RPM='6000',MODEL_QUOTA_USER_RPM='600',
            MODEL_QUOTA_TPM='100000000',MODEL_QUOTA_MODEL_TPM='100000000',MODEL_QUOTA_USER_TPM='10000000',
            MODEL_GATEWAY_TOKEN=secrets.token_hex(32))
    config.update(RERANK_DEVICE=args.rerank_device,RERANK_DTYPE=args.rerank_dtype,RERANK_TF32='false',RERANK_BATCH_SIZE=str(args.rerank_batch))
    if args.workload.startswith('compute-'):
        config.update(TORCH_CPU_THREADS=str(torch_threads),LOCAL_EMBEDDING_DEVICE=args.embedding_device,HF_HUB_OFFLINE='1',TRANSFORMERS_OFFLINE='1',
            QUESTION_TOPK_CACHE_ENABLED='false',DEPARTMENT_ACCESS_FILE='',SIMULATOR_SIMILARITY_GROUPS_FILE='')
    for key in ['SSO_GATEWAY_SECRET','SIMULATOR_TOKEN','AGENT_API_KEY','AGENT_INTERNAL_TOKEN','BACKEND_INTERNAL_TOKEN','BACKEND_CATALOG_TOKEN']:
        config[key]=secrets.token_hex(32)
    if args.model_guard=='on':config['MODEL_PROVIDER_KEY']=config['SIMULATOR_TOKEN']
    (private/'runtime.json').write_text(json.dumps(config,indent=2),encoding='utf-8')
    env={**os.environ,**config};base=config['BACKEND_BASE_URL'];sim=config['PERFORMANCE_SIMULATOR_URL']
    jar=args.backend_jar.resolve()
    meta=dict(profile='real-existing-kb-multi-employee-v2' if args.workload=='enterprise' else 'real-existing-kb-multi-employee-v1',topology='one-machine-one-java-one-python',model_guard=args.model_guard,quota_recovery_override='0ms only for isolated simulator' if args.model_guard=='on' else None,sql_observation=args.sql_observation,documents=85,chunks=771,employees=args.employees,weight_mode='fast',access_policy='confluence_space_local',
        screen_rates=args.screen_rates,preparation_only=args.preparation_only,questions_sha256=digest(private/'questions.en.txt'),corpus_manifest_sha256=digest(old/'corpus-manifest.json'),bm25_sha256=digest(Path(config['BM25_INDEX_PATH'])),java_jar_sha256=digest(jar),
        generation='No generation transport; Fast payload serialized, first-turn text only' if args.preparation_only else 'Independent 3-4s simulator; real generation HTTP disabled',grant_authorization='User 2026-10-26: non-sensitive existing development data may be read by performance employees',
        embedding_queue=dict(stage_scheduling=args.gpu_stage_scheduling,device=args.embedding_device,dtype="fp32",enabled=embedding_batching,batch_size=args.embedding_batch_size,wait_ms=args.embedding_batch_wait_ms,max_pending=args.embedding_queue_size,workers=args.embedding_workers,stream_priority=-1),warmup_requests=min(args.employees,max(2,args.rerank_concurrency)),query_embedding_concurrency=args.embedding_concurrency,tool_executor=dict(max_workers=args.tool_workers,max_pending=16),tokenizer_parallelism=args.tokenizer_parallelism,reranker=dict(torch_threads=torch_threads,threads=args.rerank_threads,concurrency=args.rerank_concurrency,batch=args.rerank_batch,device=args.rerank_device,dtype=args.rerank_dtype,tf32=False,attention='sdpa',embedding_device=config.get('LOCAL_EMBEDDING_DEVICE','auto'),candidates=20,dedup=True,score_cache='removed'),models={},model_admission=dict(enabled=args.admission=='on',max_active=args.java_active,max_queued=16,max_per_user=3,wait_ms=15000),workload_kind=args.workload)
    for key in ['LOCAL_EMBEDDING_MODEL_PATH','RERANK_MODEL_PATH']:
        folder=Path(config[key]);h=hashlib.sha256()
        for p in sorted(folder.rglob('*')):
            if p.is_file():h.update(p.relative_to(folder).as_posix().encode());h.update(bytes.fromhex(digest(p)))
        meta['models'][key]=h.hexdigest()
    (out/'environment.json').write_text(json.dumps(meta,indent=2),encoding='utf-8')
    if args.workload=='capacity':
        meta['capacity_protocol']=dict(version='V3-A-20261027-V1',rates=list(RATES),ladder_seconds=180,confirm_seconds=300,confirm_rounds=3,stop_ascending_on_failure=True,queue_wait_p95_ms=2000,success_p95_ms=15000,drain_seconds=10,backlog_growth=1)
        (out/'environment.json').write_text(json.dumps(meta,indent=2),encoding='utf-8')
    commands=[('simulator',[sys.executable,'-m','infrastructure.model_simulator']),
        ('java',[shutil.which('java'),'-Djdk.httpclient.HttpClient.log=errors','-jar',str(jar)]),('agent',[sys.executable,str(ROOT/'agent/serve.py')])]
    processes=[];logs=[];runs=[];stop=threading.Event();sampler=None;observer=None;gpu_observer=None
    try:
        for name,command in commands:
            if name=='agent' and args.import_existing_corpus:
                until=time.monotonic()+90
                while time.monotonic()<until:
                    try:
                        if requests.get(base+'/ready',timeout=2).status_code==200:break
                    except requests.RequestException:pass
                    time.sleep(.2)
                else:raise RuntimeError('Private Java readiness before corpus publication')
                sys.path[:0]=[str(ROOT/'toolset'),str(ROOT/'agent')]
                from backend_data.documents import save_document
                names=('BACKEND_BASE_URL','BACKEND_INTERNAL_TOKEN','BACKEND_CATALOG_TOKEN')
                saved={key:os.environ.get(key) for key in names}
                try:
                    for key in names:os.environ[key]=config[key]
                    imported=0
                    for row in source_manifest:
                        document=json.loads((docs/row['file']).read_text(encoding='utf-8'))
                        save_document(document['doc_id'],document);imported+=1
                    (out/'private-corpus-publication.json').write_text(json.dumps(dict(documents=imported,chunks=771,source='existing-verified-corpus',destination='new-private-java-db',publisher_protocol=True),indent=2),encoding='utf-8')
                finally:
                    for key,value in saved.items():
                        if value is None:os.environ.pop(key,None)
                        else:os.environ[key]=value
            log=(private/(name+'.log')).open('x',encoding='utf-8');logs.append(log)
            p=subprocess.Popen(command,cwd=ROOT,env=env,stdout=log,stderr=subprocess.STDOUT,creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0)
            processes.append((name,p))
        (private/'pids.json').write_text(json.dumps([dict(name=n,pid=p.pid,created=psutil.Process(p.pid).create_time()) for n,p in processes]),encoding='utf-8')
        deadline=time.monotonic()+150
        while time.monotonic()<deadline:
            try:
                ready=requests.get(config['PYTHON_SERVICE_URL']+'/ready',timeout=2).json()
                if ready.get('retrieval_ready') and requests.get(base+'/ready',timeout=2).status_code==200 and requests.get(sim+'/health',timeout=2).status_code==200:break
            except (requests.RequestException,ValueError):pass
            if any(p.poll() is not None for _,p in processes):raise RuntimeError('Real service exited; inspect private logs')
            time.sleep(1)
        else:raise RuntimeError('Real service readiness deadline')
        from pymilvus import connections,Collection
        connections.connect(alias='real_baseline_verify',host=config['MILVUS_HOST'],port=config['MILVUS_PORT'])
        vectors=Collection(config['MILVUS_COLLECTION'],using='real_baseline_verify').num_entities
        connections.disconnect('real_baseline_verify');assert vectors==771,vectors
        meta['milvus_entities']=vectors
        people=[];clients=[]
        template=json.loads((old/'space-grants.json').read_text())['grants'];assert len(template)==1 and str(template[0]['space_id'])=='1867781'
        for number in range(args.employees):
            # Reuses only the real SSO protocol helper, not any synthetic retrieval/service.
            client,row=sign_in(base,config['SSO_GATEWAY_SECRET'],number)
            people.append(row);clients.append(client)
        payload={'grants':[{**template[0],'user_id':p['user_id'],'can_read':True} for p in people]}
        response=requests.post(base+'/internal/python/catalog/grants',json=payload,
            headers={'X-Backend-Internal-Token':config['BACKEND_INTERNAL_TOKEN'],'X-Catalog-Token':config['BACKEND_CATALOG_TOKEN']},timeout=10)
        response.raise_for_status()
        meta['test_grants']=args.employees;meta['source_ready']=ready
        (out/'environment.json').write_text(json.dumps(meta,indent=2),encoding='utf-8')
        (private/'identities.json').write_text(json.dumps(people),encoding='utf-8')
        initial=requests.get(base+'/api/performance/runtime',cookies={'JAVAQA_SESSION':people[0]['session'],'csrf-token':people[0]['csrf']},timeout=5)
        initial.raise_for_status();initial=initial.json();(out/'java-initial.json').write_text(json.dumps(initial,indent=2),encoding='utf-8')
        assert initial['admission']['enabled']==(args.admission=='on')
        for key,value in [('max_active',args.java_active),('max_queued',16),('max_per_user',3),('wait_ms',15000)]:assert initial['admission'][key]==value
        if args.workload.startswith('compute-'):
            warm=[];questions=(private/'questions.en.txt').read_text(encoding='utf-8').splitlines()
            assert len(questions)>=120 and len(set(questions))==len(questions),'Compute workload must use frozen low-repeat question strings'
            if args.validate_questions:
                validated=[]
                def validate_question(index):
                    person=people[index%len(people)]
                    with requests.Session() as client:
                        client.trust_env=False;client.cookies.update({'JAVAQA_SESSION':person['session'],'csrf-token':person['csrf']})
                        response=client.post(base+'/api/performance/ask',json=dict(chat_id=person['chat_id'],query=questions[index],top_k=5,weight_mode='fast'),headers={'x-csrf-token':person['csrf']},timeout=90)
                    response.raise_for_status();value=response.json()
                    assert value['status']=='success' and value['weight_mode']=='fast' and value['top_k_count']>0
                    return dict(index=index,status=value['status'],top_k_count=value['top_k_count'],timings=value['timings'])
                with ThreadPoolExecutor(max_workers=4) as pool:
                    for value in pool.map(validate_question,range(len(questions))):
                        validated.append(value)
                        (out/'question-preflight.json').write_text(json.dumps(validated,indent=2),encoding='utf-8')
                assert len(validated)==len(questions)
            def warm_one(index):
                response=clients[index].post(base+'/api/performance/ask',json=dict(chat_id=people[index]['chat_id'],query=questions[index],top_k=5,weight_mode='fast'),headers={'x-csrf-token':people[index]['csrf']},timeout=90)
                response.raise_for_status();value=response.json();assert value['status']=='success' and value['weight_mode']=='fast'
                counts=value['observation']['counts'];assert counts.get('reranker.device_cuda')==int(args.rerank_device.startswith('cuda'))
                assert counts.get('reranker.dtype_fp16')==int(args.rerank_dtype=='fp16')
                assert counts.get('embedding.device_cuda')==int(args.embedding_device.startswith('cuda'))
                return dict(timings=value['timings'],counts=counts)
            warm_count=min(args.employees,max(2,args.rerank_concurrency))
            with ThreadPoolExecutor(max_workers=warm_count) as pool:
                warm=list(pool.map(warm_one,range(warm_count)))
            (out/'external-warmup.json').write_text(json.dumps(warm,indent=2),encoding='utf-8')
        sampler=threading.Thread(target=monitor,args=(processes,out/'resources.csv',stop),daemon=True);sampler.start()
        observer=threading.Thread(target=observe_java,args=(base,people[0],out/'java-observations.jsonl',stop),daemon=True);observer.start()
        if args.workload.startswith('compute-'):
            gpu_observer=threading.Thread(target=observe_gpu,args=(out/'gpu-resources.csv',stop),daemon=True);gpu_observer.start()
        capacity_results=[];highest_stable=None;confirmations=False
        for round_number in range(1,(1 if args.workload=='capacity' else args.rounds)+1):
            scenarios=['closed','burst'] if args.workload=='normal' else ['overload','recovery'] if args.workload=='overload' else (['balanced','recovery-balanced','hotspot','recovery-hotspot'] if round_number%2 else ['hotspot','recovery-hotspot','balanced','recovery-balanced'])
            if args.workload=='capacity':scenarios=[('ladder-'+str(rate),rate,180) for rate in RATES]
            if args.workload=='compute-screen':scenarios=[f'compute-{rate}' for rate in (args.screen_rates or ([1,2,4,8] if args.preparation_only else [.5,.75,1,1.5,2]))]
            if args.workload=='compute-confirm':scenarios=[f'compute-{args.compute_rate}']
            if args.workload=='compute-burst':scenarios=['balanced','recovery-balanced']
            for model in scenarios:
                if args.workload=='capacity':
                    model,capacity_rate,capacity_duration=model
                name=f'r{round_number}-{model}';target=out/name
                load_model='arrival' if args.workload=='capacity' or model.startswith('compute-') else 'burst' if model in ['overload','balanced','hotspot'] else 'arrival' if model.startswith('recovery') else model
                command=[sys.executable,str(ROOT/'scripts/performance/jmeter/run.py'),'--base-url',base,'--identities-file',str(private/'identities.json'),
                    '--queries',str(private/'questions.en.txt'),'--users',str(args.employees),'--loops','2','--model',load_model,'--warmup','2' if model=='closed' else '0',
                    '--drain-seconds','15' if args.preparation_only else '60','--simulator-url',sim,'--environment-id',f'javaqa-real-85docs-771chunks-{args.employees}-employees-{args.workload}-v3',
                    '--output',str(target)]
                if args.preparation_only:command+=['--preparation-only']
                if args.jmeter_home:command+=['--jmeter-home',str(args.jmeter_home.resolve())]
                if args.workload=='normal':command+=['--max-p95-ms','30000','--max-overhead-p95-ms','26000']
                if model=='burst':command+=['--stages-file',str(ROOT/'scripts/performance/jmeter/enterprise-real-burst-v1.json')]
                if model=='overload':command+=['--stages-file',str(ROOT/'scripts/performance/jmeter/enterprise-overload-v1.json'),'--allow-admission-rejections']
                if model in ['balanced','hotspot']:command+=['--stages-file',str(ROOT/'scripts/performance/jmeter/enterprise-single-surge-v2.json'),'--allow-admission-rejections','--employee-pattern',model]
                if model.startswith('recovery-'):command+=['--rate','1','--duration-seconds','35','--max-p95-ms','30000','--max-overhead-p95-ms','26000']
                if model=='recovery':command+=['--rate','0.2','--duration-seconds','15']
                if args.workload=='capacity':command+=['--rate',str(capacity_rate),'--duration-seconds',str(capacity_duration),'--max-p95-ms','15000']
                measured_seconds=args.measurement_seconds or ((30 if args.preparation_only else 60) if args.workload=='compute-screen' else 180)
                if model.startswith('compute-'):command+=['--rate',model.removeprefix('compute-'),'--duration-seconds',str(measured_seconds),'--allow-admission-rejections']
                print('START',name,flush=True)
                initial=requests.get(base+'/api/performance/runtime',cookies={'JAVAQA_SESSION':people[0]['session'],'csrf-token':people[0]['csrf']},timeout=5)
                initial.raise_for_status();state=initial.json()
                assert state['sql_observation_enabled']==(args.sql_observation=='on')
                (out/(name+'-java-before.json')).write_text(json.dumps(state,indent=2),encoding='utf-8')
                with (out/(name+'-runner.log')).open('x',encoding='utf-8') as log:
                    load=subprocess.Popen(command,cwd=ROOT,env=env,stdout=log,stderr=subprocess.STDOUT)
                    try:load.wait(timeout=capacity_duration+180 if args.workload=='capacity' else measured_seconds+180 if args.workload.startswith('compute-') else 300)
                    except subprocess.TimeoutExpired:
                        if os.name=='nt':subprocess.run(['taskkill','/PID',str(load.pid),'/T','/F'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                        else:load.kill()
                        load.wait();raise RuntimeError('JMeter runner deadline; own load process tree stopped')
                    result=load
                summary=json.loads((target/'summary.json').read_text()) if (target/'summary.json').exists() else {}
                runs.append(dict(name=name,returncode=result.returncode,requests=summary.get('requests'),successes=summary.get('successes'),gate_failures=summary.get('gate_failures')))
                (out/'runs.json').write_text(json.dumps(runs,indent=2),encoding='utf-8')
                if result.returncode and not (model=='overload' and args.admission=='off') and not (args.workload in ['enterprise','capacity','compute-screen','compute-confirm','compute-burst'] and summary.get('requests',0)>0):
                    raise RuntimeError('JMeter real-KB gate failed: '+name)
                rows=[r for r in read_rows(target/'results.jtl') if r['label']=='probe']
                for row in rows:
                    if row['perf_outcome']!='success':continue
                    obs=json.loads(base64.b64decode(row['perf_observation_b64']))
                    assert obs['dropped_spans']==0 and not any(s['failed'] for s in obs['spans'])
                    assert any(s['name']=='reranker.predict' for s in obs['spans'])
                    assert any(s['name']=='retrieval.embedding' for s in obs['spans'])
                    assert obs['counts'].get('native.http_attempts',0)==0
                    if args.workload.startswith('compute-'):
                        assert obs['counts'].get('reranker.device_cuda')==int(args.rerank_device.startswith('cuda'))
                        assert obs['counts'].get('reranker.dtype_fp16')==int(args.rerank_dtype=='fp16')
                        assert obs['counts'].get('reranker.effective_cpu_threads')==torch_threads
                        assert obs['counts'].get('tool.max_workers')==args.tool_workers
                        assert obs['counts'].get('tool.max_pending')==16
                        assert obs['counts'].get('embedding.device_cuda')==int(args.embedding_device.startswith('cuda'))
                        assert obs['counts'].get('embedding.microbatch_enabled')==int(embedding_batching)
                        if embedding_batching:assert obs['counts'].get('embedding.workers')==args.embedding_workers
                        else:assert obs['counts'].get('embedding.concurrency_limit')==args.embedding_concurrency
                        assert obs['counts'].get('question_cache.hit',0)==0
                    assert (float(row['perf_delay_target_ms'])==float(row['perf_delay_actual_ms'])==0) if args.preparation_only else (3000<=float(row['perf_delay_target_ms'])<=4000 and float(row['perf_delay_actual_ms'])>=float(row['perf_delay_target_ms']))
                    if args.preparation_only:assert any(s['name']=='phase.payload_prepare' for s in obs['spans']) and not any(s['name']=='phase.generation' for s in obs['spans'])
                print('PASS' if result.returncode==0 else 'FAILED-GATES',name,summary['requests'],'successes',summary['successes'],'P95ms',summary['client_e2e_all_requests_ms']['p95'],flush=True)
                final=requests.get(base+'/api/performance/runtime',cookies={'JAVAQA_SESSION':people[0]['session'],'csrf-token':people[0]['csrf']},timeout=5)
                final.raise_for_status();state=final.json();(out/(name+'-java-final.json')).write_text(json.dumps(state,indent=2),encoding='utf-8')
                if state['admission']['active'] or state['admission']['queued']:
                    raise RuntimeError('Model admission budget did not drain')
                if args.admission=='on':
                    assert state['admission']['active_peak']<=args.java_active and state['admission']['queued_peak']<=16 and state['admission']['per_user_inflight_peak']<=3
                if args.workload=='compute-screen':
                    assert summary.get('unexpected_failure_rate')==0,'Unknown failures stop compute screen'
                    if summary['successes']!=summary['requests'] or summary['latency_success_only_ms']['client_e2e_ms']['p95']>15000 or summary['latency_success_only_ms']['java_admission_wait_ms']['p95']>2000 or summary['enterprise']['drain_after_injection_seconds']>10:
                        print('STOP_ASCENDING',name,flush=True);break
                if args.workload=='compute-confirm':
                    observations=[json.loads(line) for line in (out/'java-observations.jsonl').read_text(encoding='utf-8').splitlines()]
                    assessment=assess_capacity(summary,rows,observations,state,measured_seconds)
                    capacity_results.append(dict(name=name,rate=args.compute_rate,duration_seconds=measured_seconds,**assessment))
                    (out/'compute-confirmation.json').write_text(json.dumps(capacity_results,indent=2),encoding='utf-8')
                    print('COMPUTE_CONFIRM',assessment['passed'],assessment['gate_failures'],flush=True)
                if args.workload=='capacity':
                    observations=[json.loads(line) for line in (out/'java-observations.jsonl').read_text(encoding='utf-8').splitlines()]
                    assessment=assess_capacity(summary,rows,observations,state,capacity_duration)
                    capacity_results.append(dict(name=name,rate=capacity_rate,duration_seconds=capacity_duration,**assessment))
                    (out/'capacity.json').write_text(json.dumps(capacity_results,indent=2),encoding='utf-8')
                    print('CAPACITY',name,'passed',assessment['passed'],'gates',assessment['gate_failures'],flush=True)
                    if model.startswith('ladder'):
                        if assessment['passed']:highest_stable=capacity_rate
                        else:del scenarios[scenarios.index((model,capacity_rate,capacity_duration))+1:]
                        if (not assessment['passed'] or capacity_rate==RATES[-1]) and highest_stable is not None and not confirmations:
                            scenarios.extend((f'confirm-{i}',highest_stable,300) for i in range(1,4));confirmations=True
        for client,person in zip(clients,people):
            response=client.get(base+'/api/chats/'+person['chat_id'],timeout=5);response.raise_for_status()
            assert len(response.json()['messages'])==1 and not any(m['role']=='assistant' for m in response.json()['messages'])
        response=requests.get(sim+'/metrics',headers={'Authorization':'Bearer '+config['SIMULATOR_TOKEN']},timeout=5);response.raise_for_status()
        (out/'simulator-final.prom').write_text(response.text,encoding='utf-8')
        status='completed-with-gate-failures' if any(r['returncode'] for r in runs) else 'passed-real-kb-baseline'
        if args.workload=='capacity':
            confirmed=[r for r in capacity_results if r['name'].startswith('r1-confirm')]
            status='capacity-calibrated' if len(confirmed)==3 and all(r['passed'] for r in confirmed) else 'capacity-not-confirmed'
        if args.workload=='compute-screen':status='compute-screen-completed-not-confirmed-capacity'
        if args.workload=='compute-confirm':status='compute-confirmed' if capacity_results and all(r['passed'] for r in capacity_results) else 'compute-not-confirmed'
        (out/'completion.json').write_text(json.dumps(dict(status=status,runs=len(runs),employees=args.employees,no_assistant_answers_in_test_chats=True),indent=2),encoding='utf-8')
    except Exception as error:
        (out/'interruption.json').write_text(json.dumps(dict(status='failed-or-interrupted',error_type=type(error).__name__,reason=str(error) if isinstance(error,RuntimeError) else 'Inspect private logs; no source exports in archive'),indent=2),encoding='utf-8')
        raise
    finally:
        stop.set()
        if sampler:sampler.join(timeout=10)
        if observer:observer.join(timeout=10)
        if gpu_observer:gpu_observer.join(timeout=10)
        for _,p in reversed(processes):
            if p.poll() is None:
                if os.name=='nt':subprocess.run(['taskkill','/PID',str(p.pid),'/T','/F'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                else:p.terminate()
            try:p.wait(timeout=10)
            except subprocess.TimeoutExpired:p.kill();p.wait()
        for log in logs:log.close()
        # Business logs remain private; archive only content-free health diagnostics.
        diagnostics={}
        for name,_ in commands:
            path=private/(name+'.log')
            if path.exists():
                text=path.read_text(encoding='utf-8',errors='replace')
                diagnostics[name]=dict(log_sha256=digest(path),rerank_degraded_count=text.count('RERANK_DEGRADED'),traceback_count=text.count('Traceback (most recent call last)'))
        (out/'private-log-health.json').write_text(json.dumps(diagnostics,indent=2),encoding='utf-8')
    failed=status in {'capacity-not-confirmed','compute-not-confirmed'} if args.workload in {'capacity','compute-confirm'} else any(r['returncode'] for r in runs)
    print(f'{"COMPLETED-WITH-FAILURES" if failed else "PASS"}: real existing KB / {args.employees} development employees; output '+str(out),flush=True)
    return 1 if failed else 0


if __name__=='__main__':raise SystemExit(main())
