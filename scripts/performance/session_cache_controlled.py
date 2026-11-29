"""MySQL cold/warm/steady JMeter context comparison; controlled history, not real-KB capacity.

Uses the real Java API, signed SSO, session, CSRF and context authorization. No Python,
generation or simulator is called. Every cohort has its own retained isolated MySQL database and cache namespace.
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


from chat_context_fixture import seed_history

def redis_command_stats(port):
    """Numeric counters only; no MONITOR, keys, sessions, command arguments or payloads."""
    with socket.create_connection(('127.0.0.1',port),timeout=2) as connection:
        connection.sendall(b'*2\r\n$4\r\nINFO\r\n$12\r\ncommandstats\r\n')
        stream=connection.makefile('rb');header=stream.readline()
        if not header.startswith(b'$'):raise RuntimeError('redis_commandstats_unavailable')
        raw=stream.read(int(header[1:].strip())).decode('utf-8');result={}
        for line in raw.splitlines():
            if not line.startswith('cmdstat_'):continue
            name,fields=line.split(':',1);values=dict(x.split('=',1) for x in fields.split(','))
            result[name[8:]]={k:float(v) if '.' in v else int(v) for k,v in values.items()}
        return result


def mysql(args, sql, database=None):
    command=[str(args.mysql_client),'--defaults-extra-file='+str(args.mysql_admin_file.resolve()),'--default-character-set=utf8mb4','--raw','--skip-column-names']
    if database:command.append(database)
    result=subprocess.run(command,input=sql,encoding='utf-8',stdout=subprocess.PIPE,stderr=subprocess.PIPE)
    if result.returncode:raise RuntimeError('isolated_mysql_operation_failed')
    return result.stdout



def validate_storage(args, output):
    database=Path(mysql(args,'SELECT @@datadir;').strip())
    temporary=args.runtime_temp or Path(__import__('tempfile').gettempdir())
    checked={}
    for label,path in [('database',database),('temporary',temporary),('output',output.parent)]:
        path=path.resolve()
        while not path.exists():path=path.parent
        free=shutil.disk_usage(path).free;checked[label]=free
        if free<2*1024**3:raise RuntimeError('insufficient_disk_for_context_experiment:'+label)
    return checked


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--redis-port',type=int,required=True)
    parser.add_argument('--jmeter-home',type=Path,help='Use an already verified pinned JMeter distribution')
    parser.add_argument('--employees',type=int,default=30,choices=range(2,31))
    parser.add_argument('--mysql-port',type=int,default=13306)
    parser.add_argument('--runtime-temp',type=Path)
    parser.add_argument('--mysql-client',type=Path,required=True)
    parser.add_argument('--mysql-admin-file',type=Path,required=True)
    parser.add_argument('--mysql-private',type=Path,required=True)
    parser.add_argument('--prewarm-seconds',type=int,default=60)
    parser.add_argument('--steady-seconds',type=int,default=180)
    parser.add_argument('--redis-timeout-ms',type=int,default=100,choices=range(50,1001))
    parser.add_argument('--comparison',choices=['cache'],default='cache')
    parser.add_argument('--identity-redis',action='store_true',help='Redis cohort also uses Redis login sessions and identity/chat profiles; changes the comparison scope')
    parser.add_argument('--profile-ladder',action='store_true',help='Four diagnostic variants: SQL, window, window+profiles, window+profiles+Session; no legacy inline fault test')
    parser.add_argument('--optimization-pairs',action='store_true',help='Same-JAR old/new cache paths with window/profiles/Redis Session enabled in both variants')
    parser.add_argument('--check-storage-only',action='store_true')
    parser.add_argument('--diagnostics',action='store_true')
    parser.add_argument('--drain-seconds',type=int,default=65)
    parser.add_argument('--rate',type=float,default=30)
    parser.add_argument('--rounds',type=int,default=3,choices=range(1,4))
    args=parser.parse_args();
    if not (30<=args.prewarm_seconds<=600 and 60<=args.steady_seconds<=3600 and 1<=args.rate<=100):parser.error('invalid steady protocol')
    if args.runtime_temp:
        import tempfile
        args.runtime_temp.mkdir(parents=True,exist_ok=True);tempfile.tempdir=str(args.runtime_temp.resolve())
    credentials=json.loads(args.mysql_private.read_text(encoding='utf-8'))
    if credentials['username']!='javaqa_session_cache_20261103':parser.error('expected isolated cache test account')
    storage=validate_storage(args,args.output.resolve())
    if args.check_storage_only:
        print(json.dumps({'storage_free_bytes':storage,'minimum_bytes':2*1024**3}));return
    def redis_ready():
        with socket.create_connection(('127.0.0.1',args.redis_port),timeout=2) as connection:
            connection.sendall(b'*1\r\n$4\r\nPING\r\n')
            if connection.recv(64)!=b'+PONG\r\n':raise RuntimeError('context_fixture_redis_not_ready')
    redis_ready()
    out=args.output.resolve();out.mkdir(parents=True,exist_ok=False)
    jar=args.jar.resolve();seed,buckets=seed_history(args.employees)
    if args.profile_ladder and args.optimization_pairs:parser.error('choose one matrix')
    manifest={'profile':'controlled-mysql-context-speed-v1' if args.optimization_pairs else 'controlled-mysql-context-profile-v1' if args.profile_ladder else 'controlled-mysql-context-steady-v3','not_real_kb_capacity':True,'weight_mode':'fast','employees':args.employees,
              'history_rounds_by_slot':buckets,'seed_sha256':hashlib.sha256(seed.encode()).hexdigest(),
              'jar_sha256':hashlib.sha256(jar.read_bytes()).hexdigest(),'rounds':args.rounds,'rate':args.rate,'prewarm_seconds':args.prewarm_seconds,'steady_seconds':args.steady_seconds,
              'redis_timeout_ms':args.redis_timeout_ms,'diagnostics':args.diagnostics,'drain_seconds':args.drain_seconds,'window_mode':'rounds','window_rounds':12,'history_mode':'sync','model_calls':0,'simulator_calls':0,
              'comparison':'old-new-cache-paths' if args.optimization_pairs else 'window-profile-session-ladder' if args.profile_ladder else args.comparison,'history_policy':'java-history-text-v1',
              'identity_redis_in_redis_cohort':args.identity_redis,
              'profile_ladder':args.profile_ladder,
              'optimization_pairs':args.optimization_pairs,
              'post_window_regressions':'separate IdentityRedisTest required' if args.identity_redis or args.profile_ladder or args.optimization_pairs else 'legacy inline checks'}
    (out/'fixture-manifest.json').write_text(json.dumps(manifest,indent=2)+'\n',encoding='utf-8')
    records=[]
    if (args.profile_ladder or args.optimization_pairs) and not args.diagnostics:parser.error('diagnostic matrix requires diagnostics')
    for iteration in range(1,args.rounds+1):
        variants=[('before',True,True,True),('after',True,True,True)] if args.optimization_pairs else [('sql',False,False,False),('window',True,False,False),('profiles',True,True,False),('session',True,True,True)] if args.profile_ladder else [('sql',False,False,False),('redis',True,args.identity_redis,args.identity_redis)]
        for label,cache_enabled,profiles_enabled,sessions_enabled in (variants if iteration%2 else list(reversed(variants))):
            enabled=cache_enabled
            legacy=False
            name=f'r{iteration}-'+label;port=free_port();base=f'http://127.0.0.1:{port}'
            redis_ready();validate_storage(args,out)
            with temporary_services() as directory:
                private=Path(directory)
                database='javaqa_session_cache_v1_'+hashlib.sha256(str(out).encode()).hexdigest()[:10]+'_'+name.replace('-','_')
                mysql(args,'CREATE DATABASE `'+database+'` CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;')
                mysql(args,"GRANT ALL PRIVILEGES ON `"+database+"`.* TO 'javaqa_session_cache_20261103'@'localhost'; GRANT ALL PRIVILEGES ON `"+database+"`.* TO 'javaqa_session_cache_20261103'@'127.0.0.1';")
                (private/'queries.txt').write_text('Controlled context window read.\n',encoding='utf-8')
                env={**os.environ,'BACKEND_HOST':'127.0.0.1','BACKEND_PORT':str(port),
                     'BACKEND_DATABASE_URL':'jdbc:mysql://127.0.0.1:'+str(args.mysql_port)+'/'+database+'?useUnicode=true&characterEncoding=UTF-8&serverTimezone=UTC',
                     'BACKEND_DATABASE_USER':credentials['username'],'BACKEND_DATABASE_PASSWORD':credentials['password'],
                     'SPRING_PROFILES_ACTIVE':'mysql','SPRING_FLYWAY_ENABLED':'true',
                     'SSO_GATEWAY_SECRET':secrets.token_hex(32),'SESSION_COOKIE_SECURE':'false','ALLOW_DEV_LOGIN':'false',
                     'PERFORMANCE_TEST_ENABLED':'true','MODEL_GUARD_ENABLED':'false','PYTHON_SERVICE_URL':'http://127.0.0.1:1',
                     'IDENTITY_REDIS_ENABLED':str(args.identity_redis and enabled).lower(),
                     'IDENTITY_PROFILE_CACHE_ENABLED':str(profiles_enabled).lower(),'IDENTITY_SESSION_REDIS_ENABLED':str(sessions_enabled).lower(),
                     'CACHE_PATH_OPTIMIZED':str(not args.optimization_pairs or label=='after').lower(),
                     'IDENTITY_REDIS_NAMESPACE':'javaqa:identity-controlled:'+secrets.token_hex(8),
                     'CHAT_CONTEXT_CACHE_ENABLED':str(cache_enabled).lower(),
                     'CHAT_CACHE_LEGACY_MAINTENANCE':str(legacy).lower(),'CHAT_DETAIL_CACHE_ENABLED':'false',
                     'KNOWLEDGE_METADATA_CACHE_ENABLED':'false','CHAT_NEGATIVE_CACHE_ENABLED':'false','CHAT_REDISSON_ENABLED':'true',
                     'CHAT_BLOOM_MODE':'off','CHAT_HISTORY_MODE':'sync','CHAT_HISTORY_ROCKET_ENABLED':'false',
                     'CHAT_CACHE_NAMESPACE':'javaqa:context-diagnostic:'+secrets.token_hex(8),'CHAT_CONTEXT_WINDOW_MODE':'rounds','CHAT_CONTEXT_ROUNDS':'12','JAVAQA_SQL_OBSERVATION_ENABLED':'true',
                     'SPRING_DATA_REDIS_TIMEOUT':str(args.redis_timeout_ms)+'ms','REDIS_HOST':'127.0.0.1','REDIS_PORT':str(args.redis_port),'BACKEND_ATTACHMENT_DIR':str(private/'attachments')}
                cookies=[];clients=[]
                with (private/'java.log').open('w',encoding='utf-8') as log:
                    process=subprocess.Popen([shutil.which('java'),'-Xms128m','-Xmx768m']+(['-Djavaqa.context.diagnostics=true','-Xlog:gc*,safepoint:file=gc.log:time,uptime,level,tags'] if args.diagnostics else [])+['-jar',str(jar)],cwd=private,env=env,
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
                    mysql(args,seed,database)
                    cold=[];people=[]
                    for slot in range(args.employees):
                        redis_ready()
                        client,person=sign_in(base,env['SSO_GATEWAY_SECRET'],slot);clients.append(client);person['chat_id']=f'context-fixture-{slot:03d}'
                        result=client.post(base+'/api/performance/context',headers={'x-csrf-token':person['csrf']},json={'chat_id':person['chat_id'],'weight_mode':'fast'},timeout=10)
                        result.raise_for_status();first=result.json();
                        cold.append({'slot':slot,'context_load_ms':first['context_load_ms'],'context_sha256':first['context_sha256'],'context_count':first['context_count']});person['expected_context_sha256']=first['context_sha256'];people.append(person)
                        if cache_enabled:
                            checked=client.post(base+'/api/performance/context',headers={'x-csrf-token':person['csrf']},json={'chat_id':person['chat_id'],'weight_mode':'fast'},timeout=10)
                            checked.raise_for_status();cached=checked.json()
                            if not cached.get('cache_enabled') or cached.get('cache_metrics',{}).get('hit',0)<=first.get('cache_metrics',{}).get('hit',0):
                                raise RuntimeError('context_fixture_cache_hit_not_proven')
                            if cached['context_sha256']!=person['expected_context_sha256']:raise RuntimeError('context_fixture_cache_digest_changed')
                        cookies.extend([person['session'],person['csrf']])
                    (private/'identities.json').write_text(json.dumps(people),encoding='utf-8')
                    cmd=[sys.executable,str(ROOT/'scripts/performance/jmeter/run.py'),'--base-url',base,'--identities-file',str(private/'identities.json'),
                         '--queries',str(private/'queries.txt'),'--track','context-read','--weight-mode','fast','--users',str(args.employees),
                         '--model','arrival','--rate',str(args.rate),'--warmup','0','--environment-id',manifest['profile'],
                         '--drain-seconds',str(args.drain_seconds),'--output',str(out/name),'--duration-seconds',str(args.steady_seconds)]
                    if args.jmeter_home:cmd.extend(['--jmeter-home',str(args.jmeter_home.resolve())])
                    def probe():
                        response=clients[0].post(base+'/api/performance/context',headers={'x-csrf-token':people[0]['csrf']},json={'chat_id':people[0]['chat_id'],'weight_mode':'fast'},timeout=10)
                        response.raise_for_status();value=response.json()
                        return value['cache_metrics']
                    warm=cmd.copy();warm[warm.index('--duration-seconds')+1]=str(args.prewarm_seconds);warm[warm.index('--output')+1]=str(out/(name+'-warmup'))
                    with (out/(name+'-warmup-runner.log')).open('w',encoding='utf-8') as log:
                        result=subprocess.run(warm,cwd=ROOT,env=env,stdout=log,stderr=subprocess.STDOUT,timeout=args.prewarm_seconds+180)
                    if result.returncode:raise RuntimeError('context_prewarm_failed')
                    redis_ready();before=probe()
                    sql_before=clients[0].get(base+'/api/performance/runtime',timeout=10);sql_before.raise_for_status();sql_before=sql_before.json()
                    if not sql_before['sql_observation_enabled']:raise RuntimeError('sql_observation_not_enabled')
                    redis_before=redis_command_stats(args.redis_port) if args.profile_ladder or args.optimization_pairs else None
                    with (out/(name+'-runner.log')).open('w',encoding='utf-8') as log:
                        result=subprocess.run(cmd,cwd=ROOT,env=env,stdout=log,stderr=subprocess.STDOUT,timeout=args.steady_seconds+180)
                    sql_after=clients[0].get(base+'/api/performance/runtime',timeout=10);sql_after.raise_for_status();sql_after=sql_after.json()
                    redis_ready();after=probe();delta={key:after.get(key,0)-before.get(key,0) for key in set(before)|set(after)}
                    redis_after=redis_command_stats(args.redis_port) if args.profile_ladder or args.optimization_pairs else None
                    summary=json.loads((out/name/'summary.json').read_text(encoding='utf-8'))
                    row={'name':name,'cache_enabled':cache_enabled,'identity_profiles_enabled':profiles_enabled,'identity_sessions_enabled':sessions_enabled,'identity_redis_enabled':args.identity_redis and enabled,'variant':label,'legacy_owner_checks':legacy,'legacy_maintenance':legacy,'database':database,'exit_code':result.returncode,'requests':summary['requests'],'successes':summary['successes'],
                         'cache_path_optimized':not args.optimization_pairs or label=='after',
                         'redis_commands_before':redis_before,'redis_commands_after':redis_after,
                         'e2e_ms':summary['client_e2e_all_requests_ms'],'context_load_ms':summary['latency_success_only_ms']['context_load_ms'],
                         'gate_failures':summary['gate_failures'],'cold':cold,'sql_before':sql_before,'sql_after':sql_after,'before':before,'after':after,'delta':delta}
                    (out/(name+'-phase-metrics.json')).write_text(json.dumps(row,indent=2)+'\n',encoding='utf-8')
                    records.append(row);(out/'cohorts.json').write_text(json.dumps(records,indent=2)+'\n',encoding='utf-8')
                    if result.returncode:raise RuntimeError('context_jmeter_gate_failed')
                    # Performance misses/bypasses are evidence, not grounds to erase later pairs.
                    # Correctness/transport/source failures above still stop this campaign.
                    if name=='r3-redis' and not args.identity_redis and not args.profile_ladder:
                        container='javaqa-session-cache-20261103-redis'
                        faults={}
                        cross=clients[1].post(base+'/api/performance/context',headers={'x-csrf-token':people[1]['csrf']},json={'chat_id':people[0]['chat_id'],'weight_mode':'fast'},timeout=10)
                        faults['cross_owner_http']=cross.status_code
                        absent=clients[0].post(base+'/api/performance/context',json={'chat_id':people[0]['chat_id'],'weight_mode':'fast'},timeout=10)
                        faults['missing_csrf_http']=absent.status_code
                        mysql(args,"UPDATE app_users SET disabled=TRUE WHERE id='fixture-employee-000';",database)
                        try:
                            revoked=clients[0].post(base+'/api/performance/context',headers={'x-csrf-token':people[0]['csrf']},json={'chat_id':people[0]['chat_id'],'weight_mode':'fast'},timeout=10)
                            faults['disabled_actor_http']=revoked.status_code
                        finally:mysql(args,"UPDATE app_users SET disabled=FALSE WHERE id='fixture-employee-000';",database)
                        (out/'post-window-regressions.json').write_text(json.dumps(faults,indent=2),encoding='utf-8')
                        # Disabled identity invalidates the old session; restore does not revive it.
                        clients[0].close()
                        renewed,person=sign_in(base,env['SSO_GATEWAY_SECRET'],0)
                        person['chat_id']=people[0]['chat_id'];person['expected_context_sha256']=people[0]['expected_context_sha256']
                        clients[0]=renewed;people[0]=person;cookies.extend([person['session'],person['csrf']])
                        faults['fresh_login_after_revocation']=True
                        subprocess.run(['docker','stop',container],check=True,stdout=subprocess.DEVNULL)
                        try:
                            fallback=clients[0].post(base+'/api/performance/context',headers={'x-csrf-token':people[0]['csrf']},json={'chat_id':people[0]['chat_id'],'weight_mode':'fast'},timeout=30)
                            faults['redis_down_http']=fallback.status_code
                            faults['redis_down_digest_matches']=fallback.status_code==200 and fallback.json()['context_sha256']==people[0]['expected_context_sha256']
                        finally:subprocess.run(['docker','start',container],check=True,stdout=subprocess.DEVNULL)
                        redis_ready()
                        for retry in range(30):
                            recovered=clients[0].post(base+'/api/performance/context',headers={'x-csrf-token':people[0]['csrf']},json={'chat_id':people[0]['chat_id'],'weight_mode':'fast'},timeout=10)
                            if recovered.status_code==200 and recovered.json()['context_sha256']==people[0]['expected_context_sha256']:
                                again=clients[0].post(base+'/api/performance/context',headers={'x-csrf-token':people[0]['csrf']},json={'chat_id':people[0]['chat_id'],'weight_mode':'fast'},timeout=10)
                                if again.status_code==200 and again.json()['cache_metrics'].get('hit',0)>recovered.json()['cache_metrics'].get('hit',0):break
                            time.sleep(1)
                        else:raise RuntimeError('cache_recovery_not_proven')
                        faults['redis_recovery_hit']=True
                        (out/'post-window-regressions.json').write_text(json.dumps(faults,indent=2),encoding='utf-8')
                        if faults['cross_owner_http']!=404 or faults['missing_csrf_http']!=403 or faults['disabled_actor_http']!=401 or not faults['redis_down_digest_matches']:raise RuntimeError('cache_fault_or_auth_regression')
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
                    for secret in cookies+[env['SSO_GATEWAY_SECRET'],credentials['password']]:text=text.replace(secret,'[redacted]')
                    (out/(name+'-java.log')).write_text(text,encoding='utf-8')
                    if (private/'gc.log').exists():shutil.copy2(private/'gc.log',out/(name+'-gc.log'))
    print('Completed SQL-versus-Redis read comparison; inspect all pairs including negative effects.')


if __name__=='__main__':main()
