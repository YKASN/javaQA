"""Frozen V3-A short-term capacity protocol; no business/runtime changes."""
import math

RATES = (.25, .5, .75, 1.0)


def assess(summary, rows, observations, final, duration):
    """Keep success latency, queue wait, sampled backlog and drain separate."""
    failures = list(summary.get('gate_failures', []))
    successful = [r for r in rows if r.get('success') == 'true' and r.get('perf_outcome') == 'success']
    def p95(values):
        values = sorted(values)
        return values[math.ceil(.95*len(values))-1] if values else None
    latency = p95([float(r['elapsed']) for r in successful])
    waits = [float(r['perf_java_admission_wait_ms']) for r in successful if r.get('perf_java_admission_wait_ms')]
    queue_p95 = p95(waits)
    enterprise = summary.get('enterprise', {})
    origin = enterprise.get('clock_epoch_ms', 0)/1000
    def window(start, end):
        return [r['admission']['queued'] for r in observations
                if origin+start <= r.get('epoch', 0) < origin+end
                and 'admission' in r and not r.get('observation_failed')]
    early, late = window(60, 120), window(duration-60, duration)
    early_mean = sum(early)/len(early) if early else None
    late_mean = sum(late)/len(late) if late else None
    drain = enterprise.get('drain_after_injection_seconds')
    if summary.get('requests', 0) == 0 or len(successful) != summary.get('requests'): failures.append('capacity_requires_all_success')
    if latency is None or latency > 15000: failures.append('capacity_success_p95_above_15s')
    if len(waits) != len(successful) or queue_p95 is None or queue_p95 > 2000: failures.append('capacity_queue_p95_above_2s_or_missing')
    # Two-second sampling: require >=80% coverage in BOTH 60-second windows.
    if len(early) < 24 or len(late) < 24: failures.append('capacity_backlog_observation_incomplete')
    elif late_mean > early_mean+1: failures.append('capacity_backlog_growing')
    if drain is None or drain > 10: failures.append('capacity_drain_above_10s_or_missing')
    if final.get('admission', {}).get('active', -1) != 0 or final.get('admission', {}).get('queued', -1) != 0: failures.append('capacity_budget_not_drained')
    return dict(passed=not failures, gate_failures=sorted(set(failures)), success_p95_ms=latency,
                admission_wait_p95_ms=queue_p95, early_queued_mean=early_mean, late_queued_mean=late_mean,
                backlog_samples=[len(early), len(late)], drain_seconds=drain,
                scope='Short-term single-machine capacity only; sampled queue, not a long-term SLO')
