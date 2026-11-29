"""Bounded real-model campaign; retains every attempt and stops on failed steady gates."""
import json
from pathlib import Path
import subprocess
import sys
import argparse
import re
from datetime import datetime,timezone

ROOT=Path(__file__).resolve().parents[2]
RUN=Path('D:/javaqa-runtime/LOCAL-LLAMA-JMETER-20261102-V1')


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--label',default='');parser.add_argument('--rate',type=float,default=.3);parser.add_argument('--skip-probe',action='store_true')
    args=parser.parse_args()
    if args.label and not re.fullmatch('[a-z][a-z0-9-]{0,30}',args.label):parser.error('safe unique label required')
    if not .01<=args.rate<=.3:parser.error('bounded normal rate required')
    prefix=args.label+'-' if args.label else ''
    cases=([('closed-10',['--users','10','--loops','3'])] if not args.skip_probe else [])+[
           *[(f'steady-r{i}',['--users','10','--model','arrival','--rate',str(args.rate),'--duration-seconds','180','--drain-seconds','30']) for i in range(1,4)],
           ('sustained-30m',['--users','10','--model','arrival','--rate',str(args.rate),'--duration-seconds','1800','--drain-seconds','30']),
           ('burst-recovery',['--users','10','--model','burst','--stages-file',str(ROOT/'scripts/performance/jmeter/local-llama-surge-v1.json'),'--drain-seconds','60'])]
    receipt=RUN/('evidence/'+prefix+'campaign.json')
    if receipt.exists():raise RuntimeError('new_campaign_required')
    records=[]
    for base_name,options in cases:
        name=prefix+base_name
        command=[sys.executable,str(ROOT/'scripts/performance/jmeter/run.py'),'--track','real-chat','--base-url','http://127.0.0.1:28110',
                 '--identities-file',str(RUN/'private/identities.json'),'--runtime-config',str(RUN/'private/configuration.json'),
                 '--queries',str(RUN/'private/queries.txt'),'--output',str(RUN/'evidence'/name),'--private-answers',str(RUN/'private'/('answers-'+name)),*options]
        record={'name':name,'command':command,'started_at_utc':datetime.now(timezone.utc).isoformat(),'status':'running'}
        records.append(record);receipt.write_text(json.dumps(records,indent=2));print('Starting '+name,flush=True)
        with (RUN/'private'/('campaign-'+name+'.log')).open('x') as log:
            r=subprocess.run(command,cwd=ROOT,stdout=log,stderr=subprocess.STDOUT)
        record.update(exit_code=r.returncode,ended_at_utc=datetime.now(timezone.utc).isoformat(),status='finished')
        summary_file=RUN/'evidence'/name/'summary.json'
        summary=json.loads(summary_file.read_text()) if summary_file.exists() else {}
        record['summary']=summary
        record['normal_gate_passed']=r.returncode==0 and bool(summary.get('requests')) and summary.get('successes')==summary.get('requests')
        if base_name.startswith('steady') or base_name=='sustained-30m':
            record['normal_gate_passed']=record['normal_gate_passed'] and (summary.get('success_e2e_ms',{}).get('p95') or float('inf'))<=10000
        receipt.write_text(json.dumps(records,indent=2));print(json.dumps({'name':name,'exit':r.returncode,'summary':summary}),flush=True)
        if not record['normal_gate_passed'] and base_name!='burst-recovery':
            print('Stopped escalation: normal-load gate failed; evidence retained.',flush=True)
            return 1
    return 0


if __name__=='__main__':raise SystemExit(main())
