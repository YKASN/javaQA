"""Sequential fresh-process CUDA precision/batch probes with frozen numeric gates."""
import argparse
import json
import math
from pathlib import Path
import subprocess
import sys

ROOT=Path(__file__).resolve().parents[2]


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runtime',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args();out=args.output;out.mkdir(parents=True,exist_ok=True)
    variants=[('cpu-fp32-b8','cpu','fp32',8)]+[(f'gpu-{dtype}-b{batch}','cuda:0',dtype,batch) for dtype in ['fp32','fp16'] for batch in [8,16,20]]
    results=[]
    for name,device,dtype,batch in variants:
        target=out/name
        if not (target/'probe.json').exists():
            command=[sys.executable,str(ROOT/'scripts/performance/gpu_probe.py'),'--runtime',str(args.runtime),'--output',str(target),
                '--device',device,'--dtype',dtype,'--batch',str(batch),'--threads','8']
            with (out/(name+'.log')).open('x',encoding='utf-8') as log:
                subprocess.run(command,cwd=ROOT,stdout=log,stderr=subprocess.STDOUT,check=True,timeout=600)
        value=json.loads((target/'probe.json').read_text(encoding='utf-8'));assert value['status']=='passed'
        if not results:gold=value
        assert value['input']['sha256']==gold['input']['sha256']
        error=max(abs(a-b) for x,y in zip(gold['scores'],value['scores']) for a,b in zip(x,y))
        overlap=sum(len(set(a)&set(b))/5 for a,b in zip(gold['top5'],value['top5']))/len(gold['top5'])
        reordered=[i for i,(a,b) in enumerate(zip(gold['top5'],value['top5'])) if a!=b]
        p95=sorted(value['predict_ms'])[math.ceil(.95*len(value['predict_ms']))-1]
        result=dict(name=name,max_abs_error=error,mean_top5_overlap=overlap,reordered_groups=reordered,
            p95_predict_ms=p95,numeric_passed=error <= (.05 if dtype=='fp16' else .001) and overlap>=.98)
        results.append(result);print(json.dumps(result),flush=True)
    with (out/'matrix.json').open('x',encoding='utf-8') as stream:json.dump(results,stream,indent=2)


if __name__=='__main__':main()
