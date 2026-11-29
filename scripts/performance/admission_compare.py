"""Counterbalanced real-KB admission experiment; all failed cohorts are retained."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

from smoke import ROOT
from evaluation_history import register


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--private-runtime',type=Path,required=True)
    parser.add_argument('--existing-runtime',type=Path,required=True)
    args=parser.parse_args()
    out=args.output.resolve();private=args.private_runtime.resolve()
    out.mkdir(parents=True,exist_ok=False);private.mkdir(parents=True,exist_ok=False)
    schedule=[(r,v,'normal') for r,order in [(1,['control','candidate']),(2,['candidate','control']),(3,['control','candidate'])] for v in order]
    schedule += [(0,v,'overload') for v in ['control','candidate']]
    reports=[]
    for round_number,variant,workload in schedule:
        name=f'r{round_number}-{variant}-{workload}';target=out/name
        command=[sys.executable,str(ROOT/'scripts/performance/real_kb.py'),'--existing-runtime',str(args.existing_runtime.resolve()),
            '--private-runtime',str(private/name),'--output',str(target),'--rounds','1','--admission','on' if variant=='candidate' else 'off','--workload',workload]
        print('START COHORT',name,flush=True)
        with (out/(name+'-driver.log')).open('x',encoding='utf-8') as log:
            result=subprocess.Popen(command,cwd=ROOT,stdout=log,stderr=subprocess.STDOUT)
            try:result.wait(timeout=800)
            except subprocess.TimeoutExpired:
                if os.name=='nt':subprocess.run(['taskkill','/PID',str(result.pid),'/T','/F'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                else:result.kill()
                result.wait();raise RuntimeError('Cohort deadline; own service/load process tree stopped, preserve partial output')
        completion=json.loads((target/'completion.json').read_text()) if (target/'completion.json').exists() else {}
        passed=result.returncode==0 and completion.get('status')=='passed-real-kb-baseline'
        entry=dict(name=name,variant=variant,round=round_number,workload=workload,exit_code=result.returncode,passed=passed,completion=completion)
        reports.append(entry);(out/'cohorts.json').write_text(json.dumps(reports,indent=2),encoding='utf-8')
        if target.exists():
            record=register(evaluation_id='JAVA-ADMISSION-20261026-'+name.upper(),label='Java admission '+name,
                kind='overload-diagnostic' if workload=='overload' else 'formal-comparison',outcome='passed' if passed else 'failed',policy='confluence_space_local',
                change='Admission '+variant+' / '+workload,artifacts=target,
                reports=[ROOT/'docs/optimizations/JAVA-ADMISSION-20261026-V1/plan.md',ROOT/'docs/optimizations/JAVA-ADMISSION-20261026-V1/learning.md'],
                previous_id='PLAN-JAVA-ADMISSION-20261026-V1',notes='Real existing KB and 10 development employees; failed cohorts preserved; final paired decision is separate.')
            print('ARCHIVED',record['evaluation_id'],flush=True)
        print('END COHORT',name,'passed=',passed,flush=True)
        if not passed and workload=='normal':raise RuntimeError('Normal-load gate failed; preserve cohort before any source/config changes')
        if not passed and variant=='candidate':raise RuntimeError('Candidate overload gate failed; do not claim bounded recovery acceptance')
    print('All cohorts completed; analyze original samples before adoption.',flush=True)


if __name__=='__main__':main()
