"""Append CPU/GPU confirmations after a retained JTL-parser interruption."""
import argparse,csv,hashlib,json,subprocess,sys
from pathlib import Path
from compute_matrix import ROOT,summarize
sys.path.insert(0,str(ROOT/'scripts/performance/jmeter'))
from run import source_identity


def main():
 p=argparse.ArgumentParser(description=__doc__)
 for name in ['parent','existing-runtime','queries','private-root','output']:p.add_argument('--'+name,type=Path,required=True)
 a=p.parse_args();out=a.output.resolve();out.mkdir(parents=True,exist_ok=False);private=a.private_root.resolve();private.mkdir(parents=True,exist_ok=False)
 selection=json.loads((a.parent/'selection.json').read_text());selection['common_rate']=.5
 source=source_identity();results=[]
 protocol=dict(source=source,parent=str(a.parent),selection=selection,reason='Retained 128 KiB CSV parsing interruption; recovered CPU .75 RPS wait P95 4262.211ms fails 2s criterion, so new matched rate .5 RPS.',application_changes=False,parser_field_limit_bytes=4*1024*1024,questions_sha256=hashlib.sha256(a.queries.read_bytes()).hexdigest(),confirm_seconds=180,order=['cpu','gpu','gpu','cpu','cpu','gpu'],higher_gpu_rate=1.0,higher_gpu_rounds=3,higher_gpu_fallback_rate=.75,higher_gpu_fallback_rule='Only if any 1 RPS confirmation fails; retain all three higher-rate failures before lower-rate confirmation.',burst_curve='enterprise-single-surge-v2.json',recovery_rate=1,recovery_seconds=35)
 (out/'protocol.json').write_text(json.dumps(protocol,indent=2),encoding='utf-8');(out/'selection.json').write_text(json.dumps(selection,indent=2),encoding='utf-8')
 def execute(key,phase,name,rate=None):
  assert source_identity()['source_sha256']==source['source_sha256'],'Source changed during confirmation'
  config=selection[key];target=out/name;runtime=private/name
  command=[sys.executable,str(ROOT/'scripts/performance/real_kb.py'),'--existing-runtime',str(a.existing_runtime),'--private-runtime',str(runtime),'--output',str(target),'--employees','30','--admission','on','--rounds','1','--workload','compute-'+phase,'--rerank-device',config['device'],'--rerank-dtype',config['dtype'],'--rerank-batch',str(config['batch']),'--rerank-concurrency',str(config['concurrency']),'--rerank-threads',str(config['threads']),'--queries-file',str(a.queries)]
  if rate is not None:command+=['--compute-rate',str(rate)]
  print('START',name,flush=True)
  with (out/(name+'.log')).open('x',encoding='utf-8') as log:status=subprocess.run(command,cwd=ROOT,stdout=log,stderr=subprocess.STDOUT,timeout=1100)
  if not (target/'completion.json').exists():raise RuntimeError('Incomplete cohort '+name+'; retain evidence')
  runs=summarize(target);assert runs and all(x['unknown']==0 for x in runs),'Unknown failure stops matrix'
  with (target/'gpu-resources.csv').open(encoding='utf-8') as stream:samples=list(csv.DictReader(stream))
  temps=[float(x['temperature.gpu']) for x in samples if x['temperature.gpu'].strip().replace('.','',1).isdigit()]
  assert temps and max(temps)<90,'Thermal gate failed'
  entry=dict(name=name,phase=phase,config=config,returncode=status.returncode,runs=runs)
  if phase=='confirm':entry['confirmations']=json.loads((target/'compute-confirmation.json').read_text())
  results.append(entry);(out/'results.json').write_text(json.dumps(results,indent=2),encoding='utf-8')
  print('DONE',name,json.dumps([{k:x[k] for k in ['requests','successes','success_p95_ms','predict_p95_ms','wait_p95_ms']} for x in runs]),flush=True)
  return entry
 for index,key in enumerate(['cpu','gpu','gpu','cpu','cpu','gpu'],1):execute(key,'confirm',f'confirm-{index}-{key}',selection['common_rate'])
 higher=[execute('gpu','confirm',f'gpu-observed-rate-confirm-{index}',1.0) for index in range(1,4)]
 if not all(x['passed'] for entry in higher for x in entry['confirmations']):
  for index in range(1,4):execute('gpu','confirm',f'gpu-fallback-rate-confirm-{index}',.75)
 for index,key in enumerate(['cpu','gpu','gpu','cpu','cpu','gpu'],1):execute(key,'burst',f'burst-{index}-{key}')
 (out/'completion.json').write_text(json.dumps(dict(status='completed',cohorts=len(results),scope='Analyze evidence before adoption')),encoding='utf-8');print('COMPLETED',flush=True)


if __name__=='__main__':main()
