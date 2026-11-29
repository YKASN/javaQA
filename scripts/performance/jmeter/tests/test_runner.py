import csv
from pathlib import Path
import pytest
import run as runner
from build_plan import plan


def sample(index=0, outcome="success", success="true"):
    row = {"timeStamp": 1000 + index*100, "elapsed": 4000, "label": "probe", "success": success,
           "perf_outcome": outcome}
    row.update({"perf_"+field: 10 for field in runner.STAGES})
    row["perf_delay_actual_ms"] = 3500
    row["perf_non_simulated_ms"] = 500
    return row


def report(tmp_path, rows, expected=None):
    path = tmp_path/"results.jtl"
    fields = sorted({key for row in rows for key in row})
    with path.open("w", newline="", encoding="utf-8") as stream:
        writer = csv.DictWriter(stream, fieldnames=fields); writer.writeheader(); writer.writerows(rows)
    return runner.analyze(path, "closed", len(rows) if expected is None else expected)


def test_setup_excluded_from_latency_and_count_but_still_a_hard_gate(tmp_path):
    rows = [sample(0), sample(1), {**sample(2), "label":"setup/session", "elapsed":99000}]
    value = report(tmp_path, rows, expected=2)
    assert value["requests"] == value["successes"] == 2
    assert value["elapsed_seconds"] == 4.1
    assert value["client_e2e_all_requests_ms"]["p95"] == 4000
    assert value["gate_failures"] == []
    rows[-1]["success"] = "false"
    assert "setup_or_warmup_failed" in report(tmp_path, rows, 2)["gate_failures"]


def test_empty_context_and_jmeter_failures_are_not_successful_fast_returns(tmp_path):
    value = report(tmp_path, [sample(), sample(1,"no_context","false"),sample(2,"success","false")])
    assert value["successes"] == 1
    assert value["outcomes"] == {"success":1,"no_context":1,"jmeter_error":1}
    assert value["error_rate"] == value["no_context_rate"] == .333333
    assert "failed_or_empty_context_probes" in value["gate_failures"]


def test_missing_stage_data_or_missing_requests_fail_instead_of_passing(tmp_path):
    row = sample();row.pop("perf_delay_actual_ms")
    assert "incomplete_stage_metrics" in report(tmp_path,[row])["gate_failures"]
    assert "measured_count_mismatch" in report(tmp_path,[sample()],expected=2)["gate_failures"]
    assert "no_measured_probes" in report(tmp_path,[{**sample(),"label":"setup/chat"}],expected=1)["gate_failures"]


def test_nearest_rank_and_generated_plans_are_stable():
    assert runner.percentiles([1,10]) == {"p50":1,"p95":10,"p99":10}
    assert runner.percentiles([])["p95"] is None
    for model in ("closed","arrival"):
        assert (Path(runner.HERE)/(model+".jmx")).read_bytes() == plan(model)
    assert b"pause(" in plan("arrival")  # Drain is mandatory so waiting model calls can complete.


def test_context_track_keeps_its_own_stage_and_requires_complete_measurements(tmp_path):
    path=tmp_path/'context.jtl'
    rows=[dict(timeStamp=1000,elapsed=20,label='probe',success='true',perf_outcome='success',perf_context_load_ms=12)]
    with path.open('w',newline='',encoding='utf-8') as stream:
        writer=csv.DictWriter(stream,fieldnames=rows[0]);writer.writeheader();writer.writerows(rows)
    result=runner.analyze(path,'closed',1,'context-read')
    assert result['gate_failures']==[]
    assert result['profile']=='java-chat-context-v2'
    assert result['latency_success_only_ms']['context_load_ms']['p95']==12
    assert 'python_compute_ms' not in result['latency_success_only_ms']
    from build_plan import enterprise_plan
    for mode in ('closed','arrival','burst'):
        assert (runner.HERE/f'enterprise-{mode}-context-read.jmx').read_bytes()==enterprise_plan(mode,'context-read')


def test_java_business_timing_is_distinct_and_mixed_contracts_are_rejected(tmp_path):
    row=sample();row['perf_timing_contract']='java-business-v2';row.pop('perf_agent_total_ms')
    value=report(tmp_path,[row]);assert value['gate_failures']==[]
    assert 'agent_total_ms' not in value['latency_success_only_ms']
    assert 'python_compute_ms' in value['latency_success_only_ms']
    assert 'mixed_timing_contracts' in report(tmp_path,[row,sample(1)])['gate_failures']


def test_properties_cannot_inject_extra_lines(tmp_path):
    path=tmp_path/"private.properties"
    runner.write_properties(path,{"test":"path\\name\nsecond=value\r"})
    assert path.read_text().count("\n") == 1
    assert "\\nsecond=value\\r" in path.read_text()


def test_baseline_gate_detects_overhead_regression_even_if_total_latency_passes():
    old={"client_e2e_all_requests_ms":{"p95":4000},"latency_success_only_ms":{"non_simulated_ms":{"p95":500}}}
    current={"client_e2e_all_requests_ms":{"p95":4100},"latency_success_only_ms":{"non_simulated_ms":{"p95":600}}}
    comparison,failures=runner.compare_performance(current,old,10)
    assert failures==["overhead_p95_regression"]
    assert comparison["overhead_p95"]=={"baseline_ms":500,"current_ms":600}
    old["client_e2e_all_requests_ms"]["p95"]=float("nan")
    with pytest.raises(ValueError,match="finite"):runner.compare_performance(current,old,10)
