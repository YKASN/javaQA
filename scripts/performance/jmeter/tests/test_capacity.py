import importlib.util
from pathlib import Path

spec = importlib.util.spec_from_file_location('capacity', Path(__file__).resolve().parents[2]/'capacity.py')
capacity = importlib.util.module_from_spec(spec)
spec.loader.exec_module(capacity)


def fixture():
    summary = dict(requests=2, gate_failures=[], enterprise=dict(clock_epoch_ms=1000000, drain_after_injection_seconds=5))
    rows = [dict(success='true', perf_outcome='success', elapsed='5000', perf_java_admission_wait_ms='10')]*2
    observations = [dict(epoch=1000+i, admission=dict(queued=0)) for i in range(0, 180, 2)]
    final = dict(admission=dict(active=0, queued=0))
    return summary, rows, observations, final, 180


def test_capacity_requires_success_wait_backlog_and_drain():
    args = fixture()
    assert capacity.assess(*args)['passed']
    args[0]['requests'] = 3
    assert 'capacity_requires_all_success' in capacity.assess(*args)['gate_failures']


def test_capacity_does_not_hide_queue_or_late_growth_behind_success():
    args = fixture()
    args[1][0]['perf_java_admission_wait_ms'] = '2001'
    assert not capacity.assess(*args)['passed']
    args = fixture()
    for obs in args[2]:
        if obs['epoch'] >= 1120: obs['admission']['queued'] = 2
    assert 'capacity_backlog_growing' in capacity.assess(*args)['gate_failures']


def test_missing_observation_or_unfinished_work_cannot_pass():
    args = fixture()
    args[2].clear()
    args[3]['admission']['active'] = 1
    args[0]['enterprise']['drain_after_injection_seconds'] = 11
    gates = capacity.assess(*args)['gate_failures']
    assert 'capacity_backlog_observation_incomplete' in gates
    assert 'capacity_budget_not_drained' in gates
    assert 'capacity_drain_above_10s_or_missing' in gates
