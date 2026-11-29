import base64
import csv
import json
import sys
from pathlib import Path

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from compute_matrix import summarize


def test_compute_summary_reads_actual_observation_schema_and_separates_unknowns(tmp_path):
    target=tmp_path/'r1-compute-0.5';target.mkdir()
    summary=dict(requests=2,successes=1,known_admission_rejections=0,
        latency_success_only_ms=dict(client_e2e_ms=dict(p95=5000),java_admission_wait_ms=dict(p95=0)),
        enterprise=dict(drain_after_injection_seconds=4))
    (target/'summary.json').write_text(json.dumps(summary),encoding='utf-8')
    observation=dict(spans=[dict(name='reranker.predict',duration_ms=25)],counts={'reranker.device_cuda':1})
    with (target/'results.jtl').open('w',encoding='utf-8',newline='') as stream:
        writer=csv.DictWriter(stream,fieldnames=['label','perf_outcome','perf_observation_b64']);writer.writeheader()
        writer.writerow(dict(label='probe',perf_outcome='success',perf_observation_b64=base64.b64encode(json.dumps(observation).encode()).decode()))
    result=summarize(tmp_path)[0]
    assert result['predict_p95_ms']==25 and result['unknown']==1 and not result['screen_passed']
