"""Explicit, isolated real-model baseline setup. Never initializes the daily database."""
from pathlib import Path
import argparse
import json
import os
import secrets
import subprocess
import sys
import time

from dotenv import dotenv_values
import requests

ROOT = Path(__file__).resolve().parents[2]
RUN = Path('D:/javaqa-runtime/LOCAL-LLAMA-JMETER-20261102-V1')
DB = 'javaqa_llama_20261102_v1'
MYSQL = 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe'
sys.path[:0] = [str(ROOT), str(ROOT/'scripts/performance'), str(ROOT/'agent'), str(ROOT/'toolset'), str(ROOT/'data-pipeline')]


def sql(statement):
    secret = json.loads((ROOT/'.cache/java-persistence-v1/private.json').read_text())['mysql_root_password']
    r = subprocess.run([MYSQL, '--no-defaults', '-h127.0.0.1', '-P13306', '-uroot', '-N', '-B', '--default-character-set=utf8mb4'],
                       input=statement, text=True, capture_output=True, env={**os.environ, 'MYSQL_PWD':secret})
    if r.returncode:
        raise RuntimeError('isolated_mysql_command_failed: '+r.stderr[:400])
    return r.stdout


def config():
    return json.loads((RUN/'private/configuration.json').read_text())


def setup():
    p = RUN/'private/configuration.json'
    if p.exists():
        raise RuntimeError('configuration_already_exists')
    env = {k:v for component in ('agent','backend') for k,v in dotenv_values(ROOT/component/'.env').items() if v is not None}
    env.update(BACKEND_HOST='127.0.0.1',BACKEND_PORT='28110',BACKEND_BASE_URL='http://127.0.0.1:28110',
               HOST='127.0.0.1',PORT='28111',PYTHON_SERVICE_URL='http://127.0.0.1:28111',
               BACKEND_DATABASE_URL=f'jdbc:mysql://127.0.0.1:13306/{DB}?useUnicode=true&characterEncoding=UTF-8&serverTimezone=UTC',
               SPRING_PROFILES_ACTIVE='mysql',SPRING_FLYWAY_ENABLED='true',PERFORMANCE_TEST_ENABLED='false',
               SSO_GATEWAY_SECRET=secrets.token_hex(32),SESSION_COOKIE_SECURE='false',ALLOW_DEV_LOGIN='false',
               JAVA_VECTOR_EVIDENCE_COLLECTION='javaqa_llama_20261102_v1_evidence',JAVA_VECTOR_SECTION_COLLECTION='javaqa_llama_20261102_v1_sections',
               MILVUS_COLLECTION='javaqa_llama_20261102_v1_evidence',SECTION_MILVUS_COLLECTION='javaqa_llama_20261102_v1_sections',
               MILVUS_HOST='127.0.0.1',MILVUS_PORT='19539',
               MODEL_GUARD_ENABLED='false',MODEL_GATEWAY_ENABLED='false',KB_ASYNC_INDEX_ENABLED='false',ATTACHMENT_ASYNC_PARSE_ENABLED='false',DOCUMENT_MQ_ENABLED='false',
               CHAT_CONTEXT_CACHE_ENABLED='false',CHAT_DETAIL_CACHE_ENABLED='false',KNOWLEDGE_METADATA_CACHE_ENABLED='false',CHAT_BLOOM_MODE='off',CHAT_HISTORY_MODE='sync',CHAT_HISTORY_ROCKET_ENABLED='false',
               LLM_API_BASE='http://127.0.0.1:11435/v1',LLM_MODEL='llama3.1:latest',ANSWER_FAST_MODEL='llama3.1:latest',ANSWER_COMPLETENESS_MODEL='llama3.1:latest',
               LLM_API_KEY='',OPENAI_API_KEY='',LLM_THINKING_MODE='disabled',LLM_REASONING_EFFORT='',FAST_MODEL_SUPPORTS_IMAGES='false',
               RESEARCH_DOCUMENTS_DIR=str(RUN/'inputs/confluence'),BM25_INDEX_PATH=str(RUN/'private/unused-bm25.pkl'),
               HF_HUB_OFFLINE='1',TRANSFORMERS_OFFLINE='1',TOKENIZERS_PARALLELISM='false',
               TEMP=str(RUN/'temp'),TMP=str(RUN/'temp'),
               PYTHONPATH=os.pathsep.join(map(str,[ROOT,ROOT/'agent',ROOT/'toolset',ROOT/'data-pipeline'])))
    exists=sql(f"SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME='{DB}';").strip()!='0'
    if exists and sql(f"SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA='{DB}';").strip()!='0':
        raise RuntimeError('new_or_empty_schema_required')
    user=env['BACKEND_DATABASE_USER']
    if user!='javaqa':raise RuntimeError('unexpected_project_database_account')
    if not exists:sql(f"CREATE DATABASE `{DB}` CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;")
    sql(f"GRANT ALL PRIVILEGES ON `{DB}`.* TO 'javaqa'@'127.0.0.1';")
    p.write_text(json.dumps({'env':env,'database':DB},indent=2),encoding='utf-8')
    print('Created isolated schema and private configuration; no daily schema created.')


def start(name):
    env=config()['env']
    jar=RUN/'build/backend-0.1.0-SNAPSHOT.jar'
    command=['java','-Xmx1024m','-jar',str(jar)] if name=='java' else [env['AGENT_PYTHON_EXECUTABLE'],str(ROOT/'agent/serve.py')]
    port=int(env['BACKEND_PORT'] if name=='java' else env['PORT'])
    import socket
    with socket.socket() as sock:
        if sock.connect_ex(('127.0.0.1',port))==0:raise RuntimeError('private_port_already_in_use')
    with (RUN/f'private/{name}.log').open('a',encoding='utf-8') as log:
        p=subprocess.Popen(command,cwd=ROOT,env={**os.environ,**env},stdout=log,stderr=subprocess.STDOUT,
                           creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0)
    import psutil
    (RUN/f'private/{name}-pid.json').write_text(json.dumps({'pid':p.pid,'created':psutil.Process(p.pid).create_time()}))
    print(f'Started {name}, PID {p.pid}, loopback port {port}')


def ingest():
    env=config()['env'];os.environ.update(env)
    from pipeline.confluence.snapshot import discover_confluence_snapshots
    from pipeline.ingestion.batch import run_batch
    snapshots=discover_confluence_snapshots(RUN/'inputs/confluence',require_storage=True)
    assert snapshots and {x.space_id for x in snapshots}=={'1867781'}
    documents=run_batch([str(x.markdown_path) for x in snapshots],strict=True,require_vectors=True)
    result={'documents':len(documents),'snapshots':len(snapshots),'chunks':sum(len(d.chunks) for d in documents),
            'database':DB,'space_id':'1867781','generation_calls':0}
    (RUN/'evidence/corpus.json').write_text(json.dumps(result,indent=2))
    print(json.dumps(result))


def identities():
    from enterprise_fixture import sign_in
    env=config()['env'];people=[]
    for number in range(10):
        client,person=sign_in(env['BACKEND_BASE_URL'],env['SSO_GATEWAY_SECRET'],number)
        client.close();people.append(person)
    rows=','.join(f"('fixture-employee-{n:03d}','huifengagent.atlassian.net','1867781',TRUE,0)" for n in range(10))
    sql(f'INSERT INTO {DB}.app_space_grants(user_id,site,space_id,can_read,updated_at) VALUES {rows};')
    # Grants were inserted before any authorized search; no positive cache was primed.
    (RUN/'private/identities.json').write_text(json.dumps(people),encoding='utf-8')
    print('Created 10 signed-in independent employees with explicit RAG space grants.')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action',choices=['setup','java','agent','ingest','identities'])
    action=parser.parse_args().action
    if action=='setup':setup()
    elif action in ('java','agent'):start(action)
    elif action=='ingest':ingest()
    else:identities()
