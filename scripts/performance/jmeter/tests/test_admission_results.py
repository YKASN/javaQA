import csv
from pathlib import Path
import run


def make(tmp_path,rows,allow):
    fields=sorted({k for r in rows for k in r})
    path=tmp_path/'results.jtl'
    with path.open('w',newline='') as stream:
        w=csv.DictWriter(stream,fieldnames=fields);w.writeheader();w.writerows(rows)
    return run.analyze(path,'arrival',None,'retrieval',allow)


def success():
    return dict(timeStamp=1000,elapsed=5000,label='probe',success='true',perf_outcome='success',responseCode='200',**{'perf_'+name:10 for name in run.STAGES})


def rejection(code='model_capacity_full',status='429'):
    return dict(timeStamp=1100,elapsed=2,label='probe',success='false',perf_outcome='overload_rejected',perf_error_code=code,responseCode=status)


def test_explicit_rejection_mode_preserves_rejections_and_success_latency(tmp_path):
    r=make(tmp_path,[success(),rejection()],True)
    assert r['gate_failures']==[]
    assert r['requests']==2 and r['successes']==1 and r['known_admission_rejections']==1
    assert r['error_rate']==.5 and r['unexpected_failure_rate']==0
    assert r['latency_success_only_ms']['client_e2e_ms']['p95']==5000
    assert r['latency_admission_rejected_ms']['p95']==2
    assert 'failed_or_empty_context_probes' in make(tmp_path,[success(),rejection()],False)['gate_failures']


def test_unknown_429_503_and_empty_context_cannot_be_excused(tmp_path):
    for row in [rejection('python_request_rejected'),rejection(status='503'),{**rejection(),'perf_outcome':'no_context'}]:
        r=make(tmp_path,[success(),row],True)
        assert r['known_admission_rejections']==0 and r['unexpected_failure_rate']==.5
        assert 'failed_or_empty_context_probes' in r['gate_failures']


def test_all_rejected_is_explicitly_not_successful_goodput(tmp_path):
    r=make(tmp_path,[rejection()],True)
    assert r['successes']==0 and r['successful_rps']==0
    assert r['latency_success_only_ms']['client_e2e_ms']['p95'] is None
    assert r['latency_admission_rejected_ms']['p95']==2
    assert 'no_completed_answers' in r['gate_failures']


def test_known_tool_capacity_429_is_still_failed_sample_and_not_goodput(tmp_path):
    r=make(tmp_path,[success(),rejection('tool_capacity_exhausted')],True)
    assert r['successes']==1 and r['known_admission_rejections']==1
    assert r['admission_rejection_rate']==.5 and r['error_rate']==.5
    assert r['unexpected_failure_rate']==0
    r=make(tmp_path,[success(),rejection('tool_capacity_exhausted',status='503')],True)
    assert r['known_admission_rejections']==0 and r['unexpected_failure_rate']==.5


def test_embedding_capacity_is_known_only_as_429_and_never_goodput(tmp_path):
    r=make(tmp_path,[success(),rejection('embedding_capacity_exhausted')],True)
    assert r['successes']==1 and r['known_admission_rejections']==1 and r['error_rate']==.5
    r=make(tmp_path,[success(),rejection('embedding_capacity_exhausted',status='503')],True)
    assert r['known_admission_rejections']==0 and r['unexpected_failure_rate']==.5
