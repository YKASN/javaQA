"""Resource deployment CLI talks to Java; it never opens a local resource database."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread


def test_seed_and_publish_cli_preserve_existing_resource_versions(tmp_path):
    root=Path(__file__).resolve().parents[3]
    records={}
    class Java(BaseHTTPRequestHandler):
        def log_message(self,*args):pass
        def do_PUT(self):
            assert self.headers['X-Backend-Internal-Token']=='i'*32
            assert self.headers['X-Catalog-Token']=='p'*32
            body=json.loads(self.rfile.read(int(self.headers['Content-Length'])))
            key=self.path.rsplit('/',1)[1];previous=records.get(key)
            if not(previous and body.get('only_missing')):
                records[key]={'value':body['value'],'version':previous['version']+1 if previous else 1}
            self.send_response(200);self.send_header('Content-Type','application/json');self.end_headers();self.wfile.write(b'{"stored":true}')
    server=ThreadingHTTPServer(('127.0.0.1',0),Java);thread=Thread(target=server.serve_forever,daemon=True);thread.start()
    environment={**os.environ,'BACKEND_BASE_URL':f'http://127.0.0.1:{server.server_port}',
        'BACKEND_INTERNAL_TOKEN':'i'*32,'BACKEND_CATALOG_TOKEN':'p'*32,'STATIC_RESOURCES_DB_ENABLED':'false',
        'MEMORY_CACHE_ENABLED':'false','RAG_CACHE_ENABLED':'false','KNOWLEDGE_CACHE_ENABLED':'false','STATIC_CACHE_ENABLED':'false'}
    def run(*args):
        result=subprocess.run([sys.executable,'-m','cache_resources',*args],cwd=root/'agent',env=environment,capture_output=True,text=True,timeout=30)
        assert result.returncode==0,result.stderr
    try:
        run('seed');assert len(records)==9
        template=tmp_path/'prompt.txt';template.write_text('Use only the verified source context.','utf-8')
        run('put','--name','prompt.fast.general','--kind','prompt','--file',str(template));run('seed')
        assert records['prompt.fast.general']=={'version':2,'value':'Use only the verified source context.'}
        assert not list(tmp_path.glob('*.sqlite'))
    finally:
        server.shutdown();server.server_close();thread.join(timeout=3)
