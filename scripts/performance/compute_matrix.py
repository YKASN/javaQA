"""Frozen sequential single-machine JMeter screens and matched confirmations."""
import argparse
import base64
import csv
import hashlib
import json
import math
from pathlib import Path
import subprocess
import sys

ROOT=Path(__file__).resolve().parents[2]
sys.path.insert(0,str(ROOT/'scripts/performance/jmeter'))
from run import source_identity
from jtl import read_rows


def p95(values):
    return sorted(values)[math.ceil(.95*len(values))-1] if values else None


def summarize(folder):
    records=[]
    for target in sorted(folder.glob('r*-*')):
        if not target.is_dir() or not (target/'summary.json').exists():continue
        summary=json.loads((target/'summary.json').read_text(encoding='utf-8'))
        rows=read_rows(target/'results.jtl')
        spans={};counts={}
        for row in rows:
            if row.get('label')!='probe' or row.get('perf_outcome')!='success':continue
            value=json.loads(base64.b64decode(row['perf_observation_b64']))
            for span in value['spans']:spans.setdefault(span['name'],[]).append(span['duration_ms'])
            for key,number in value['counts'].items():counts[key]=counts.get(key,0)+number
        rate=float(target.name.split('compute-')[-1]) if 'compute-' in target.name else None
        record=dict(name=target.name,rate=rate,requests=summary['requests'],successes=summary['successes'],
            unknown=summary['requests']-summary['successes']-summary['known_admission_rejections'],
            success_p95_ms=summary['latency_success_only_ms']['client_e2e_ms']['p95'],
            wait_p95_ms=summary['latency_success_only_ms']['java_admission_wait_ms']['p95'],
            drain_seconds=summary['enterprise']['drain_after_injection_seconds'],
            predict_p95_ms=p95(spans.get('reranker.predict',[])),span_p95_ms={k:p95(v) for k,v in spans.items()},counts=counts)
        record['screen_passed']=(record['requests']>0 and record['successes']==record['requests']
            and record['success_p95_ms']<=15000 and record['wait_p95_ms']<=2000 and record['drain_seconds']<=10)
        records.append(record)
    return records


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--existing-runtime',type=Path,required=True)
    parser.add_argument('--queries',type=Path,required=True)
    parser.add_argument('--private-root',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args();out=args.output.resolve();out.mkdir(parents=True,exist_ok=False)
    private=args.private_root.resolve();private.mkdir(parents=True,exist_ok=False)
    source=source_identity()
    configs=[dict(name=f'cpu-c{concurrency}-t{threads}-b8',device='cpu',dtype='fp32',batch=8,concurrency=concurrency,threads=threads)
        for concurrency in [1,2] for threads in [4,8,12,24]]
    protocol=dict(source=source,configs=configs,questions_sha256=hashlib.sha256(args.queries.read_bytes()).hexdigest(),
        gpu_screens=dict(variants=[['fp32',8],['fp16',8],['fp16',20]],concurrency=1,threads_rule='same as selected CPU configuration'),
        screens=dict(rates=[.5,.75,1,1.5,2],seconds=60,rounds=1,early_stop=True),
        confirms=dict(seconds=180,order=['cpu','gpu','gpu','cpu','cpu','gpu'],rounds_per_config=3),
        bursts=dict(order=['cpu','gpu','gpu','cpu','cpu','gpu'],rounds_per_config=3,curve='enterprise-single-surge-v2.json',recovery_seconds=35),
        no_redis=True,embedding='cpu',generation='independent 3-4s simulator',single_machine=True)
    (out/'protocol.json').write_text(json.dumps(protocol,indent=2),encoding='utf-8')
    all_results=[]
    def execute(config,phase,name,rate=None,validate=False):
        assert source_identity()['source_sha256']==source['source_sha256'],'Source changed during frozen matrix'
        target=out/name;runtime=private/name
        command=[sys.executable,str(ROOT/'scripts/performance/real_kb.py'),'--existing-runtime',str(args.existing_runtime),
            '--private-runtime',str(runtime),'--output',str(target),'--employees','30','--admission','on','--rounds','1',
            '--workload','compute-'+phase,'--rerank-device',config['device'],'--rerank-dtype',config['dtype'],
            '--rerank-batch',str(config['batch']),'--rerank-concurrency',str(config['concurrency']),
            '--rerank-threads',str(config['threads']),'--queries-file',str(args.queries)]
        if rate is not None:command+=['--compute-rate',str(rate)]
        if validate:command+=['--validate-questions']
        print('START',name,flush=True)
        with (out/(name+'.log')).open('x',encoding='utf-8') as log:
            result=subprocess.run(command,cwd=ROOT,stdout=log,stderr=subprocess.STDOUT,timeout=1600 if validate else 1100)
        if not (target/'completion.json').exists():raise RuntimeError('Incomplete cohort '+name+'; retain and inspect its evidence')
        records=summarize(target);assert records and all(r['unknown']==0 for r in records),'Unknown failures stop matrix'
        if (target/'gpu-resources.csv').exists():
            with (target/'gpu-resources.csv').open(encoding='utf-8') as stream:samples=list(csv.DictReader(stream))
            temperatures=[float(r['temperature.gpu']) for r in samples if r['temperature.gpu'].strip().replace('.','',1).isdigit()]
            assert temperatures and max(temperatures)<90,'GPU thermal/sampling gate failed'
        entry=dict(name=name,phase=phase,config=config,returncode=result.returncode,runs=records)
        if phase=='confirm':entry['confirmations']=json.loads((target/'compute-confirmation.json').read_text(encoding='utf-8'))
        all_results.append(entry);(out/'results.json').write_text(json.dumps(all_results,indent=2),encoding='utf-8')
        print('DONE',name,json.dumps([{k:r[k] for k in ['rate','requests','successes','success_p95_ms','predict_p95_ms','screen_passed']} for r in records]),flush=True)
        return entry
    # CPU order avoids treating concurrency and threads as independent, untested conclusions.
    for index,config in enumerate(configs):execute(config,'screen','screen-'+config['name'],validate=index==0)
    def pick(entries):
        eligible=[]
        for entry in entries:
            passed=[r for r in entry['runs'] if r['screen_passed']]
            if passed:
                highest=max(passed,key=lambda r:r['rate'])
                eligible.append((highest['rate'],-highest['predict_p95_ms'],entry['config']))
        if not eligible:raise RuntimeError('No configuration passed exploration; retain screens without an adoption claim')
        return max(eligible,key=lambda item:item[:2])
    cpu=pick([r for r in all_results if r['config']['device']=='cpu'])
    gpu_configs=[dict(name=f'gpu-{dtype}-b{batch}',device='cuda:0',dtype=dtype,batch=batch,concurrency=1,threads=cpu[2]['threads'])
        for dtype,batch in [('fp32',8),('fp16',8),('fp16',20)]]
    (out/'gpu-configurations.json').write_text(json.dumps(gpu_configs,indent=2),encoding='utf-8')
    for config in gpu_configs:execute(config,'screen','screen-'+config['name'])
    gpu=pick([r for r in all_results if r['config']['device'].startswith('cuda')])
    common=min(cpu[0],gpu[0]);chosen=dict(cpu=cpu[2],gpu=gpu[2],common_rate=common,cpu_screen_rate=cpu[0],gpu_screen_rate=gpu[0])
    (out/'selection.json').write_text(json.dumps(chosen,indent=2),encoding='utf-8');print('SELECTED',json.dumps(chosen),flush=True)
    pair={'cpu':cpu[2],'gpu':gpu[2]}
    numeric={}
    for key,config in pair.items():
        target=out/('selected-numeric-'+key)
        with (out/('selected-numeric-'+key+'.log')).open('x',encoding='utf-8') as log:
            subprocess.run([sys.executable,str(ROOT/'scripts/performance/gpu_probe.py'),'--runtime',str(args.existing_runtime),'--output',str(target),
                '--device',config['device'],'--dtype',config['dtype'],'--batch',str(config['batch']),'--threads',str(config['threads'])],
                cwd=ROOT,stdout=log,stderr=subprocess.STDOUT,check=True,timeout=600)
        numeric[key]=json.loads((target/'probe.json').read_text(encoding='utf-8'))
    error=max(abs(a-b) for x,y in zip(numeric['cpu']['scores'],numeric['gpu']['scores']) for a,b in zip(x,y))
    overlap=sum(len(set(a)&set(b))/5 for a,b in zip(numeric['cpu']['top5'],numeric['gpu']['top5']))/len(numeric['cpu']['top5'])
    numeric_gate=dict(max_abs_error=error,mean_top5_overlap=overlap,passed=error<=(.05 if gpu[2]['dtype']=='fp16' else .001) and overlap>=.98)
    (out/'selected-numeric-gate.json').write_text(json.dumps(numeric_gate,indent=2),encoding='utf-8');assert numeric_gate['passed']
    for index,key in enumerate(['cpu','gpu','gpu','cpu','cpu','gpu'],1):execute(pair[key],'confirm',f'confirm-{index}-{key}',rate=common)
    # Additional GPU observed-rate confirmation is a lower bound, never an unmeasured maximum.
    if gpu[0]>common:
        for index in range(1,4):execute(pair['gpu'],'confirm',f'gpu-observed-rate-confirm-{index}',rate=gpu[0])
    for index,key in enumerate(['cpu','gpu','gpu','cpu','cpu','gpu'],1):execute(pair[key],'burst',f'burst-{index}-{key}')
    status=dict(status='completed',cohorts=len(all_results),scope='Independent versioned JMeter evidence; analyze before default adoption')
    (out/'completion.json').write_text(json.dumps(status,indent=2),encoding='utf-8');print(json.dumps(status),flush=True)


if __name__=='__main__':main()
