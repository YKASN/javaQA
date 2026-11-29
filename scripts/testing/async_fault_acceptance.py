"""Controlled local outage tests for this task's own disposable runtime, not a capacity test."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import requests

ROOT = Path(__file__).resolve().parents[2]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runtime', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    local = args.runtime.resolve()
    if not local.is_relative_to(ROOT/'.cache') or args.output.exists():
        raise ValueError('Use owned ignored runtime and new output')
    state = json.loads((local/'live-state.json').read_text())
    keys = json.loads((local/'private.json').read_text())
    base = 'http://127.0.0.1:'+str(state['backend_port'])
    session = requests.Session()
    session.trust_env = False
    headers = {'X-Backend-Internal-Token': keys['internal'], 'X-Catalog-Token': keys['catalog']}
    events = []
    def call(method, path, expected=200, **kw):
        r = session.request(method, base+path, timeout=(3, 10), **kw)
        if r.status_code != expected:
            raise RuntimeError(f'{path}: expected {expected}, got {r.status_code}')
        return r.json()
    def login():
        call('GET', '/api/session')
        call('POST', '/api/auth/dev-login', headers={'x-csrf-token': session.cookies.get('csrf-token')})
        return {'x-csrf-token': session.cookies.get('csrf-token')}
    csrf = login()
    def owned_stop(name):
        pid = int(state[name])
        marker = str(ROOT/'scripts/async_compute_service.py').replace('\\', '/') if name == 'compute' else str(local/state['jar']).replace('\\', '/')
        # PID alone is insufficient: check the exact workspace process before stopping its tree.
        query = f"$p=Get-CimInstance Win32_Process -Filter 'ProcessId={pid}'; if($p -and (($p.CommandLine -replace '\\\\','/').Contains('{marker.replace(chr(39), chr(39)*2)}'))){{'owned'}}"
        r = subprocess.run(['powershell.exe', '-NoProfile', '-Command', query], capture_output=True, text=True, creationflags=subprocess.CREATE_NO_WINDOW)
        if r.stdout.strip() != 'owned':
            raise RuntimeError('owned_process_check_failed_'+name)
        subprocess.run(['taskkill', '/PID', str(pid), '/T', '/F'], check=True, stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW)
        events.append({'event': name+'_stopped', 'at': time.time()})
    def start(name):
        env = os.environ.copy()
        env.update(json.loads((local/(name+'-env.json' if name != 'java' else 'backend-env.json')).read_text()))
        if name == 'compute':
            command = [state['compute_executable'], str(ROOT/'scripts/async_compute_service.py')]
        else:
            command = ['java', '-Xmx768m', '-jar', str(local/state['jar']), '--javaqa.async.max-pending=3', '--javaqa.async.per-owner=2']
        log = args.output.with_name(args.output.stem+'-'+name+'-restart-'+str(len(events))+'.log')
        with log.open('x') as out:
            p = subprocess.Popen(command, cwd=ROOT, env=env, stdout=out, stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
        state[name] = p.pid
        (local/'live-state.json').write_text(json.dumps(state))
        events.append({'event': name+'_started', 'at': time.time()})
    def batch():
        return call('POST', '/api/attachment-batches', headers=csrf, json={'scope': 'draft'})['id']
    def upload(batch, raw=b'Controlled outage document. Weekly report is due Friday.', expected=202):
        return call('POST', '/api/attachment-batches/'+batch+'/files', expected=expected,
                    headers={**csrf, 'X-File-Name-B64': base64.urlsafe_b64encode(b'outage.txt').decode().rstrip('='),
                             'Content-Type': 'text/plain'}, data=raw)
    def ready(item, timeout=150):
        end = time.monotonic()+timeout
        while time.monotonic()<end:
            row = call('GET', '/api/attachments/'+item['id'])
            if row['status'] in {'ready', 'needs_review'}:
                return call('GET', '/internal/persistence/jobs/'+item['job_id'], headers=headers)
            if row['status'] == 'failed':
                raise RuntimeError('job_failed_'+row['error_code'])
            time.sleep(.5)
        raise RuntimeError('durable_recovery_timeout')
    # Redis is explicitly our own isolated container; never flush or stop a shared cache.
    container = 'javaqa-async-document-v3-redis'
    subprocess.run(['docker', 'stop', container], check=True, stdout=subprocess.DEVNULL)
    try:
        redis_item = upload(batch())
        redis_job = ready(redis_item)
    finally:
        subprocess.run(['docker', 'start', container], check=True, stdout=subprocess.DEVNULL)
    print('Redis outage: completed via MySQL authority', flush=True)
    owned_stop('compute')
    b = batch()
    one, two = upload(b), upload(b)
    rejected = upload(b, expected=429)
    assert rejected['message'] == 'async_owner_backlog_full'
    start('compute')
    one_result, two_result = ready(one), ready(two)
    print('Compute outage: bounded rejection and recovery passed', flush=True)
    owned_stop('compute')
    original = b'Durable accepted input survives a Java process restart.'
    restart_item = upload(batch(), original)
    owned_stop('java')
    start('compute')
    start('java')
    end = time.monotonic()+40
    while time.monotonic()<end:
        try:
            if session.get(base+'/ready', timeout=1).status_code == 200:
                break
        except requests.RequestException:
            pass
        time.sleep(.5)
    else:
        raise RuntimeError('backend_restart_timeout')
    session.cookies.clear()
    csrf = login()
    restart_job = ready(restart_item)
    raw = session.get(base+'/api/attachments/'+restart_item['id']+'/content', timeout=5)
    assert raw.status_code == 200 and raw.content == original
    # A 5 MiB upload exercises actual encryption, database BLOB and background text extraction.
    large = (b'Weekly report operational details.\n' * 170000)[:5*1024*1024]
    started = time.monotonic()
    large_item = upload(batch(), large)
    accepted_ms = (time.monotonic()-started)*1000
    large_job = ready(large_item)
    large_ms = (time.monotonic()-started)*1000
    budget = call('GET', '/internal/persistence/jobs/status', headers=headers)['budgets']
    assert all(row['pending_count'] == 0 and row['pending_bytes'] == 0 for row in budget)
    result = {'contract': 'async-document-fault-v3', 'classification': 'controlled-local-faults/real-parser/MySQL/RocketMQ',
              'redis_unavailable_completed': redis_job['status'] == 'SUCCEEDED',
              'compute_unavailable_recovered': [one_result['status'], two_result['status']], 'owner_overload_http': 429,
              'java_restart_recovered': restart_job['status'], 'input_blob_preserved': True,
              'large_file': {'bytes': len(large), 'input_sha256': hashlib.sha256(large).hexdigest(),
                             'accept_ms': accepted_ms, 'complete_ms': large_ms, 'status': large_job['status']},
              'budgets_released': True, 'events': events, 'generation_calls': 0, 'performance_acceptance': False}
    with args.output.open('x') as out:
        json.dump(result, out, indent=2)
        out.write('\n')
    print(json.dumps(result))


if __name__ == '__main__':
    main()
