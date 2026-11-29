"""MySQL-backed real-corpus async qualification; JMeter drives online requests.

Private configuration contains credentials and model paths. Only a NEW, precreated schema and
new Milvus collections may be used. No Python database or Milvus driver is imported.
"""
import argparse
import atexit
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import socket
import struct
import subprocess
import sys
import threading
import time

import requests

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT), str(ROOT/'scripts/performance')]
from enterprise_fixture import sign_in
from real_kb import monitor, observe_java, observe_gpu
from scripts.testing.async_infrastructure_acceptance import stop_owned


def vector_hash(rows):
    digest = hashlib.sha256()
    for row in sorted(rows, key=lambda r: (r['doc_id'], r['chunk_id'])):
        digest.update(json.dumps([row['doc_id'], row['chunk_id']], separators=(',', ':')).encode())
        for x in row['embedding']:
            digest.update(struct.pack('<f', x))
    return digest.hexdigest()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--runtime', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--source', type=Path, required=True, help='Frozen source tree')
    p.add_argument('--jar', type=Path, required=True)
    args = p.parse_args()
    local, out, source = args.runtime.resolve(), args.output.resolve(), args.source.resolve()
    if not local.is_relative_to(ROOT/'.cache') or not source.is_relative_to(ROOT/'.cache') or not out.is_relative_to(ROOT/'artifacts/performance'):
        raise ValueError('Project-owned private runtime, source and evidence paths required')
    if not (source/'data-pipeline/parsers/registry.py').is_file():
        raise ValueError('frozen_async_parser_package_required')
    private = json.loads((local/'configuration.json').read_text())
    cfg = private['env']; db = private['database']
    if not re.fullmatch(r'javaqa_async_v(?:4|5)_[a-z0-9_]+', db):
        raise ValueError('New isolated schema required')
    base = cfg['BACKEND_BASE_URL']; jar = args.jar.resolve()
    session = requests.Session(); session.trust_env = False
    headers = {'X-Backend-Internal-Token': cfg['BACKEND_INTERNAL_TOKEN'], 'X-Catalog-Token': cfg['BACKEND_CATALOG_TOKEN']}
    processes = {}; logs = []; serial = 0
    def cleanup():
        # These handles were created by this run; do not stop services found by port or by name.
        for child in reversed(list(processes.values())):
            if child.poll() is None:
                child.terminate()
                try:
                    child.wait(timeout=8)
                except subprocess.TimeoutExpired:
                    child.kill();child.wait(timeout=5)
        for log in logs:
            log.close()
    atexit.register(cleanup)
    def launch(name, command, env):
        nonlocal serial
        serial += 1
        log = (local/f'{name}-{serial}.log').open('x', encoding='utf-8'); logs.append(log)
        child = subprocess.Popen(command, cwd=source, env={**os.environ, **env}, stdout=log,
                                 stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
        processes[name] = child
        (local/'pids.json').write_text(json.dumps({n: v.pid for n, v in processes.items()}))
    def java(env):
        from urllib.parse import urlsplit
        uri = urlsplit(base)
        if uri.scheme != 'http' or uri.hostname not in {'127.0.0.1', 'localhost'} or not uri.port:
            raise ValueError('Private loopback backend required')
        # taskkill may return before Windows closes the listener. Never accept another service's /ready.
        until = time.monotonic()+5
        while True:
            with socket.socket() as check:
                check.settimeout(.2)
                occupied = check.connect_ex((uri.hostname, uri.port)) == 0
            if not occupied:
                break
            if time.monotonic() >= until:
                raise RuntimeError('private_backend_port_in_use')
            time.sleep(.1)
        launch('java', ['java', '-Xmx1024m', '-jar', str(jar)], env)
        until = time.monotonic()+60
        while time.monotonic()<until:
            if processes['java'].poll() is not None:
                raise RuntimeError('Private Java exited; inspect private logs')
            try:
                if session.get(base+'/ready', timeout=1).status_code == 200:
                    return
            except requests.RequestException:
                pass
            time.sleep(.5)
        raise RuntimeError('java_readiness_deadline')
    def call(method, path, **kw):
        r = session.request(method, base+path, headers=headers, timeout=60, **kw)
        if r.status_code != 200:
            raise RuntimeError('java_rpc_'+str(r.status_code)+'_'+path)
        return r.json()
    def export():
        rows = []
        for offset in range(0, 16000, 500):
            page = call('GET', '/internal/persistence/vectors/evidence/export', params={'offset': offset})['rows']
            rows.extend(page)
            if len(page)<500:
                return rows
        raise RuntimeError('explicit_large_export_required')
    def sql(statement):
        result = subprocess.run(['mysql.exe', '--no-defaults', '-h127.0.0.1', '-P13306', '-uroot', '-N', '-B'],
            input=statement, capture_output=True, text=True, encoding='utf-8',
            env={**os.environ, 'MYSQL_PWD': private['mysql_root_password']}, creationflags=subprocess.CREATE_NO_WINDOW)
        if result.returncode:
            raise RuntimeError('isolated_seed_sql_failed')
        return result.stdout
    # V1 business IDs use utf8mb4_bin; later historical FK migrations inherit the schema default.
    # Reject a mismatched new schema before Flyway can leave a partial migration.
    if sql(f"SELECT DEFAULT_COLLATION_NAME FROM information_schema.SCHEMATA WHERE SCHEMA_NAME='{db}';").strip() != 'utf8mb4_bin':
        raise ValueError('isolated_schema_requires_utf8mb4_bin')
    # Java SDK reads the existing vector collection; source MySQL is SELECT-only.
    seed = {**cfg, 'JAVA_VECTOR_EVIDENCE_COLLECTION': private['source_evidence_collection'],
            'KB_ASYNC_INDEX_ENABLED': 'false', 'ATTACHMENT_ASYNC_PARSE_ENABLED': 'false', 'DOCUMENT_MQ_ENABLED': 'false'}
    java(seed)
    assert sql(f'SELECT COUNT(*) FROM {db}.app_kb_documents;').strip() == '0'
    columns = 'doc_id,payload,content_hash,revision,active,updated_at'
    sql(f'''START TRANSACTION;
INSERT INTO {db}.app_kb_documents({columns}) SELECT {columns} FROM javaqa.app_kb_documents;
INSERT INTO {db}.app_kb_chunks SELECT * FROM javaqa.app_kb_chunks;
INSERT INTO {db}.app_document_sources SELECT * FROM javaqa.app_document_sources;
COMMIT;''')
    counts = sql(f'SELECT COUNT(*) FROM {db}.app_kb_documents; SELECT COUNT(*) FROM {db}.app_kb_chunks;').split()
    assert counts == ['85', '771'], counts
    rows = export(); assert len(rows) == 771
    assert len({(x['doc_id'], x['chunk_id']) for x in rows}) == len(rows)
    stop_owned(processes['java'].pid, jar)
    java({**seed, 'JAVA_VECTOR_EVIDENCE_COLLECTION': cfg['JAVA_VECTOR_EVIDENCE_COLLECTION']})
    for alias in ['evidence', 'sections']:
        call('POST', '/internal/persistence/vectors/'+alias+'/initialize', json={'dimension': len(rows[0]['embedding'])})
    for offset in range(0, len(rows), 128):
        call('POST', '/internal/persistence/vectors/evidence/upsert', json={'rows': rows[offset:offset+128]})
    actual = export(); assert len(actual) == len(rows) and vector_hash(actual) == vector_hash(rows)
    identity = sql(f'SELECT doc_id,content_hash FROM {db}.app_kb_documents ORDER BY doc_id;')
    (out/'corpus-copy.json').write_text(json.dumps({'documents': 85, 'chunks': 771, 'vectors': len(rows),
        'vector_float32_sha256': vector_hash(rows), 'document_identity_sha256': hashlib.sha256(identity.encode()).hexdigest(),
        'source_mysql': 'javaqa read-only', 'target_mysql': db, 'source_vector_read': 'Java SDK export',
        'target_vector_write': 'Java SDK upsert/readback', 'python_database_drivers': False}, indent=2)+'\n')
    stop_owned(processes['java'].pid, jar);java(cfg)
    python = private['python']
    launch('simulator', [python, '-m', 'infrastructure.model_simulator'], cfg)
    launch('agent', [python, str(source/'agent/serve.py')], cfg)
    launch('compute', [python, str(source/'scripts/async_compute_service.py')], cfg)
    until = time.monotonic()+240
    while time.monotonic()<until:
        try:
            ready = session.get(cfg['PYTHON_SERVICE_URL']+'/ready', timeout=2).json()
            if ready.get('retrieval_ready') and session.get(cfg['PERFORMANCE_SIMULATOR_URL']+'/health', timeout=2).status_code == 200:
                break
        except (requests.RequestException, ValueError):
            pass
        if any(x.poll() is not None for x in processes.values()):
            raise RuntimeError('Private service exited; inspect private logs')
        time.sleep(1)
    else:
        raise RuntimeError('real_retrieval_readiness_deadline')
    # Site is copied from the existing authorized document, never invented from a label.
    scope = sql(f"SELECT DISTINCT site,space_id FROM {db}.app_document_sources WHERE active=TRUE AND space_id='1867781';").strip().split('\t')
    assert len(scope) == 2 and scope[1] == '1867781'
    people = []
    for number in range(10):
        client, person = sign_in(base, cfg['SSO_GATEWAY_SECRET'], number);client.close();people.append(person)
    call('POST', '/internal/python/catalog/grants', json={'grants': [{'user_id': x['user_id'], 'site': scope[0], 'space_id': scope[1], 'can_read': True} for x in people]})
    (local/'identities.json').write_text(json.dumps(people))
    warm = []
    questions = (local/'questions.en.txt').read_text(encoding='utf-8').splitlines()
    for index in range(3):
        person = people[index]
        r = session.post(base+'/api/performance/ask', cookies={'JAVAQA_SESSION': person['session'], 'csrf-token': person['csrf']},
            headers={'x-csrf-token': person['csrf']}, json={'chat_id': person['chat_id'], 'query': questions[index], 'top_k': 5, 'weight_mode': 'fast'}, timeout=90)
        if r.status_code != 200:
            raise RuntimeError('real_warmup_http_'+str(r.status_code))
        value = r.json();assert value['status'] == 'success' and value['persisted'] is False and value['simulated'] is True
        warm.append({k: value[k] for k in ['status', 'weight_mode', 'top_k_count', 'timings', 'observation']})
    (out/'warmup.json').write_text(json.dumps(warm, indent=2)+'\n')
    print('Real 85-document/771-vector MySQL copy and independent-user warmup ready', flush=True)
    stop = threading.Event()
    tracked = list(processes.items())
    samplers = [threading.Thread(target=monitor, args=(tracked, out/'resources.csv', stop), daemon=True),
                threading.Thread(target=observe_java, args=(base, people[0], out/'java-observations.jsonl', stop), daemon=True),
                threading.Thread(target=observe_gpu, args=(out/'gpu-resources.csv', stop), daemon=True)]
    for sampler in samplers:
        sampler.start()
    try:
        command = [sys.executable, str(source/'scripts/performance/jmeter/run.py'), '--base-url', base,
            '--identities-file', str(local/'identities.json'), '--queries', str(local/'questions.en.txt'),
            '--users', '10', '--model', 'arrival', '--rate', '4', '--duration-seconds', '180', '--drain-seconds', '65',
            '--warmup', '0', '--max-p95-ms', '15000', '--environment-id', private.get('environment_id', 'async-v4-mysql-85docs-771vectors-10employees'),
            '--simulator-url', cfg['PERFORMANCE_SIMULATOR_URL'], '--jmeter-home', str(ROOT/'.cache/tools/apache-jmeter-5.6.3'),
            '--output', str(out/'online-preflight')]
        with (out/'online-preflight-runner.log').open('x') as log:
            run = subprocess.run(command, cwd=source, env={**os.environ, **cfg}, stdout=log, stderr=subprocess.STDOUT,
                                 creationflags=subprocess.CREATE_NO_WINDOW)
        (out/'preflight-exit.json').write_text(json.dumps({'exit_code': run.returncode, 'protocol_rate': 4, 'seconds': 180})+'\n')
        final = session.get(base+'/api/performance/runtime', cookies={'JAVAQA_SESSION': people[0]['session'], 'csrf-token': people[0]['csrf']}, timeout=5)
        final.raise_for_status(); state = final.json()
        (out/'java-final.json').write_text(json.dumps(state, indent=2)+'\n', encoding='utf-8')
        assert state['admission']['active'] == state['admission']['queued'] == 0
        assert state['admission']['per_user_inflight_peak'] <= 3 and state['admission']['active_peak'] <= 32
        metrics = session.get(cfg['PERFORMANCE_SIMULATOR_URL']+'/metrics', headers={'Authorization': 'Bearer '+cfg['SIMULATOR_TOKEN']}, timeout=5)
        metrics.raise_for_status(); (out/'simulator-final.prom').write_text(metrics.text, encoding='utf-8')
        if run.returncode:
            print('Online entry gate failed; preserved results, no heavier mixed load started', flush=True)
            return 1
        print('Online entry gate passed; paired mixed qualification may proceed', flush=True)
        return 0
    finally:
        stop.set()
        for sampler in samplers:
            sampler.join(6)


if __name__ == '__main__':
    sys.exit(main())
