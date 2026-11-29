"""Isolated multi-employee JMeter facility baseline, NOT real-KB capacity acceptance.

Real Java/H2/session/CSRF/local space authority, controlled Python retrieval,
independent 3-4s simulator. Never changes an existing user's grants or database.
"""
from concurrent.futures import ThreadPoolExecutor
import argparse
import csv
import hashlib
import hmac
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import time

import requests

from smoke import ROOT, free_port, temporary_services
from jmeter.jtl import read_rows

QUERY = "What is the review deadline?"
DOCS = [dict(doc_id=f"fixture-doc-{i}", title=f"Controlled department {i}",
             content=f"The department {i} review deadline is Friday.", source_version=1,
             source_url=f"https://example.atlassian.net/wiki/spaces/{i}/pages/{i}/Policy",
             metadata={"space_id": str(101+i)}) for i in range(2)]

FIXTURE_APP = '''
import hashlib,json,os
from types import SimpleNamespace
from fastapi import FastAPI
from fastapi.responses import JSONResponse
from fastapi import HTTPException
from agent.api.performance_routes import router
from agent.api.chat_routes import get_agent
from agent.service.backend_authority import BackendAuthority
from agent.service.permission_service import PermissionService,PermissionResolutionError
from agent.service.access_guard import CURRENT_ACCESS_GUARD
from agent.schemas.tool_execution import Evidence
from agent.service.source_access import SourceAccessProvider
documents=json.loads(os.environ['ENTERPRISE_FIXTURE_DOCUMENTS'])
provider=SourceAccessProvider(mode='confluence_space_local',document_loader=lambda id:next((d for d in documents if d['doc_id']==id),None))
permissions=PermissionService(authority=BackendAuthority(),source_provider=provider)
def retrieve(**kwargs):
    guard=CURRENT_ACCESS_GUARD.get()
    args=guard.prepare_tool('search_documents',kwargs['arguments'])
    rows=[Evidence(doc_id=d['doc_id'],chunk_id=d['doc_id']+'_chunk_0',title=d['title'],content=d['content'],score=.9,
        source_version=1,content_hash=hashlib.sha256(d['content'].encode()).hexdigest(),retrieval_query=args['query'],retrieval_mode='hybrid')
        for d in documents if d['doc_id'] in args['filters']['doc_ids']]
    guard.capture_tool('search_documents',{},rows)
    return SimpleNamespace(success=True,evidence=rows)
app=FastAPI();app.include_router(router,prefix='/api/internal')
app.dependency_overrides[get_agent]=lambda:SimpleNamespace(permission_service=permissions,tool_executor=SimpleNamespace(execute=retrieve))
@app.exception_handler(PermissionResolutionError)
async def denied(request,error):
    print('fixture_permission_failure status='+str(error.status_code)+' code='+error.code,flush=True)
    return JSONResponse({'detail':error.code},status_code=error.status_code)
@app.exception_handler(HTTPException)
async def http_error(request,error):
    import re
    code=error.detail if isinstance(error.detail,str) and re.fullmatch('[a-z][a-z0-9_]{0,79}',error.detail) else 'unclassified'
    print('fixture_http_failure status='+str(error.status_code)+' code='+code,flush=True)
    return JSONResponse({'detail':error.detail},status_code=error.status_code)
@app.get('/health')
def health():return {'fixture':'enterprise-two-spaces-controlled-retrieval-v1'}
'''


def expected_hash(doc):
    sys.path.insert(0,str(ROOT/"agent"))
    from agent.schemas.tool_execution import Evidence
    row=Evidence(doc_id=doc['doc_id'],chunk_id=doc['doc_id']+'_chunk_0',title=doc['title'],content=doc['content'],score=.9,
        source_version=1,content_hash=hashlib.sha256(doc['content'].encode()).hexdigest(),retrieval_query=QUERY,retrieval_mode='hybrid')
    return hashlib.sha256(json.dumps([row.model_dump(mode='json')],sort_keys=True,ensure_ascii=False,separators=(',',':')).encode()).hexdigest()


def sign_in(base, secret, number):
    user=f"fixture-employee-{number:03d}"
    client=requests.Session();client.trust_env=False
    client.get(base+'/api/session',timeout=5).raise_for_status()
    body=json.dumps(dict(userId=user,username=user,name=user,email=user+'@example.invalid'),sort_keys=True,separators=(',',':'))
    stamp=str(int(time.time()));nonce=secrets.token_hex(16)
    signature=hmac.new(secret.encode(),(stamp+'\n'+nonce+'\n'+body).encode(),hashlib.sha256).hexdigest()
    login=client.post(base+'/api/auth/sso/login',data=body,headers={'Content-Type':'application/json','X-SSO-Timestamp':stamp,'X-SSO-Nonce':nonce,'X-SSO-Signature':signature},timeout=5)
    assert login.status_code==200 and login.json()['user']['id']==user, 'signed_sso_failed'
    # Read the CSRF token after session ID rotation.
    client.get(base+'/api/session',timeout=5).raise_for_status()
    csrf=client.cookies.get('csrf-token')
    result=client.post(base+'/api/chats',headers={'x-csrf-token':csrf},json={'input':'Isolated enterprise performance fixture','weight_mode':'fast'},timeout=5)
    result.raise_for_status()
    row=dict(user_id=user,session=client.cookies.get('JAVAQA_SESSION'),csrf=csrf,chat_id=result.json()['id'])
    return client,row


def metrics(base,token):
    response=requests.get(base+'/metrics',headers={'Authorization':'Bearer '+token},timeout=5)
    response.raise_for_status()
    return {line.split()[0]:float(line.split()[1]) for line in response.text.splitlines() if line and not line.startswith('#') and '{' not in line}


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--rounds',type=int,default=3,choices=range(1,4))
    parser.add_argument('--security-only',action='store_true')
    args=parser.parse_args()
    output=args.output.resolve();output.mkdir(parents=True,exist_ok=False)
    jar=ROOT/'backend/target/backend-0.1.0-SNAPSHOT.jar'
    if not jar.exists():raise SystemExit('Build the Java jar before this fixture run')
    metadata=dict(profile='controlled-enterprise-fixture-v1',not_real_kb_capacity=True,weight_mode='fast',employees=10,
        data_sha256=hashlib.sha256(json.dumps(DOCS,sort_keys=True).encode()).hexdigest(),java_jar_sha256=hashlib.sha256(jar.read_bytes()).hexdigest(),
        exclusions=['real embedding/Milvus/reranker','real answer quality','multi-instance','Redis','RocketMQ','production long-term stability'])
    (output/'fixture-manifest.json').write_text(json.dumps(metadata,indent=2),encoding='utf-8')
    simulator_port,python_port,java_port=free_port(),free_port(),free_port()
    reports=[];security=[];credentials=[]
    with temporary_services() as directory:
        temp=Path(directory)
        (temp/'fixture_app.py').write_text(FIXTURE_APP,encoding='utf-8')
        seed=[]
        for number in range(10):
            seed.append(f"INSERT INTO app_space_grants(user_id,site,space_id,can_read,updated_at) VALUES('fixture-employee-{number:03d}','example.atlassian.net','{101+number%2}',TRUE,0);")
        for doc in DOCS:
            seed.append(f"INSERT INTO app_document_sources(doc_id,site,space_id,active,source_version,content_hash,sync_token,updated_at) VALUES('{doc['doc_id']}','example.atlassian.net','{doc['metadata']['space_id']}',TRUE,'1','{hashlib.sha256(doc['content'].encode()).hexdigest()}','fixture',0);")
        (temp/'seed.sql').write_text('\n'.join(seed),encoding='utf-8')
        (temp/'queries.txt').write_text(QUERY+'\n',encoding='utf-8')
        env={**os.environ,'PYTHONPATH':os.pathsep.join(str(p) for p in (temp,ROOT,ROOT/'agent',ROOT/'toolset',ROOT/'data-pipeline')),
            'HOST':'127.0.0.1','SIMULATOR_TOKEN':secrets.token_hex(32),'SIMULATOR_PORT':str(simulator_port),'SIMULATOR_HOST':'127.0.0.1',
            'SIMULATOR_MIN_DELAY_SECONDS':'3','SIMULATOR_MAX_DELAY_SECONDS':'4','SIMULATOR_MAX_INFLIGHT':'100',
            'PERFORMANCE_TEST_ENABLED':'true','ALLOW_DEV_LOGIN':'false','SESSION_COOKIE_SECURE':'false',
            'BACKEND_HOST':'127.0.0.1','BACKEND_PORT':str(java_port),'BACKEND_DATABASE_URL':'jdbc:h2:file:'+(temp/'database').as_posix(),
            'BACKEND_ATTACHMENT_DIR':str(temp/'attachments'),'SPRING_SQL_INIT_DATA_LOCATIONS':(temp/'seed.sql').as_uri(),
            'SSO_GATEWAY_SECRET':secrets.token_hex(32),'AGENT_API_KEY':secrets.token_hex(32),'AGENT_INTERNAL_TOKEN':secrets.token_hex(32),
            'BACKEND_INTERNAL_TOKEN':secrets.token_hex(32),'BACKEND_BASE_URL':f'http://127.0.0.1:{java_port}',
            'PYTHON_SERVICE_URL':f'http://127.0.0.1:{python_port}','PERFORMANCE_SIMULATOR_URL':f'http://127.0.0.1:{simulator_port}',
            'ENTERPRISE_FIXTURE_DOCUMENTS':json.dumps(DOCS)}
        base=env['BACKEND_BASE_URL'];sim=env['PERFORMANCE_SIMULATOR_URL']
        commands=[([sys.executable,'-m','infrastructure.model_simulator'],'simulator'),
            ([sys.executable,'-m','uvicorn','fixture_app:app','--host','127.0.0.1','--port',str(python_port),'--no-access-log'],'python'),
            ([shutil.which('java'),'-Djdk.httpclient.HttpClient.log=errors','-jar',str(jar)],'java')]
        processes=[];logs=[]
        try:
            for command,name in commands:
                log=(temp/(name+'.log')).open('w',encoding='utf-8');logs.append(log)
                processes.append(subprocess.Popen(command,cwd=temp,env=env,stdout=log,stderr=subprocess.STDOUT))
            deadline=time.monotonic()+60
            while time.monotonic()<deadline:
                try:
                    if all(requests.get(url,timeout=1).status_code==200 for url in (base+'/ready',env['PYTHON_SERVICE_URL']+'/health',sim+'/health')):break
                except requests.RequestException:pass
                if any(p.poll() is not None for p in processes):raise RuntimeError('fixture_service_exited')
                time.sleep(.2)
            else:raise RuntimeError('fixture_startup_deadline')
            clients=[];people=[]
            for number in range(10):
                client,row=sign_in(base,env['SSO_GATEWAY_SECRET'],number)
                row['expected_top_k_sha256']=expected_hash(DOCS[number%2])
                clients.append(client);people.append(row)
                credentials += [row['session'],row['csrf']]
            assert people[0]['expected_top_k_sha256'] != people[1]['expected_top_k_sha256']
            (temp/'identities.json').write_text(json.dumps(people),encoding='utf-8')

            def probe(client,row,csrf=True,chat=None):
                return client.post(base+'/api/performance/ask',headers={'x-csrf-token':row['csrf']} if csrf else {},
                    json=dict(chat_id=chat or row['chat_id'],query=QUERY,top_k=5,weight_mode='fast'),timeout=65)

            def check(name,condition,**details):
                security.append(dict(case=name,passed=bool(condition),**details))
                (output/'security.json').write_text(json.dumps(security,indent=2),encoding='utf-8')
                if not condition:raise RuntimeError('security_fixture_failed: '+name)

            response=clients[0].get(base+'/api/chats/'+people[1]['chat_id'],timeout=5)
            check('cross_employee_private_chat_denied',response.status_code in (403,404),status=response.status_code)
            response=probe(clients[0],people[0],chat=people[1]['chat_id'])
            check('cross_employee_model_call_denied',response.status_code in (403,404),status=response.status_code)
            response=probe(clients[0],people[0],csrf=False)
            check('missing_csrf_denied',response.status_code==403,status=response.status_code)
            denied,denied_row=sign_in(base,env['SSO_GATEWAY_SECRET'],90)
            credentials += [denied_row['session'],denied_row['csrf']]
            before=metrics(sim,env['SIMULATOR_TOKEN'])['javaqa_simulator_completed']
            response=probe(denied,denied_row)
            check('no_space_grant_does_not_generate',response.status_code in (403,404) or response.status_code==200 and response.json().get('status')=='no_context',status=response.status_code)
            check('unauthorized_did_not_reach_simulator',metrics(sim,env['SIMULATOR_TOKEN'])['javaqa_simulator_completed']==before)
            for i in range(2):
                response=probe(clients[i],people[i]);value=response.json()
                check('department_'+str(i)+'_evidence_isolated',response.status_code==200 and value.get('top_k_sha256')==people[i]['expected_top_k_sha256'] and value.get('weight_mode')=='fast' and value.get('persisted') is False)
            for action,number in [('cancel',91),('logout',92)]:
                # New session/chat for an explicitly authorized synthetic actor.
                client,row=sign_in(base,env['SSO_GATEWAY_SECRET'],number%10)
                credentials += [row['session'],row['csrf']]
                before=metrics(sim,env['SIMULATOR_TOKEN'])['javaqa_simulator_active']
                with ThreadPoolExecutor(max_workers=1) as pool:
                    future=pool.submit(probe,client,row)
                    limit=time.monotonic()+10
                    while metrics(sim,env['SIMULATOR_TOKEN'])['javaqa_simulator_active']<=before:
                        if future.done() or time.monotonic()>limit:raise RuntimeError('probe_did_not_enter_simulator')
                        time.sleep(.05)
                    # Use a separate HTTP session to avoid requests.Session concurrent mutation.
                    cookies={'JAVAQA_SESSION':row['session'],'csrf-token':row['csrf']}
                    if action=='cancel':
                        result=requests.post(base+'/api/chats/'+row['chat_id']+'/cancel',cookies=cookies,headers={'x-csrf-token':row['csrf']},timeout=5)
                    else:result=requests.delete(base+'/api/session',cookies=cookies,headers={'x-csrf-token':row['csrf']},timeout=5)
                    check(action+'_request_accepted',result.status_code==200,status=result.status_code)
                    response=future.result(timeout=20)
                check(action+'_during_wait_blocks_release',response.status_code in (401,403,404,409),status=response.status_code)

            if not args.security_only:
                for iteration in range(1,args.rounds+1):
                    for track,model,loops in [('chat-read','closed',2),('retrieval','closed',2),('retrieval','burst',2)]:
                        folder=output/f'r{iteration}-{track}-{model}'
                        command=[sys.executable,str(ROOT/'scripts/performance/jmeter/run.py'),'--base-url',base,'--identities-file',str(temp/'identities.json'),
                            '--queries',str(temp/'queries.txt'),'--users','10','--loops',str(loops),'--track',track,'--model',model,'--warmup','0',
                            '--drain-seconds','15','--environment-id','controlled-enterprise-two-spaces-v1','--simulator-url',sim,'--output',str(folder),
                            '--max-p95-ms','10000']
                        if track=='retrieval':command+=['--max-overhead-p95-ms','5000']
                        if model=='burst':command+=['--stages-file',str(ROOT/'scripts/performance/jmeter/enterprise-burst-v1.json')]
                        with (output/(folder.name+'-runner.log')).open('w',encoding='utf-8') as console:
                            result=subprocess.run(command,cwd=ROOT,env=env,stdout=console,stderr=subprocess.STDOUT,timeout=150)
                        summary=json.loads((folder/'summary.json').read_text(encoding='utf-8')) if (folder/'summary.json').exists() else {}
                        reports.append(dict(name=folder.name,returncode=result.returncode,requests=summary.get('requests'),successes=summary.get('successes'),gate_failures=summary.get('gate_failures')))
                        (output/'runs.json').write_text(json.dumps(reports,indent=2),encoding='utf-8')
                        if result.returncode:raise RuntimeError('jmeter_fixture_failed: '+folder.name)
                        if track=='retrieval':
                            rows=read_rows(folder/'results.jtl')
                            measured=[r for r in rows if r['label']=='probe']
                            check(folder.name+'_simulator_delay_contract',all(3000<=float(r['perf_delay_target_ms'])<=4000 and float(r['perf_delay_actual_ms'])>=float(r['perf_delay_target_ms']) for r in measured))
            for i,client in enumerate(clients):
                response=client.get(base+'/api/chats/'+people[i]['chat_id'],timeout=5);response.raise_for_status()
                messages=response.json()['messages']
                check('employee_'+str(i)+'_no_simulated_answer_persisted',len(messages)==1 and all(m.get('role')!='assistant' for m in messages))
            metadata['simulator_metrics']=metrics(sim,env['SIMULATOR_TOKEN'])
            (output/'completion.json').write_text(json.dumps(dict(status='passed',runs=len(reports),security_checks=len(security),**metadata),indent=2),encoding='utf-8')
        except Exception as error:
            (output/'interruption.json').write_text(json.dumps(dict(status='failed_or_interrupted',error_type=type(error).__name__,reason=str(error) if isinstance(error,RuntimeError) else 'See redacted service logs'),indent=2),encoding='utf-8')
            raise
        finally:
            for process in reversed(processes):
                if process.poll() is None:
                    if os.name=='nt':subprocess.run(['taskkill','/PID',str(process.pid),'/T','/F'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                    else:process.terminate()
                try:process.wait(timeout=10)
                except subprocess.TimeoutExpired:process.kill();process.wait()
            for log in logs:log.close()
            forbidden=credentials+[env[key] for key in ('SIMULATOR_TOKEN','SSO_GATEWAY_SECRET','AGENT_API_KEY','AGENT_INTERNAL_TOKEN','BACKEND_INTERNAL_TOKEN')]
            for _,name in commands:
                text=(temp/(name+'.log')).read_text(encoding='utf-8',errors='replace')
                for secret in forbidden:
                    if secret:text=text.replace(secret,'[redacted]')
                (output/(name+'-service.log')).write_text(text,encoding='utf-8')
            # ZIP source snapshots intentionally contain the public synthetic fixture source;
            # all other exported files must exclude cookies and generated service secrets.
            for path in output.rglob('*'):
                if path.is_file() and path.suffix!='.zip':
                    data=path.read_bytes()
                    if any(value.encode() in data for value in forbidden if value):raise RuntimeError('private_credential_leaked_to_artifacts')
    print('PASS: isolated enterprise fixture; reports at '+str(output))


if __name__=='__main__':main()
