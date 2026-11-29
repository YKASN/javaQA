"""Owned Broker restart and isolated MySQL connection-outage acceptance, never generation."""
import argparse
import asyncio
import base64
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import time

import requests

ROOT = Path(__file__).resolve().parents[2]


async def proxy(port):
    async def handle(reader, writer):
        try:
            upstream, output = await asyncio.open_connection('127.0.0.1', 13306)
            async def pump(source, destination):
                try:
                    while data := await source.read(65536):
                        destination.write(data)
                        await destination.drain()
                finally:
                    destination.close()
            await asyncio.gather(pump(reader, output), pump(upstream, writer))
        except (OSError, ConnectionError):
            writer.close()
    server = await asyncio.start_server(handle, '127.0.0.1', port)
    async with server:
        await server.serve_forever()


def stop_owned(pid, marker):
    marker = str(marker).replace('\\', '/').replace("'", "''")
    query = f"$p=Get-CimInstance Win32_Process -Filter 'ProcessId={int(pid)}'; if(-not $p){{'absent'}} elseif(($p.CommandLine -replace '\\\\','/').Contains('{marker}')){{'owned'}}"
    result = subprocess.run(['powershell.exe', '-NoProfile', '-Command', query], capture_output=True,
                            text=True, creationflags=subprocess.CREATE_NO_WINDOW)
    if result.stdout.strip() == 'absent':
        return
    if result.stdout.strip() != 'owned':
        raise RuntimeError('owned_process_check_failed')
    subprocess.run(['taskkill', '/PID', str(pid), '/T', '/F'], check=True,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--proxy', type=int)
    parser.add_argument('--runtime', type=Path)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    if args.proxy:
        if not 1024 <= args.proxy <= 65535:
            raise ValueError('invalid_proxy_port')
        asyncio.run(proxy(args.proxy))
        return
    local = args.runtime.resolve()
    if not local.is_relative_to(ROOT/'.cache') or args.output.exists():
        raise ValueError('Use owned runtime and a new output')
    state = json.loads((local/'live-state.json').read_text())
    keys = json.loads((local/'private.json').read_text())
    mq = local/'rocketmq'
    pids = json.loads((mq/'pids.json').read_text())
    base = 'http://127.0.0.1:'+str(state['backend_port'])
    headers = {'X-Backend-Internal-Token': keys['internal'], 'X-Catalog-Token': keys['catalog']}
    session = requests.Session(); session.trust_env = False
    events = []
    def call(method, path, expected=200, **kw):
        r = session.request(method, base+path, timeout=(3, 10), **kw)
        if r.status_code != expected:
            raise RuntimeError(f'{path}: expected {expected}, got {r.status_code}')
        return r.json()
    def event(name):
        events.append({'event': name, 'epoch': time.time()})
    def launch(name, command, env):
        log = args.output.with_name(args.output.stem+'-'+name+'-'+str(len(events))+'.log')
        with log.open('x') as out:
            p = subprocess.Popen(command, cwd=ROOT, env={**os.environ, **env}, stdout=out,
                                 stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
        return p.pid
    def ready():
        end = time.monotonic()+45
        while time.monotonic()<end:
            try:
                if session.get(base+'/ready', timeout=1).status_code == 200:
                    return
            except requests.RequestException:
                pass
            time.sleep(.5)
        raise RuntimeError('backend_readiness_timeout')
    def login():
        session.cookies.clear();call('GET', '/api/session')
        call('POST', '/api/auth/dev-login', headers={'x-csrf-token': session.cookies.get('csrf-token')})
        return {'x-csrf-token': session.cookies.get('csrf-token')}
    # Only this backend's JDBC URL changes; the shared MySQL process is untouched.
    with socket.socket() as listener:
        listener.bind(('127.0.0.1', 0)); port = listener.getsockname()[1]
    proxy_pid = launch('proxy', [sys.executable, str(Path(__file__).resolve()), '--proxy', str(port)], {})
    stop_owned(state['java'], local/state['jar']);event('private_java_stopped')
    env = json.loads((local/'backend-env.json').read_text())
    url = env['BACKEND_DATABASE_URL'].replace(':13306/', ':'+str(port)+'/')
    assert url != env['BACKEND_DATABASE_URL']
    command = ['java', '-Xmx768m', '-jar', str(local/state['jar']), '--javaqa.async.max-pending=3',
               '--javaqa.async.per-owner=2', '--spring.datasource.url='+url]
    state['java'] = launch('java', command, env)
    (local/'live-state.json').write_text(json.dumps(state));ready();csrf = login()
    def upload(raw):
        batch = call('POST', '/api/attachment-batches', headers=csrf, json={'scope': 'draft'})['id']
        return call('POST', '/api/attachment-batches/'+batch+'/files', expected=202,
                    headers={**csrf, 'X-File-Name-B64': base64.urlsafe_b64encode(b'recovery.txt').decode().rstrip('='),
                             'Content-Type': 'text/plain'}, data=raw)
    def completed(item, raw, started):
        end = time.monotonic()+150
        while time.monotonic()<end:
            try:
                row = call('GET', '/internal/persistence/jobs/'+item['job_id'], headers=headers)
                if row['status'] == 'SUCCEEDED':
                    r = session.get(base+'/api/attachments/'+item['id']+'/content', timeout=5)
                    assert r.status_code == 200 and r.content == raw
                    return {'job_id': item['job_id'], 'status': row['status'], 'attempts': row['attempts'],
                            'recovery_ms': (time.monotonic()-started)*1000, 'input_preserved': True}
                if row['status'] in {'FAILED', 'EXPIRED', 'CANCELLED'}:
                    raise RuntimeError('unexpected_terminal_'+row['status'])
            except requests.ConnectionError:
                pass
            time.sleep(.5)
        raise RuntimeError('recovery_timeout')
    broker_command = ['java', '-Xms128m', '-Xmx512m', '-XX:ActiveProcessorCount=2',
        '--add-opens=java.base/java.nio=ALL-UNNAMED', '--add-opens=java.base/sun.nio.ch=ALL-UNNAMED',
        '--add-opens=java.base/java.lang=ALL-UNNAMED', '-Duser.home='+str(mq/'home'), '-cp', str(mq/'lib/*'),
        'org.apache.rocketmq.proxy.ProxyStartup', '-pm', 'local', '-bc', str(mq/'conf/broker.properties'),
        '-pc', str(mq/'conf/rmq-proxy.json'), '-n', '127.0.0.1:29876']
    broker_env = {'ROCKETMQ_HOME': str(mq), 'JAVA_TOOL_OPTIONS': '-Dfile.encoding=UTF-8'}
    broker_down = False
    try:
        stop_owned(pids['broker'], mq/'conf/broker.properties');broker_down = True;event('broker_stopped')
        raw = b'Durable acceptance while the owned Broker is unavailable.'
        item = upload(raw)
        queued = call('GET', '/internal/persistence/jobs/'+item['job_id'], headers=headers)
        assert queued['status'] == 'QUEUED'
        event('accepted_while_broker_down')
        pids['broker'] = launch('broker', broker_command, broker_env)
        broker_down = False
        (mq/'pids.json').write_text(json.dumps(pids));event('broker_restarted')
        broker_result = completed(item, raw, time.monotonic())
        # Hold the job QUEUED at the broker barrier, so it cannot finish before the DB fault.
        stop_owned(pids['broker'], mq/'conf/broker.properties');broker_down = True;event('broker_barrier_stopped')
        raw = b'Accepted input survives isolated database connectivity loss.'
        item = upload(raw)
        queued = call('GET', '/internal/persistence/jobs/'+item['job_id'], headers=headers)
        assert queued['status'] == 'QUEUED' and queued['attempts'] == 0
        stop_owned(proxy_pid, Path(__file__).resolve());proxy_pid = None;event('mysql_proxy_stopped')
        until = time.monotonic()+5
        while True:
            with socket.socket() as check:
                closed = check.connect_ex(('127.0.0.1', port)) != 0
            if closed:
                break
            if time.monotonic()>until:
                raise RuntimeError('fault_proxy_port_did_not_close')
            time.sleep(.1)
        event('mysql_proxy_confirmed_unreachable')
        pids['broker'] = launch('broker', broker_command, broker_env)
        broker_down = False
        (mq/'pids.json').write_text(json.dumps(pids));event('broker_barrier_restored')
        time.sleep(3)
        proxy_pid = launch('proxy', [sys.executable, str(Path(__file__).resolve()), '--proxy', str(port)], {})
        event('mysql_proxy_restored')
        database_result = completed(item, raw, time.monotonic())
        budget = call('GET', '/internal/persistence/jobs/status', headers=headers)['budgets']
        assert all(r['pending_count'] == 0 and r['pending_bytes'] == 0 for r in budget)
        result = {'contract': 'async-infrastructure-v4', 'broker_restart': broker_result,
                  'database_connection_outage': database_result, 'shared_mysql_restarted': False,
                  'fault_scope': 'owned backend TCP proxy only; accepted job held QUEUED by broker barrier', 'budgets_released': True,
                  'generation_calls': 0, 'events': events}
        with args.output.open('x') as out:
            json.dump(result, out, indent=2);out.write('\n')
        print(json.dumps(result), flush=True)
    finally:
        # Leave a healthy ordinary verification backend, no dangling dependency on the fault proxy.
        if broker_down:
            pids['broker'] = launch('broker-restored', broker_command, broker_env)
            (mq/'pids.json').write_text(json.dumps(pids))
        stop_owned(state['java'], local/state['jar'])
        state['java'] = launch('java-restored', command[:-1], env)
        (local/'live-state.json').write_text(json.dumps(state))
        if proxy_pid is not None:
            stop_owned(proxy_pid, Path(__file__).resolve())


if __name__ == '__main__':
    main()
