"""Live Java -> Python -> simulator contract smoke, with explicitly controlled retrieval/native fixtures.

No external model, Milvus or native source acceptance is claimed. All data/secrets/ports are isolated.
Build the Java jar before running this script with the repository Python environment.
"""
from __future__ import annotations
from contextlib import contextmanager
import json
import argparse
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

ROOT = Path(__file__).resolve().parents[2]

FIXTURE_APP = '''
import hashlib
import os
from types import SimpleNamespace
from fastapi import FastAPI
from fastapi.responses import JSONResponse
from agent.api.performance_routes import router
from agent.api.chat_routes import get_agent
from agent.service.backend_authority import BackendAuthority
from agent.service.permission_service import PermissionService, PermissionResolutionError
from agent.service.access_guard import CURRENT_ACCESS_GUARD
from agent.schemas.tool_execution import Evidence
from agent.service.source_access import SourceAccessProvider

document={"doc_id":"doc1","title":"Controlled review policy","content":"The review deadline is Friday.","source_version":1,"source_url":"https://example.atlassian.net/wiki/spaces/A/pages/1/Policy","metadata":{"space_id":"101"}}
# Only native read/retrieval are controlled. Local identity/grants/execution handles use real Java HTTP.
provider=SourceAccessProvider(mode="confluence_space_local",document_loader=lambda id:document if id=="doc1" else None)
permissions=PermissionService(authority=BackendAuthority(),source_provider=provider)
def retrieve(**kwargs):
    guard=CURRENT_ACCESS_GUARD.get()
    arguments=guard.prepare_tool("search_documents",kwargs["arguments"])
    rows=[]
    if "doc1" in arguments["filters"]["doc_ids"] and os.getenv("SMOKE_EMPTY_CONTEXT") != "true":
        rows=[Evidence(doc_id="doc1",chunk_id="doc1_chunk_0",title=document["title"],content=document["content"],score=.9,
            source_version=1,content_hash=hashlib.sha256(document["content"].encode()).hexdigest(),retrieval_query=arguments["query"],retrieval_mode="hybrid")]
    guard.capture_tool("search_documents",{},rows)
    return SimpleNamespace(success=True,evidence=rows)
app=FastAPI();app.include_router(router,prefix="/api/internal")
app.dependency_overrides[get_agent]=lambda:SimpleNamespace(permission_service=permissions,tool_executor=SimpleNamespace(execute=retrieve))
@app.exception_handler(PermissionResolutionError)
async def denied(request,error):return JSONResponse({"detail":error.code},status_code=error.status_code)
@app.get("/health")
def health():return {"fixture":"controlled-retrieval-and-native-read"}
'''


def free_port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


@contextmanager
def temporary_services():
    directory=tempfile.TemporaryDirectory(prefix="javaqa-performance-smoke-")
    try:
        yield directory.name
    finally:
        # Windows can briefly retain a child/log handle after process exit.
        for attempt in range(10):
            try:
                directory.cleanup()
                break
            except PermissionError:
                if attempt==9:raise
                time.sleep(.2)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--engine", choices=("python","jmeter","jmeter-arrival"),default="python")
    parser.add_argument("--report-output",type=Path,help="Keep the generated report outside temporary service data")
    parser.add_argument("--empty-context",action="store_true",help="Prove that fast empty-context responses fail the performance gate")
    args=parser.parse_args()
    jar = ROOT / "backend/target/backend-0.1.0-SNAPSHOT.jar"
    if not jar.exists():
        raise SystemExit("Run mvn -f backend/pom.xml package first")
    simulator_port, python_port, java_port = free_port(), free_port(), free_port()
    with temporary_services() as directory:
        temp = Path(directory)
        (temp / "fixture_app.py").write_text(FIXTURE_APP, encoding="utf-8")
        seed = temp / "seed.sql"
        seed.write_text("INSERT INTO app_space_grants(user_id,site,space_id,can_read,updated_at) VALUES('dev-user','example.atlassian.net','101',TRUE,0);"
            +"INSERT INTO app_document_sources(doc_id,site,space_id,active,source_version,content_hash,sync_token,updated_at) VALUES('doc1','example.atlassian.net','101',TRUE,'1','"+__import__('hashlib').sha256(b'The review deadline is Friday.').hexdigest()+"','fixture',0);", encoding="utf-8")
        questions = temp / "questions.txt"
        questions.write_text("What is the review deadline?\n", encoding="utf-8")
        env = {**os.environ, "PYTHONPATH": os.pathsep.join(str(path) for path in
            (temp, ROOT, ROOT/"agent", ROOT/"toolset", ROOT/"data-pipeline")),
            "HOST": "127.0.0.1", "SIMULATOR_TOKEN": secrets.token_hex(32),
            "SIMULATOR_PORT": str(simulator_port), "SIMULATOR_HOST": "127.0.0.1",
            "SIMULATOR_MIN_DELAY_SECONDS": "3", "SIMULATOR_MAX_DELAY_SECONDS": "4",
            "PERFORMANCE_TEST_ENABLED": "true", "ALLOW_DEV_LOGIN": "true", "SESSION_COOKIE_SECURE": "false",
            "BACKEND_HOST": "127.0.0.1", "BACKEND_PORT": str(java_port),
            "BACKEND_DATABASE_URL": "jdbc:h2:file:" + (temp/"database").as_posix(),
            "BACKEND_ATTACHMENT_DIR": str(temp/"attachments"),
            "SPRING_SQL_INIT_DATA_LOCATIONS": seed.as_uri(),
            "AGENT_API_KEY": secrets.token_hex(32), "AGENT_INTERNAL_TOKEN": secrets.token_hex(32),
            "BACKEND_INTERNAL_TOKEN": secrets.token_hex(32),
            "BACKEND_BASE_URL": f"http://127.0.0.1:{java_port}", "PYTHON_SERVICE_URL": f"http://127.0.0.1:{python_port}",
            "PERFORMANCE_SIMULATOR_URL": f"http://127.0.0.1:{simulator_port}"}
        if args.empty_context: env["SMOKE_EMPTY_CONTEXT"]="true"
        commands = [([sys.executable, "-m", "infrastructure.model_simulator"], "simulator"),
            ([sys.executable, "-m", "uvicorn", "fixture_app:app", "--host", "127.0.0.1", "--port", str(python_port), "--no-access-log"], "python"),
            ([shutil.which("java"), "-jar", str(jar)], "java")]
        processes, logs = [], []
        try:
            for command, name in commands:
                log = (temp / (name + ".log")).open("w", encoding="utf-8"); logs.append(log)
                processes.append(subprocess.Popen(command, cwd=temp, env=env, stdout=log, stderr=subprocess.STDOUT))
            deadline = time.monotonic() + 45
            urls = [env["BACKEND_BASE_URL"] + "/ready", env["PYTHON_SERVICE_URL"] + "/health", env["PERFORMANCE_SIMULATOR_URL"] + "/health"]
            while time.monotonic() < deadline:
                try:
                    if all(requests.get(url, timeout=1).status_code == 200 for url in urls): break
                except requests.RequestException: pass
                if any(process.poll() is not None for process in processes): raise RuntimeError("smoke_service_exited")
                time.sleep(.2)
            else: raise RuntimeError("smoke_startup_deadline")
            report_path=args.report_output.resolve() if args.report_output else temp/"report"
            if args.engine == "python":
                load_command=[sys.executable,str(ROOT/"scripts/performance/load.py"),"--concurrency","4","--requests","4"]
            else:
                load_command=[sys.executable,str(ROOT/"scripts/performance/jmeter/run.py"),"--environment-id","isolated-controlled-retrieval-fixture","--simulator-url",env["PERFORMANCE_SIMULATOR_URL"]]
                if args.engine == "jmeter":load_command += ["--users","4","--loops","1"]
                else:load_command += ["--model","arrival","--rate","2","--duration-seconds","4","--drain-seconds","8"]
            load_command += ["--base-url",env["BACKEND_BASE_URL"],"--dev-login","--queries",str(questions),"--warmup","0","--output",str(report_path)]
            result = subprocess.run(load_command,env=env,cwd=ROOT,capture_output=True,text=True,timeout=120)
            if result.returncode != (1 if args.empty_context else 0):
                for name in ("console.log","jmeter.log","dashboard.log","summary.json"):
                    file=report_path/name
                    if file.exists():print(name+" tail:\n"+file.read_text(encoding="utf-8",errors="replace")[-3500:],file=sys.stderr)
                raise RuntimeError("smoke_runner_failed: " + result.stdout[-2500:] + result.stderr[-1500:])
            summary = json.loads((report_path/"summary.json").read_text())
            assert summary["requests"] > 0
            if args.empty_context:
                assert summary["successes"] == 0 and summary["outcomes"] == {"no_context":summary["requests"]}
                if args.engine != "python":assert "failed_or_empty_context_probes" in summary["gate_failures"]
            else:
                assert summary["successes"] == summary["requests"]
            if args.engine != "jmeter-arrival":assert summary["requests"] == 4
            assert summary["elapsed_seconds"] < (15 if args.engine == "jmeter-arrival" else 10), "Concurrent HTTP requests must not serialize their 3-4s waits"
            metrics = requests.get(env["PERFORMANCE_SIMULATOR_URL"] + "/metrics",
                headers={"Authorization": "Bearer " + env["SIMULATOR_TOKEN"]}, timeout=5).text
            if args.engine != "jmeter-arrival" and not args.empty_context:assert "javaqa_simulator_peak 4" in metrics
            assert "javaqa_simulator_completed "+str(summary["successes"]) in metrics
            if args.engine != "python":
                for file in report_path.rglob("*"):
                    if file.is_file():
                        data=file.read_bytes()
                        for secret in (env["SIMULATOR_TOKEN"],env["AGENT_API_KEY"],env["AGENT_INTERNAL_TOKEN"],env["BACKEND_INTERNAL_TOKEN"],"What is the review deadline?"):
                            assert secret.encode() not in data, "Sensitive input leaked into report: "+file.name
            if args.report_output:print("Retained report: "+str(report_path))
            print("PASS: live Java session/CSRF/ownership + Java-authorized Python TopK fixture + external simulator + load runner")
            print(f"{args.engine}: {summary['requests']} completed probes: {summary['elapsed_seconds']}s; simulated wait P50: "
                  f"{summary['latency_success_only_ms']['delay_actual_ms']['p50']}ms. Retrieval/native read are controlled fixtures.")
        except Exception:
            for log in logs: log.flush()
            for _, name in commands:
                path = temp / (name + ".log")
                if path.exists(): print(name + " log tail:\n" + path.read_text(encoding="utf-8", errors="replace")[-4000:], file=sys.stderr)
            raise
        finally:
            for process in reversed(processes):
                if process.poll() is None:
                    if os.name=="nt":
                        subprocess.run(["taskkill","/PID",str(process.pid),"/T","/F"],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                    else:process.terminate()
                try: process.wait(timeout=10)
                except subprocess.TimeoutExpired: process.kill(); process.wait()
            for log in logs: log.close()


if __name__ == "__main__": main()
