"""Analyze numeric performance observations without summing parallel HTTP work as latency."""
import argparse
import json,csv,base64,statistics,math,collections
from pathlib import Path
from jtl import read_rows
categories={'space.local_sources':'space_source_validation','native.batch':'native_batch','acl.java_callback':'local_acl_rpc','source.snapshot':'source_snapshot','source.load':'source_read','retrieval.embedding':'embedding','retrieval.milvus':'milvus','retrieval.bm25':'bm25','retrieval.normalize':'normalize','retrieval.context':'context','reranker.model_load':'reranker_load','reranker.tokenize':'reranker_tokenize','reranker.lock_wait':'reranker_lock','reranker.predict':'reranker_predict','phase.generation':'generation'}
def distribution(values):
 values=sorted(values);return dict(mean=round(statistics.mean(values),3),p50=values[max(0,math.ceil(len(values)*.5)-1)],p95=values[max(0,math.ceil(len(values)*.95)-1)],max=max(values),min=min(values))

def require(condition, message):
    if not condition:
        raise ValueError(message)


def validate_observation(observation):
    require(observation.get('version') == 1 and observation.get('dropped_spans') == 0, 'Missing or truncated observation')
    elapsed = observation['elapsed_ms']
    require(isinstance(elapsed, (int, float)) and math.isfinite(elapsed) and elapsed >= 0, 'Invalid elapsed time')
    spans = observation['spans']
    require(0 < len(spans) <= 2048, 'Invalid span count')
    ids = {s['id'] for s in spans}
    require(len(ids) == len(spans), 'Duplicate span ID')
    by_id = {s['id']: s for s in spans}
    for s in spans:
        require(isinstance(s['name'], str), 'Invalid span name')
        for field in ['start_ms', 'duration_ms']:
            value = s[field]
            require(isinstance(value, (int, float)) and math.isfinite(value) and value >= 0, 'Invalid span time')
        visited = {s['id']}
        parent = s['parent']
        while parent is not None:
            require(parent in by_id and parent not in visited, 'Cyclic or missing span parent')
            visited.add(parent)
            parent = by_id[parent]['parent']
        require(not s.get('failed') or s['name'] == 'native.http', 'Unrecovered internal failure')
    counts = observation['counts']
    require(all(isinstance(v, int) and v >= 0 for v in counts.values()), 'Invalid counters')
    responses = sum(v for k, v in counts.items() if k.startswith('native.http_status.'))
    failed = sum(s['name'] == 'native.http' and s.get('failed', False) for s in spans)
    require(responses + failed == counts.get('native.http_attempts', 0), 'HTTP attempt accounting mismatch')


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runs', nargs='+', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args(argv)
    directories = args.runs
    require(len({d.name for d in directories}) == len(directories), 'Run names must be unique')
    out = args.output
    out.mkdir(parents=True, exist_ok=True)
    all_groups={}
    for directory in directories:
     name=directory.name
     require((directory/'summary.json').exists(), 'Missing run summary')
     summary=json.loads((directory/'summary.json').read_text());records=[]
     require(not summary.get('gate_failures'), 'Failed run cannot be analyzed as successful diagnostic')
     for row in read_rows(directory/'results.jtl'):
      if row['label']!='probe':continue
      obs=json.loads(base64.b64decode(row['perf_observation_b64']));validate_observation(obs);spans=obs['spans'];by_id={s['id']:s for s in spans}
      require(obs['dropped_spans']==0, 'Truncated spans')
      def ancestors(s):
       chain=[];parent=s['parent']
       while parent is not None:
        require(parent in by_id, 'Missing span parent')
        node=by_id[parent];chain.append(node);parent=node['parent']
       return chain
      budget=collections.defaultdict(float);native_boundaries=collections.defaultdict(lambda:dict(wall_ms=0.,http_attempts=0,batches=0));all_names=collections.defaultdict(lambda:dict(wall_sum_ms=0.,calls=0))
      http_events=[]
      for s in spans:
       all_names[s['name']]['wall_sum_ms']+=s['duration_ms'];all_names[s['name']]['calls']+=1
       chain=ancestors(s)
       if s['name'] in categories and not any(a['name'] in categories for a in chain):budget[categories[s['name']]]+=s['duration_ms']
       if s['name']=='native.batch':
        names={a['name'] for a in chain}
        boundary=next((n for n in ['guard.rerank_sources','guard.prepare','guard.capture','phase.pre_transfer','phase.release','phase.sanitize'] if n in names),'other')
        stats=native_boundaries[boundary];stats['wall_ms']+=s['duration_ms'];stats['batches']+=1
        stats['http_attempts']+=sum(c['name']=='native.http' and s['id'] in [a['id'] for a in ancestors(c)] for c in spans)
       if s['name']=='native.http':http_events.extend([(s['start_ms'],1),(s['start_ms']+s['duration_ms'],-1)])
      active=peak=0
      for _,change in sorted(http_events):active+=change;peak=max(peak,active)
      require(sum(budget.values())<=obs['elapsed_ms']+2, 'Overlapping latency budget')
      budget['other_python']=max(0.,obs['elapsed_ms']-sum(budget.values()))
      records.append(dict(request_id=row['perf_request_id'],e2e_ms=float(row['elapsed']),agent_observation_ms=obs['elapsed_ms'],non_generation_agent_ms=obs['elapsed_ms']-budget['generation'],budget_ms={k:round(v,3) for k,v in budget.items()},native_boundaries=native_boundaries,counts=obs['counts'],span_totals=all_names,per_request_peak_native_http=peak,java_timings=obs['java_timings'],span_count=len(spans)))
     require(bool(records) and len(records)==summary['requests']==summary['successes'], 'Incomplete successful samples')
     keys=set().union(*(r['budget_ms'] for r in records));boundaries=set().union(*(r['native_boundaries'] for r in records));names=set().union(*(r['span_totals'] for r in records))
     group=dict(summary=summary,requests=len(records),budget_ms={k:distribution([r['budget_ms'].get(k,0.) for r in records]) for k in sorted(keys)},native_boundaries={k:{f:distribution([r['native_boundaries'].get(k,{}).get(f,0.) for r in records]) for f in ['wall_ms','http_attempts','batches']} for k in sorted(boundaries)},native_http_attempts=distribution([r['counts'].get('native.http_attempts', 0) for r in records]),native_http_work_ms=distribution([r['span_totals'].get('native.http', {}).get('wall_sum_ms', 0.) for r in records]),peak_native_http_per_request=max(r['per_request_peak_native_http'] for r in records),span_count=distribution([r['span_count'] for r in records]),java_timings={k:distribution([r['java_timings'][k] for r in records]) for k in records[0]['java_timings']},non_generation_agent_ms=distribution([r['non_generation_agent_ms'] for r in records]),native_share_of_non_generation=sum(r['budget_ms'].get('native_batch',0) for r in records)/sum(r['non_generation_agent_ms'] for r in records),span_totals={k:{f:distribution([r['span_totals'].get(k,{}).get(f,0.) for r in records]) for f in ['wall_sum_ms','calls']} for k in sorted(names)})
     (directory/'observations.jsonl').write_text('\n'.join(json.dumps(r) for r in records)+'\n',encoding='utf-8');all_groups[name]=group
    (out/'analysis.json').write_text(json.dumps(all_groups,indent=2),encoding='utf-8')
    print(json.dumps({k:{'requests':v['requests'],'native_share':v['native_share_of_non_generation'],'native_http_attempts':v['native_http_attempts'],'budget_means_ms':{b:s['mean'] for b,s in v['budget_ms'].items()}} for k,v in all_groups.items()},indent=2))


if __name__ == "__main__":
    main()
