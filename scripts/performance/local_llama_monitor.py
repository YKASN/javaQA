"""Numeric process/GPU observations for the isolated local Llama run."""
import csv
import json
import os
from pathlib import Path
import subprocess
import time
import psutil

RUN=Path('D:/javaqa-runtime/LOCAL-LLAMA-JMETER-20261102-V1')
if __name__=='__main__':
    (RUN/'private/monitor-pid.json').write_text(json.dumps({'pid':os.getpid(),'created':psutil.Process().create_time()}))
    cache={}
    with (RUN/'evidence/resources.csv').open('x',newline='') as f:
        writer=csv.writer(f);writer.writerow(['epoch','host_cpu_percent','memory_available_mib','service','pid','rss_mib','threads','cpu_percent','gpu_utilization','gpu_memory_mib'])
        while not (RUN/'private/stop-monitor').exists():
            gpu=['','']
            try:
                r=subprocess.run(['nvidia-smi','--query-gpu=utilization.gpu,memory.used','--format=csv,noheader,nounits'],capture_output=True,text=True,timeout=5)
                if r.returncode==0:gpu=r.stdout.strip().split(',')
            except (OSError,subprocess.TimeoutExpired):pass
            targets=[]
            for label in ['java','agent']:
                p=RUN/f'private/{label}-pid.json'
                if p.exists():
                    record=json.loads(p.read_text())
                    try:
                        process=psutil.Process(record['pid'])
                        if abs(process.create_time()-record['created'])<.1:
                            targets.append((label,process.pid))
                            targets.extend((label+'-child',child.pid) for child in process.children(recursive=True))
                    except psutil.Error:pass
            for p in psutil.process_iter(['pid','name','cmdline']):
                try:
                    if p.info['name']=='ollama.exe' and any('runner'==x for x in (p.info['cmdline'] or [])):targets.append(('llama-runner',p.pid))
                except psutil.Error:pass
            now=time.time();host=psutil.cpu_percent();available=psutil.virtual_memory().available/1048576
            for label,pid in targets:
                try:
                    if pid not in cache:cache[pid]=psutil.Process(pid)
                    p=cache[pid];writer.writerow([now,host,round(available,1),label,pid,round(p.memory_info().rss/1048576,1),p.num_threads(),p.cpu_percent(),*gpu])
                except psutil.Error:pass
            f.flush();time.sleep(5)
