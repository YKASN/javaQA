"""Paired JMeter chat-window diagnostic on controlled English history, not real-KB capacity.

Uses the real Java API, signed SSO, session, CSRF and context authorization. No Python,
generation or simulator is called. Every cohort has its own disposable H2 database and cache namespace.
"""
from pathlib import Path
import argparse
import hashlib
import json
import os
import secrets
import shutil
import subprocess
import socket
import sys
import time

import requests

from enterprise_fixture import sign_in
from smoke import ROOT, free_port, temporary_services


def seed_history(employees):
    statements=[]
    proof={'type':'data-evidence-provenance','data':{'schema_version':'evidence.provenance.v1','complete':True,'dependencies':[]}}
    buckets=[]
    for i in range(employees):
        user=f'fixture-employee-{i:03d}';chat=f'context-fixture-{i:03d}'
        rounds=(1,12,100,1000)[i%4];buckets.append(rounds)
        statements.append(f"INSERT INTO app_users(id,username,name,email) VALUES('{user}','{user}','{user}','{user}@example.invalid');")
        statements.append(f"INSERT INTO app_chats(id,owner_id,title,created_at,updated_at,content_version,detail_version,next_seq) VALUES('{chat}','{user}','Controlled context fixture',0,0,{rounds*2},{rounds*2},{rounds*2+1});")
        for seq in range(1,rounds*2+1):
            role='user' if seq%2 else 'assistant'
            # Hand-authored fixture, never simulator/model output or an enterprise-source export.
            parts=json.dumps([{'type':'text','text':f'Controlled history record {seq}. '+('Review the documented workflow and approval responsibility. '*40)},proof],separators=(',',':'))
            statements.append(f"INSERT INTO app_messages(id,chat_id,seq,revision,role,parts,created_at) VALUES('{chat}:m{seq}','{chat}',{seq},1,'{role}','{parts.replace(chr(39),chr(39)*2)}',0);")
    return '\n'.join(statements),buckets


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--redis-port',type=int,required=True)
    parser.add_argument('--jmeter-home',type=Path,help='Use an already verified pinned JMeter distribution')
    parser.add_argument('--employees',type=int,default=10,choices=range(2,31))
    parser.add_argument('--loops',type=int,default=20)
    parser.add_argument('--rounds',type=int,default=3,choices=range(1,4))
    args=parser.parse_args();
    with socket.create_connection(('127.0.0.1',args.redis_port),timeout=2) as connection:
        connection.sendall(b'*1\r\n$4\r\nPING\r\n')
        if connection.recv(64)!=b'+PONG\r\n':raise RuntimeError('context_fixture_redis_not_ready')
    out=args.output.resolve();out.mkdir(parents=True,exist_ok=False)
    jar=args.jar.resolve();seed,buckets=seed_history(args.employees)
    manifest={'profile':'controlled-chat-window-paired-v2','not_real_kb_capacity':True,'weight_mode':'fast','employees':args.employees,
              'history_rounds_by_slot':buckets,'seed_sha256':hashlib.sha256(seed.encode()).hexdigest(),
              'jar_sha256':hashlib.sha256(jar.read_bytes()).hexdigest(),'rounds':args.rounds,'loops':args.loops,
              'window_mode':'messages','history_mode':'sync','model_calls':0,'simulator_calls':0,
              'comparison':'bounded SQL versus Redis List with identical history and authorization; no retrieval capacity claim'}
    (out/'fixture-manifest.json').write_text(json.dumps(manifest,indent=2)+'\n',encoding='utf-8')
    records=[]
    for iteration in range(1,args.rounds+1):
        for enabled in ((False,True) if iteration%2 else (True,False)):
            name=f'r{iteration}-'+('redis' if enabled else 'sql');port=free_port();base=f'http://127.0.0.1:{port}'
            with temporary_services() as directory:
                private=Path(directory);(private/'seed.sql').write_text(seed,encoding='utf-8')
                (private/'queries.txt').write_text('Controlled context window read.\n',encoding='utf-8')
                env={**os.environ,'BACKEND_HOST':'127.0.0.1','BACKEND_PORT':str(port),
                     'BACKEND_DATABASE_URL':'jdbc:h2:file:'+(private/'database').as_posix(),'SPRING_PROFILES_ACTIVE':'default',
                     'SPRING_SQL_INIT_DATA_LOCATIONS':(private/'seed.sql').as_uri(),'SPRING_FLYWAY_ENABLED':'false',
                     'SSO_GATEWAY_SECRET':secrets.token_hex(32),'SESSION_COOKIE_SECURE':'false','ALLOW_DEV_LOGIN':'false',
                     'PERFORMANCE_TEST_ENABLED':'true','MODEL_GUARD_ENABLED':'false','PYTHON_SERVICE_URL':'http://127.0.0.1:1',
                     'CHAT_CONTEXT_CACHE_ENABLED':str(enabled).lower(),'CHAT_DETAIL_CACHE_ENABLED':'false',
                     'KNOWLEDGE_METADATA_CACHE_ENABLED':'false','CHAT_NEGATIVE_CACHE_ENABLED':'false','CHAT_REDISSON_ENABLED':'true',
                     'CHAT_BLOOM_MODE':'off','CHAT_HISTORY_MODE':'sync','CHAT_HISTORY_ROCKET_ENABLED':'false',
                     'CHAT_CACHE_NAMESPACE':'javaqa:context-diagnostic:'+secrets.token_hex(8),'CHAT_CONTEXT_WINDOW_MODE':'messages',
                     'REDIS_HOST':'127.0.0.1','REDIS_PORT':str(args.redis_port),'BACKEND_ATTACHMENT_DIR':str(private/'attachments')}
                cookies=[];clients=[]
                with (private/'java.log').open('w',encoding='utf-8') as log:
                    process=subprocess.Popen([shutil.which('java'),'-Xms128m','-Xmx768m','-jar',str(jar)],cwd=private,env=env,
                        stdout=log,stderr=subprocess.STDOUT,stdin=subprocess.DEVNULL,
                        creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0)
                try:
                    deadline=time.monotonic()+90
                    while time.monotonic()<deadline:
                        if process.poll() is not None:raise RuntimeError('context_fixture_service_exited')
                        try:
                            if requests.get(base+'/ready',timeout=1).status_code==200:break
                        except requests.RequestException:pass
                        time.sleep(.2)
                    else:raise RuntimeError('context_fixture_startup_deadline')
                    people=[]
                    for slot in range(args.employees):
                        client,person=sign_in(base,env['SSO_GATEWAY_SECRET'],slot);clients.append(client);person['chat_id']=f'context-fixture-{slot:03d}'
                        result=client.post(base+'/api/performance/context',headers={'x-csrf-token':person['csrf']},json={'chat_id':person['chat_id'],'weight_mode':'fast'},timeout=10)
                        result.raise_for_status();first=result.json();person['expected_context_sha256']=first['context_sha256'];people.append(person)
                        if enabled:
                            checked=client.post(base+'/api/performance/context',headers={'x-csrf-token':person['csrf']},json={'chat_id':person['chat_id'],'weight_mode':'fast'},timeout=10)
                            checked.raise_for_status();cached=checked.json()
                            if not cached.get('cache_enabled') or cached.get('cache_metrics',{}).get('hit',0)<=first.get('cache_metrics',{}).get('hit',0):
                                raise RuntimeError('context_fixture_cache_hit_not_proven')
                            if cached['context_sha256']!=person['expected_context_sha256']:raise RuntimeError('context_fixture_cache_digest_changed')
                        cookies.extend([person['session'],person['csrf']])
                    (private/'identities.json').write_text(json.dumps(people),encoding='utf-8')
                    cmd=[sys.executable,str(ROOT/'scripts/performance/jmeter/run.py'),'--base-url',base,'--identities-file',str(private/'identities.json'),
                         '--queries',str(private/'queries.txt'),'--track','context-read','--weight-mode','fast','--users',str(args.employees),
                         '--loops',str(args.loops),'--model','closed','--warmup','0','--environment-id','controlled-chat-window-v2',
                         '--output',str(out/name)]
                    if args.jmeter_home:cmd.extend(['--jmeter-home',str(args.jmeter_home.resolve())])
                    with (out/(name+'-runner.log')).open('w',encoding='utf-8') as log:
                        result=subprocess.run(cmd,cwd=ROOT,env=env,stdout=log,stderr=subprocess.STDOUT,timeout=240)
                    summary=json.loads((out/name/'summary.json').read_text())
                    row={'name':name,'cache_enabled':enabled,'exit_code':result.returncode,'requests':summary['requests'],'successes':summary['successes'],
                         'e2e_ms':summary['client_e2e_all_requests_ms'],'context_load_ms':summary['latency_success_only_ms']['context_load_ms'],
                         'gate_failures':summary['gate_failures']}
                    if enabled:
                        checked=clients[0].post(base+'/api/performance/context',headers={'x-csrf-token':people[0]['csrf']},json={'chat_id':people[0]['chat_id'],'weight_mode':'fast'},timeout=10)
                        checked.raise_for_status();row['cache_metrics']=checked.json().get('cache_metrics',{})
                        if row['cache_metrics'].get('hit',0)<args.employees*args.loops:raise RuntimeError('context_fixture_insufficient_cache_hits')
                        if any(v for k,v in row['cache_metrics'].items() if 'bypass' in k):raise RuntimeError('context_fixture_cache_bypassed')
                    records.append(row);(out/'cohorts.json').write_text(json.dumps(records,indent=2)+'\n')
                    if result.returncode:raise RuntimeError('context_jmeter_gate_failed')
                    print(name+': completed '+str(row['successes'])+' controlled context reads',flush=True)
                except Exception as error:
                    (out/(name+'-interruption.json')).write_text(json.dumps({'state':'failed_or_interrupted','type':type(error).__name__,
                        'reason':str(error) if isinstance(error,RuntimeError) else 'See redacted diagnostic logs'})+'\n')
                    raise
                finally:
                    for client in clients:client.close()
                    if process.poll() is None:process.terminate()
                    try:process.wait(timeout=10)
                    except subprocess.TimeoutExpired:process.kill();process.wait()
                    text=(private/'java.log').read_text(encoding='utf-8',errors='replace')
                    for secret in cookies+[env['SSO_GATEWAY_SECRET']]:text=text.replace(secret,'[redacted]')
                    (out/(name+'-java.log')).write_text(text,encoding='utf-8')
    print('Completed controlled diagnostic; inspect cohorts.json. This is not real-KB capacity acceptance.')


if __name__=='__main__':main()
