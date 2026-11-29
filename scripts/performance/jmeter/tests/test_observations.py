import base64
import csv
import json
import pytest
import observations


def trace():
    spans = [
        (0, None, 'phase.tool', 0, 10),
        (1, 0, 'native.batch', 1, 6),
        (2, 1, 'native.http', 1.5, 5),
        (3, 1, 'native.http', 2, 4),
        (4, 0, 'reranker.predict', 7, 2),
        (5, None, 'phase.generation', 10, 3),
    ]
    return dict(version=1, elapsed_ms=13, dropped_spans=0,
                spans=[dict(id=i, parent=p, name=n, start_ms=s, duration_ms=d, failed=False)
                       for i, p, n, s, d in spans],
                counts={'native.http_attempts': 2, 'native.http_status.200': 2},
                java_timings={'java_python_rpc_ms': 14})


def test_parallel_http_work_is_not_counted_as_wall_latency(tmp_path):
    run = tmp_path/'run'; run.mkdir()
    (run/'summary.json').write_text(json.dumps(dict(requests=1, successes=1, gate_failures=[])))
    with (run/'results.jtl').open('w', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=['label', 'elapsed', 'perf_request_id', 'perf_observation_b64'])
        writer.writeheader()
        writer.writerow(dict(label='probe', elapsed=15, perf_request_id='trace-1',
                             perf_observation_b64=base64.b64encode(json.dumps(trace()).encode()).decode()))
    output = tmp_path/'derived'
    observations.main(['--runs', str(run), '--output', str(output)])
    result = json.loads((output/'analysis.json').read_text())['run']
    assert result['budget_ms']['native_batch']['mean'] == 6
    assert result['native_http_work_ms']['mean'] == 9
    assert result['native_share_of_non_generation'] == .6
    assert result['peak_native_http_per_request'] == 2


def test_cycles_and_nonfinite_times_fail_instead_of_hanging_or_passing():
    value = trace(); value['spans'][0]['parent'] = 1
    with pytest.raises(ValueError, match='Cyclic'):
        observations.validate_observation(value)
    value = trace(); value['spans'][0]['duration_ms'] = float('nan')
    with pytest.raises(ValueError, match='Invalid span time'):
        observations.validate_observation(value)


def test_recovered_attempts_are_accounted_for_but_unrecovered_boundaries_fail():
    value = trace(); value['spans'][2]['failed'] = True
    value['counts']['native.http_status.200'] = 1
    observations.validate_observation(value)
    value['spans'][1]['failed'] = True
    with pytest.raises(ValueError, match='Unrecovered'):
        observations.validate_observation(value)
    value = trace(); value['counts']['native.http_attempts'] = 3
    with pytest.raises(ValueError, match='accounting'):
        observations.validate_observation(value)
