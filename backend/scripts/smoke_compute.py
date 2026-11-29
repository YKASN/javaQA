"""Real HTTP Java -> real Python text parser smoke, isolated data; no model/native acceptance.
Build backend first: mvn -f backend/pom.xml package
Run with the repository Python environment from any directory.
"""
from __future__ import annotations
import base64
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import requests

ROOT=Path(__file__).resolve().parents[2]

def port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1",0));return listener.getsockname()[1]

def main():
    jar=ROOT/"backend/target/backend-0.1.0-SNAPSHOT.jar"
    if not jar.is_file():raise SystemExit("Build backend with Maven package first")
    python_port,java_port=port(),port();processes=[]
    with tempfile.TemporaryDirectory(prefix="javaqa-live-smoke-") as directory:
        temp=Path(directory);logs=[]
        env={**os.environ,"AGENT_API_KEY":secrets.token_hex(32),"AGENT_INTERNAL_TOKEN":secrets.token_hex(32),"BACKEND_INTERNAL_TOKEN":secrets.token_hex(32),
             "PYTHONPATH":os.pathsep.join(str(ROOT/p) for p in ("","agent","toolset","data-pipeline")),
             "ALLOW_DEV_LOGIN":"true","SESSION_COOKIE_SECURE":"false","BACKEND_HOST":"127.0.0.1","BACKEND_PORT":str(java_port),
             "BACKEND_DATABASE_URL":"jdbc:h2:file:"+str(temp/"database").replace("\\","/"),"BACKEND_ATTACHMENT_DIR":str(temp/"attachments"),
             "ATTACHMENT_ENCRYPTION_KEY":base64.urlsafe_b64encode(secrets.token_bytes(32)).decode(),"PYTHON_SERVICE_URL":f"http://127.0.0.1:{python_port}",
             "BACKEND_BASE_URL":f"http://127.0.0.1:{java_port}","COMPUTE_SMOKE_PORT":str(python_port)}
        code="from fastapi import FastAPI; from agent.api.compute_routes import router; import os,uvicorn; app=FastAPI(); app.include_router(router,prefix='/api/internal'); uvicorn.run(app,host='127.0.0.1',port=int(os.environ['COMPUTE_SMOKE_PORT']))"
        try:
            for command,name in [([sys.executable,"-c",code],"python"),([shutil.which("java"),"-jar",str(jar)],"java")]:
                log=open(temp/(name+".log"),"w",encoding="utf-8");logs.append(log)
                processes.append(subprocess.Popen(command,env=env,cwd=temp,stdout=log,stderr=subprocess.STDOUT))
            java=env["BACKEND_BASE_URL"];browser=requests.Session()
            deadline=time.monotonic()+45
            while time.monotonic()<deadline:
                try:
                    if requests.get(java+"/ready",timeout=1).status_code==200 and requests.get(env["PYTHON_SERVICE_URL"]+"/openapi.json",timeout=1).status_code==200:break
                except requests.RequestException:pass
                if any(p.poll() is not None for p in processes):raise RuntimeError("service exited")
                time.sleep(.2)
            else:raise RuntimeError("service startup deadline")
            def call(method,path,**kwargs):
                result=browser.request(method,java+path,timeout=15,**kwargs)
                assert result.ok,(path,result.status_code,result.text)
                return result
            call("GET","/api/session");csrf={"x-csrf-token":browser.cookies["csrf-token"]}
            assert call("POST","/api/auth/dev-login",headers=csrf).json()["user"]["id"]=="dev-user"
            batch=call("POST","/api/attachment-batches",headers=csrf,json={"scope":"draft"}).json()["id"]
            raw=b"The project review deadline is Friday."
            attachment=call("POST",f"/api/attachment-batches/{batch}/files",headers={**csrf,"Content-Type":"text/plain","X-File-Name-B64":base64.urlsafe_b64encode(b"notes.txt").decode()},data=raw).json()["id"]
            for _ in range(100):
                status=call("GET",f"/api/attachments/{attachment}").json()["status"]
                if status!="parsing":break
                time.sleep(.1)
            assert status=="ready",status
            evidence=call("GET",f"/api/attachments/{attachment}/evidence").json()["items"]
            assert evidence[0]["content"]==raw.decode()
            assert raw not in (temp/"attachments"/(attachment+".blob")).read_bytes()
            chat=call("POST","/api/chats",headers=csrf,json={"input":"What is the deadline?","attachment_ids":[attachment]}).json()["id"]
            internal={"X-Backend-Internal-Token":env["BACKEND_INTERNAL_TOKEN"]}
            authority=requests.post(java+"/internal/python/access",headers=internal,json={"user_id":"dev-user","doc_ids":[]},timeout=5)
            assert authority.status_code==200 and authority.json()["allowed_doc_ids"]==[]
            original=requests.get(java+f"/internal/python/attachments/{attachment}/content",headers=internal,params={"user_id":"dev-user","chat_id":chat},timeout=5)
            assert original.status_code==200 and original.content==raw
            call("DELETE",f"/api/attachments/{attachment}",headers=csrf)
            assert browser.get(java+f"/api/attachments/{attachment}",timeout=5).status_code==404
            print("PASS: live Java session/CSRF/upload -> real Python text parser -> Java encrypted storage/evidence/chat binding/internal authority/delete")
        except Exception:
            for log in logs:log.flush()
            for name in ("python","java"):
                path=temp/(name+".log")
                if path.exists():print(name+" service log tail:\n"+path.read_text(encoding="utf-8",errors="replace")[-5000:],file=sys.stderr)
            raise
        finally:
            for process in reversed(processes):
                if process.poll() is None:process.terminate()
                try:process.wait(timeout=10)
                except subprocess.TimeoutExpired:process.kill();process.wait()
            for log in logs:log.close()

if __name__=="__main__":main()
