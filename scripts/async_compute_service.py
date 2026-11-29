"""Loopback-only isolated compute host; one bounded subprocess per workflow, no business storage."""
import asyncio
import hashlib
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import time
import httpx
from fastapi import FastAPI, HTTPException, Request

ROOT = Path(__file__).resolve().parents[1]
app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
slots = {'KB': asyncio.Semaphore(1)}


async def validate(request, kind, resource, raw):
    secret = os.getenv('ASYNC_COMPUTE_TOKEN', '')
    if len(secret) < 32 or not secrets.compare_digest(request.headers.get('authorization', ''), 'Bearer ' + secret):
        raise HTTPException(403, 'compute_authentication_required')
    job, token = request.headers.get('x-job-id', ''), request.headers.get('x-job-token', '')
    try:
        fence, deadline = int(request.headers['x-job-fence']), int(request.headers['x-job-deadline'])
    except (KeyError, ValueError) as exc:
        raise HTTPException(422, 'invalid_job_handle') from exc
    if deadline <= time.time()*1000:
        raise HTTPException(409, 'job_deadline_exceeded')
    backend = os.environ.get('BACKEND_BASE_URL', 'http://127.0.0.1:8080').rstrip('/')
    from urllib.parse import urlsplit
    uri = urlsplit(backend)
    if uri.scheme != 'http' or uri.hostname not in {'127.0.0.1', 'localhost', '::1'} or uri.path or uri.username or uri.query or uri.fragment:
        raise HTTPException(503, 'invalid_backend_url')
    async with httpx.AsyncClient(trust_env=False, timeout=3, follow_redirects=False) as client:
        result = await client.post(backend + '/internal/async/validate', headers={
            'X-Backend-Internal-Token': os.environ.get('BACKEND_INTERNAL_TOKEN', '')},
            json={'job_id': job, 'token': token, 'fence': fence})
    if result.status_code != 200:
        raise HTTPException(409, 'stale_worker')
    bound = result.json()
    if bound['kind'] != kind or (resource and bound['resource_key'] != resource):
        raise HTTPException(409, 'job_binding_mismatch')
    expected = bound['input_hash']
    if hashlib.sha256(raw).hexdigest() != expected:
        raise HTTPException(409, 'job_input_changed')
    return min(900, (deadline-time.time()*1000)/1000)


async def body(request, limit):
    raw = bytearray()
    async for block in request.stream():
        raw.extend(block)
        if len(raw) > limit:
            raise HTTPException(413, 'compute_input_too_large')
    return bytes(raw)


async def run(kind, payload, timeout):
    slot = slots[kind]
    if slot.locked():
        raise HTTPException(429, 'compute_capacity_full')
    async with slot:
        env = os.environ.copy()
        env['PYTHONPATH'] = os.pathsep.join(str(ROOT/p) for p in ('toolset', 'data-pipeline', 'agent', '.'))
        env.update({'LOCAL_EMBEDDING_DEVICE': 'cpu', 'EMBEDDING_PROVIDER': 'local', 'PYTHONIOENCODING': 'utf-8'})
        process = await asyncio.create_subprocess_exec(sys.executable, '-m', 'pipeline.async_compute',
            stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL,
            cwd=ROOT, env=env, **({'creationflags': subprocess.CREATE_NO_WINDOW} if os.name == 'nt' else {'start_new_session': True}))
        close_limits = None
        try:
            from async_process_limits import attach
            close_limits = attach(process.pid, int(os.getenv('ASYNC_MEMORY_BYTES', str(6*1024**3))))
            async def exchange():
                async def write():
                    process.stdin.write(json.dumps({'kind': kind, 'input': payload}).encode())
                    await process.stdin.drain()
                    process.stdin.close()
                writer = asyncio.create_task(write())
                output = bytearray()
                try:
                    while block := await process.stdout.read(65536):
                        output.extend(block)
                        if len(output) > 64*1024*1024:
                            raise HTTPException(413, 'compute_result_too_large')
                    await writer
                    await process.wait()
                    return bytes(output)
                finally:
                    if not writer.done():
                        writer.cancel()
                        await asyncio.gather(writer, return_exceptions=True)
            output = await asyncio.wait_for(exchange(), timeout=timeout)
            if process.returncode != 0:
                raise HTTPException(503, 'compute_failed')
            if len(output) > 64*1024*1024:
                raise HTTPException(413, 'compute_result_too_large')
            return json.loads(output)
        except asyncio.TimeoutError as exc:
            raise HTTPException(503, 'compute_deadline_exceeded') from exc
        finally:
            if process.returncode is None:
                if os.name == 'nt':
                    await asyncio.to_thread(subprocess.run, ['taskkill', '/PID', str(process.pid), '/T', '/F'],
                                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW)
                else:
                    import signal
                    os.killpg(process.pid, signal.SIGKILL)
                await process.wait()
            if close_limits:
                close_limits()


@app.post('/documents')
async def documents(request: Request):
    raw = await body(request, 8*1024*1024)
    timeout = await validate(request, 'KB', None, raw)
    return await run('KB', json.loads(raw), timeout)


if __name__ == '__main__':
    from dotenv import dotenv_values
    for key, value in dotenv_values(ROOT/'data-pipeline/.env').items():
        if value is not None:
            os.environ.setdefault(key, value)
    import uvicorn
    uvicorn.run(app, host='127.0.0.1', port=int(os.getenv('ASYNC_COMPUTE_PORT', '18085')), workers=1, limit_concurrency=4)
