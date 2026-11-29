"""Summarize numeric context diagnostics from completed JMeter runs; never sum P95s."""
from pathlib import Path
import argparse, base64, csv, json, math, statistics, re
from datetime import datetime


def quantiles(values):
    values=sorted(values)
    return {f'p{p}':round(values[max(0,math.ceil(len(values)*p/100)-1)],3) for p in [50,95,99]}


def analyze(directory):
    result={}
    for name in ['r1-sql','r1-redis']:
        with (directory/name/'results.jtl').open(encoding='utf-8-sig',newline='') as source:raw=list(csv.DictReader(source))
        clock=float(next(x for x in raw if x['label']=='load/clock')['timeStamp'])
        rows=[x for x in raw if x['label']=='probe']
        if not rows or any(x['success']!='true' or x.get('perf_outcome')!='success' for x in rows):raise ValueError('Only completed successful diagnostic cohorts may be attributed')
        data=[(r,json.loads(base64.b64decode(r['perf_observation_b64'],validate=True))) for r in rows]
        fields=sorted(set().union(*(x['timings_ms'] for _,x in data)))
        timings={k:{'mean':round(statistics.mean(x['timings_ms'].get(k,0) for _,x in data),3),**quantiles([x['timings_ms'].get(k,0) for _,x in data])} for k in fields}
        if name=='r1-redis':timings['redis_network_sum']={'mean':round(statistics.mean(sum(x['timings_ms'].get(k,0) for k in ['redis_fetch','redis_touch','redis_track','redis_maintenance']) for _,x in data),3)}
        minute=[]
        for n in range(3):
            bucket=[(r,x) for r,x in data if n*60000<=float(r['timeStamp'])-clock<(n+1)*60000]
            minute.append({'minute':n+1,'count':len(bucket),'context':quantiles([float(r['perf_context_load_ms']) for r,_ in bucket]),'timing_means':{k:round(statistics.mean(x['timings_ms'].get(k,0) for _,x in bucket),3) for k in fields},'gc_time_ms_delta':max(x['jvm']['gc_time_ms'] for _,x in bucket)-min(x['jvm']['gc_time_ms'] for _,x in bucket)})
        jvm={'gc_time_ms_delta':max(x['jvm']['gc_time_ms'] for _,x in data)-min(x['jvm']['gc_time_ms'] for _,x in data),'process_cpu_seconds_delta':(max(x['jvm']['process_cpu_ns'] for _,x in data)-min(x['jvm']['process_cpu_ns'] for _,x in data))/1e9,'sampled_heap_peak_bytes':max(x['jvm']['heap_used_bytes'] for _,x in data)}
        start=min(float(r['timeStamp']) for r in rows);end=max(float(r['timeStamp'])+float(r['elapsed']) for r in rows);pauses=[]
        for line in (directory/(name+'-gc.log')).read_text(encoding='utf-8').splitlines():
            m=re.search(r'^\[([^]]+)\].*\[gc\s*\].*Pause.*? ([0-9.]+)ms$',line)
            if m:
                at=datetime.fromisoformat(m[1]).timestamp()*1000
                if start<=at<=end:pauses.append(float(m[2]))
        result[name]={'n':len(data),'timings':timings,'minute':minute,'jvm':jvm,'gc_logged_stw':{'count':len(pauses),'total_ms':round(sum(pauses),3),'max_ms':max(pauses,default=0)},'scope':'nested inclusive timings; means per request; no percentile addition; CPU is this Java process only'}
    return result


def main():
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--input',type=Path,required=True);parser.add_argument('--output',type=Path,required=True);args=parser.parse_args()
    result=analyze(args.input)
    with args.output.open('x',encoding='utf-8') as target:json.dump(result,target,indent=2);target.write('\n')

if __name__=='__main__':main()
