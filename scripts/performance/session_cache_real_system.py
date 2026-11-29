"""Real persistent-chat adjunct; cache/window SQL evidence, not causal LLM speedup."""
import json
import hashlib
import sys
import time
import subprocess
from pathlib import Path
import direct_async_llama as a
from enterprise_fixture import sign_in

ROOT=a.ROOT
R=Path('D:/javaqa-runtime/SESSION-CACHE-20261103-V1/real')
a.RUN=R
a.DB='javaqa_llama_session_20261103_v1'
a.JAR=Path('D:/javaqa-runtime/DIRECT-ASYNC-LLAMA-20261103-V1/build/backend-0.1.0-SNAPSHOT.jar')

def save(path,value):path.write_text(json.dumps(value,indent=2),encoding='utf-8')

def setup():
    for d in ['private','evidence','temp','mq/conf','mq/home']:(R/d).mkdir(parents=True,exist_ok=True)
    a.setup()
    p=R/'private/configuration.json';c=json.loads(p.read_text(encoding='utf-8'));c['env'].update(
        KB_ASYNC_INDEX_ENABLED='false',DOCUMENT_MQ_ENABLED='false',DOCUMENT_IDEMPOTENCY_REDIS_ENABLED='false',
        JAVA_VECTOR_EVIDENCE_COLLECTION='javaqa_session_20261103_evidence',JAVA_VECTOR_SECTION_COLLECTION='javaqa_session_20261103_sections',
        MILVUS_COLLECTION='javaqa_session_20261103_evidence',SECTION_MILVUS_COLLECTION='javaqa_session_20261103_sections',
        CHAT_CONTEXT_CACHE_ENABLED='false',CHAT_DETAIL_CACHE_ENABLED='false',KNOWLEDGE_METADATA_CACHE_ENABLED='false',
        CHAT_NEGATIVE_CACHE_ENABLED='false',CHAT_BLOOM_MODE='off',CHAT_REDISSON_ENABLED='true',
        CHAT_CONTEXT_WINDOW_MODE='rounds',CHAT_CONTEXT_ROUNDS='12',CHAT_HISTORY_MODE='sync',CHAT_HISTORY_ROCKET_ENABLED='false',
        CHAT_CACHE_NAMESPACE='javaqa:session-real:v1:sql',SPRING_DATA_REDIS_TIMEOUT='100ms')
    save(p,c);a.java(True);a.copy_corpus()

def people():
    env=a.config();items=[]
    for n in range(2):
        client,person=sign_in(env['BACKEND_BASE_URL'],env['SSO_GATEWAY_SECRET'],n);client.close();items.append(person)
    site=a.sql(f'SELECT DISTINCT site FROM {a.DB}.app_document_sources;').strip()
    a.call('POST','/internal/python/catalog/grants',json={'grants':[{'user_id':p['user_id'],'site':site,'space_id':'1867781','can_read':True} for p in items]})
    save(R/'private/identities.json',items)

def digest():
    if a.sql('SELECT @@performance_schema;').strip()!='1':raise RuntimeError('performance_schema_unavailable')
    rows=a.sql(f"SELECT DIGEST_TEXT,COUNT_STAR FROM performance_schema.events_statements_summary_by_digest WHERE SCHEMA_NAME='{a.DB}' AND DIGEST_TEXT IS NOT NULL;")
    selected=[]
    for row in rows.splitlines():
        text,count=row.rsplit('\t',1);normalized=' '.join(text.replace('`','').lower().split())
        if normalized.startswith('select seq from app_messages') and 'role' in normalized and 'order by seq desc limit' in normalized:
            selected.append({'digest':text,'count':int(count)})
    return {'window_queries':sum(r['count'] for r in selected),'statements':selected}

def command(name,loops,*,reuse):
    return [sys.executable,str(ROOT/'scripts/performance/jmeter/run.py'),'--track','real-chat',
        '--base-url',a.config()['BACKEND_BASE_URL'],'--identities-file',str(R/'private/identities.json'),
        '--runtime-config',str(R/'private/configuration.json'),'--queries',str(R/'private/queries.txt'),
        '--output',str(R/'evidence'/name),'--private-answers',str(R/'private'/('answers-'+name)),
        '--model','closed','--users','2' if reuse else '1','--loops',str(loops),*(['--reuse-chats'] if reuse else [])]

def run():
    agent_started=False
    results=[]
    for enabled in [False,True]:
        label='redis' if enabled else 'sql';p=R/'private/configuration.json';c=json.loads(p.read_text(encoding='utf-8'))
        c['env'].update(CHAT_CONTEXT_CACHE_ENABLED=str(enabled).lower(),CHAT_CACHE_NAMESPACE='javaqa:session-real:v1:'+label)
        save(p,c);a.java()
        if not agent_started:
            env=a.config();a.start('agent',[env['AGENT_PYTHON_EXECUTABLE'],str(ROOT/'agent/serve.py')],env);agent_started=True
        people()
        with (R/f'private/{label}-warm.log').open('x') as f:
            warm=subprocess.run(command(label+'-warm',6,reuse=False),stdout=f,stderr=subprocess.STDOUT)
        if warm.returncode:raise RuntimeError('real_model_warmup_failed')
        before=digest();began=time.time()
        with (R/f'private/{label}-run.log').open('x') as f:
            child=subprocess.run(command(label+'-turns',14,reuse=True),stdout=f,stderr=subprocess.STDOUT)
        after=digest()
        summary=json.loads((R/f'evidence/{label}-turns/summary.json').read_text(encoding='utf-8'))
        rows=a.sql(f"SELECT c.id,c.owner_id,COUNT(m.id),SUM(m.role='user'),SUM(m.role='assistant'),MIN(m.seq),MAX(m.seq),c.content_version,c.revision FROM {a.DB}.app_chats c JOIN {a.DB}.app_messages m ON m.chat_id=c.id WHERE c.created_at>={int(began*1000)} GROUP BY c.id,c.owner_id ORDER BY c.owner_id;")
        chats=[]
        for row in rows.splitlines():
            key,owner,total,users,assistants,first,last,version,revision=row.split('\t')
            chats.append({'chat_id':key,'owner':owner,'messages':int(total),'users':int(users),'assistants':int(assistants),'first_sequence':int(first),'last_sequence':int(last),'content_version':int(version),'revision':int(revision)})
        result={'name':label,'cache_enabled':enabled,'before':before,'after':after,'window_sql_delta':after['window_queries']-before['window_queries'],
            'jmeter_exit':child.returncode,'summary':summary,'chats':chats,'context_window':'rounds12','redis_timeout_ms':100}
        if enabled:
            projections=[]
            script="local a=redis.call('LRANGE',KEYS[1],0,-1); local out={}; for _,v in ipairs(a) do local r=cjson.decode(v); table.insert(out,{seq=r.seq,role=r.role}) end; return cjson.encode(out)"
            for chat in chats:
                identity=chat['chat_id']+':'+str(chat['revision'])+':'+str(chat['content_version']-1)+':rounds:12'
                key=a.config()['CHAT_CACHE_NAMESPACE']+':context:'+hashlib.sha256(identity.encode()).hexdigest()
                p=subprocess.run(['docker','exec','javaqa-session-cache-20261103-redis','redis-cli','--raw','EVAL',script,'1',key],capture_output=True,text=True,check=True)
                projected=json.loads(p.stdout);assert isinstance(projected,list) and projected
                current=chat['last_sequence']-1
                starts=[int(r['seq']) for r in projected if r['role']=='user' and int(r['seq'])<current]
                first=starts[max(0,len(starts)-12)]
                tail=[int(r['seq']) for r in projected if first<=int(r['seq'])<current]
                assert tail==list(range(3,27)),tail
                projections.append({'chat_id':chat['chat_id'],'request_sequence':current,'selected_tail_sequences':tail,'selected_tail_count':len(tail),'cache_key':key})
            result['last_question_window_projection']=projections
        results.append(result);save(R/'evidence/results.json',results)
        a.stop('java')
        if child.returncode or len(chats)!=2 or not all(c['users']==c['assistants']==14 and c['messages']==28 for c in chats):raise RuntimeError('persistent_chat_correctness_failed')
        if not enabled and result['window_sql_delta']!=28:raise RuntimeError('sql_observer_baseline_not_proven')
    a.stop('agent')

if __name__=='__main__':
    if sys.argv[1]=='setup':setup()
    else:run()
