"""Start the three local services with isolated configuration; never modifies infrastructure."""
from __future__ import annotations
import argparse
import secrets
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time
from datetime import datetime
from urllib.request import urlopen
from urllib.error import URLError
from dotenv import dotenv_values

ROOT=Path(__file__).resolve().parents[1]


def runtime_directory(configured=None):
    default = 'D:/javaqa-runtime/javaQA-daily' if os.name == 'nt' else str(ROOT/'.cache/daily')
    directory=Path(configured or os.getenv('JAVAQA_RUNTIME_DIR') or default).expanduser().resolve()
    directory.mkdir(parents=True,exist_ok=True)
    if shutil.disk_usage(directory).free < 2*1024**3:
        raise SystemExit('Daily runtime requires at least 2 GiB free space on its configured drive')
    return directory


def wait_backend(process, env):
    url='http://127.0.0.1:'+env.get('BACKEND_PORT','8080')+'/ready'
    deadline=time.monotonic()+120
    while time.monotonic()<deadline:
        if process.poll() is not None:
            raise SystemExit('Java exited before readiness; inspect the launch logs')
        try:
            with urlopen(url,timeout=2) as response:
                if response.status==200:return
        except (URLError,TimeoutError,OSError):pass
        time.sleep(.5)
    raise SystemExit('Java readiness timed out; inspect the launch logs')

def environment(component):
    values={k:v for k,v in dotenv_values(ROOT/component/".env").items() if v is not None}
    return {**values,**os.environ}

def agent_python(env):
    """Select the operator's isolated GPU runtime without changing launcher Python."""
    configured=env.get("AGENT_PYTHON_EXECUTABLE", "").strip()
    if not configured:return sys.executable
    path=Path(configured).expanduser().resolve()
    if not path.is_file():raise SystemExit("Configured AGENT_PYTHON_EXECUTABLE does not exist")
    return str(path)


def verify_agent_runtime(executable, env):
    if not any(env.get(key, "").startswith("cuda") for key in ("RERANK_DEVICE","LOCAL_EMBEDDING_DEVICE")):return
    code="import os,torch; assert torch.cuda.is_available(); [torch.ones(1,device=os.environ[k]).add(1).cpu() for k in ('RERANK_DEVICE','LOCAL_EMBEDDING_DEVICE') if os.getenv(k,'').startswith('cuda')]"
    result=subprocess.run([executable,"-c",code],env=env,capture_output=True,text=True,timeout=30)
    if result.returncode:raise SystemExit("Configured GPU devices require an Agent Python runtime with working CUDA kernels")


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--performance",action="store_true",help="Enable the isolated synthetic-generation benchmark")
    parser.add_argument("--runtime-dir",help="Project-specific build/log/temp directory; Windows defaults to D:/javaqa-runtime/javaQA-daily")
    args=parser.parse_args()
    runtime=runtime_directory(args.runtime_dir)
    launch=runtime/('launch-'+datetime.now().strftime('%Y%m%d-%H%M%S-%f'));launch.mkdir()
    python_env=environment("agent");java_env=environment("backend");web_env=dict(os.environ)
    for env in (python_env,java_env,web_env):
        env.update(TEMP=str(launch),TMP=str(launch))
    web_env['AI_QA_VITE_CACHE_DIR']=str(runtime/'vite-cache')
    agent_executable=agent_python(python_env)
    verify_agent_runtime(agent_executable,python_env)
    simulator_env=None
    if args.performance:
        simulator_env=environment("infrastructure/model_simulator")
        token=secrets.token_hex(32)
        simulator_env["SIMULATOR_TOKEN"]=token
        simulator_env["SIMULATOR_HOST"]="127.0.0.1"
        python_env.update(SIMULATOR_TOKEN=token,PERFORMANCE_TEST_ENABLED="true",
            PERFORMANCE_SIMULATOR_URL="http://127.0.0.1:"+simulator_env.get("SIMULATOR_PORT","8011"))
        java_env["PERFORMANCE_TEST_ENABLED"]="true"
        java_env.update(SIMULATOR_TOKEN=token,PERFORMANCE_SIMULATOR_URL=python_env['PERFORMANCE_SIMULATOR_URL'])
        for name in ('QUESTION_TOPK_CACHE_ENABLED','QUESTION_CACHE_EPOCH','PERFORMANCE_PREPARATION_ONLY'):
            if name in python_env and name not in java_env:java_env[name]=python_env[name]
    for name in ("AGENT_API_KEY","AGENT_INTERNAL_TOKEN","BACKEND_INTERNAL_TOKEN"):
        if not java_env.get(name) or java_env.get(name)!=python_env.get(name) or len(java_env[name])<32:
            raise SystemExit(f"Set matching {name} values (32+ characters) in backend/.env and agent/.env")
    if java_env.get('MODEL_GUARD_ENABLED','false').lower()=='true':
        secret=java_env.get('MODEL_GATEWAY_TOKEN','')
        if len(secret)<32 or secret!=python_env.get('MODEL_GATEWAY_TOKEN'):
            raise SystemExit('Set matching MODEL_GATEWAY_TOKEN (32+ characters) in backend/.env and agent/.env')
        if java_env.get('MODEL_ADMISSION_ENABLED','false').lower()!='true':
            raise SystemExit('Model protection requires MODEL_ADMISSION_ENABLED=true')
        if args.performance and java_env.get('MODEL_GUARD_SIMULATOR','false').lower()!='true':
            raise SystemExit('The performance profile requires an explicitly configured loopback model simulator; use real_kb.py --model-guard on')
        python_env['MODEL_GATEWAY_ENABLED']='true'
        python_env['LLM_API_KEY']=''
        for name in ('MODEL_PROVIDER_KEY','MODEL_QUOTA_REDIS_PASSWORD','MODEL_QUOTA_MAINTENANCE_TOKEN'):
            python_env.pop(name,None)
    for executable in ("java","mvn","pnpm"):
        if not shutil.which(executable):raise SystemExit(f"Missing executable: {executable}")
    processes=[];logs=[]
    try:
        commands=[([shutil.which("mvn"),'-Djavaqa.build.directory='+str(runtime/'backend-build'),"spring-boot:run"],ROOT/"backend",java_env),
            ([agent_executable,str(ROOT/"agent"/"serve.py")],ROOT,python_env),
            ([shutil.which("pnpm"),"dev","--strictPort"],ROOT/"frontend",web_env)]
        if simulator_env is not None:
            commands.insert(0,([sys.executable,"-m","infrastructure.model_simulator"],ROOT,simulator_env))
            print("PERFORMANCE PROFILE: actual retrieval, simulated generation, no synthetic chat persistence.",flush=True)
        for command,directory,env in commands:
            log=(launch/('service-'+str(len(processes))+'.log')).open('ab');logs.append(log)
            processes.append(subprocess.Popen(command,cwd=directory,env=env,stdout=log,stderr=subprocess.STDOUT))
            if directory==ROOT/'backend':wait_backend(processes[-1],java_env)
        import json
        (launch/'processes.json').write_text(json.dumps({'supervisor':os.getpid(),'workspace':str(ROOT),
            'processes':[{'pid':p.pid,'command':command} for p,(command,_,_) in zip(processes,commands)]},indent=2),encoding='utf-8')
        (runtime/'latest-launch.txt').write_text(str(launch),encoding='utf-8')
        print('Runtime/logs: '+str(launch),flush=True)
        print("Vue http://127.0.0.1:5173 | Java :8080 | Python :8000. Ctrl+C stops this launch.",flush=True)
        while all(process.poll() is None for process in processes):time.sleep(0.5)
        raise SystemExit(next((process.returncode or 1 for process in processes if process.poll() is not None),1))
    except KeyboardInterrupt:pass
    finally:
        for process in reversed(processes):
            if process.poll() is None:
                if os.name=="nt":subprocess.run(["taskkill","/PID",str(process.pid),"/T","/F"],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                else:process.terminate()
        for process in processes:
            try:process.wait(timeout=10)
            except subprocess.TimeoutExpired:process.kill()
        for log in logs:log.close()

if __name__=="__main__":main()
