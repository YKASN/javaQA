"""Independent-user preflight and time-line accounting; never archive credentials."""
import csv
import hashlib
import json
import math
import re
from collections import Counter

import requests
from jtl import read_rows


def identities(path, base_url):
    value = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(value, list) or not 2 <= len(value) <= 200:
        raise ValueError("Identity file must contain 2..200 independent employees")
    seen = {key: set() for key in ("user_id", "session", "chat_id")}
    for index, row in enumerate(value):
        if not isinstance(row, dict):
            raise ValueError("Invalid identity entry")
        for key in ("user_id", "session", "csrf", "chat_id"):
            field = row.get(key)
            if not isinstance(field, str) or not field or len(field) > 512 or any(c in field for c in "\r\n;/?#"):
                raise ValueError("Invalid identity field: " + key)
            if key in {"session", "csrf"} and not re.fullmatch(r"[A-Za-z0-9._~%+=:-]{1,512}",field):
                raise ValueError("Invalid cookie syntax at slot " + str(index))
            if key in seen:
                if field in seen[key]:
                    raise ValueError("Duplicate independent identity field: " + key)
                seen[key].add(field)
        expected = row.get("expected_top_k_sha256")
        if expected is not None and (not isinstance(expected, str) or not re.fullmatch("[a-f0-9]{64}", expected)):
            raise ValueError("Invalid expected TopK fingerprint")
        expected_context = row.get("expected_context_sha256")
        if expected_context is not None and (not isinstance(expected_context,str) or not re.fullmatch("[a-f0-9]{64}",expected_context)):
            raise ValueError("Invalid expected context fingerprint")
        # Do not follow redirects or allow a supplied identity file to choose destinations.
        with requests.Session() as client:
            client.trust_env = False
            client.cookies.update({"JAVAQA_SESSION": row["session"], "csrf-token": row["csrf"]})
            response = client.get(base_url + "/api/session", timeout=5, allow_redirects=False)
            if response.status_code != 200 or response.json().get("user", {}).get("id") != row["user_id"]:
                raise ValueError("Identity preflight failed at slot " + str(index))
            response = client.get(base_url + "/api/chats/" + row["chat_id"], timeout=5, allow_redirects=False)
            chat = response.json() if response.status_code == 200 else {}
            if chat.get("id") != row["chat_id"] or chat.get("isOwner") is not True or chat.get("visibility") != "private":
                raise ValueError("Private owned chat preflight failed at slot " + str(index))
    # Hash only the public topology, not cookies/session secrets (which also rotate).
    topology=[{"user_id": r["user_id"], "slot": i, "expected_top_k_sha256": r.get("expected_top_k_sha256")} for i, r in enumerate(value)]
    for item,row in zip(topology,value):
        if row.get('expected_context_sha256') is not None:item['expected_context_sha256']=row['expected_context_sha256']
    fingerprint = hashlib.sha256(json.dumps(topology,sort_keys=True).encode()).hexdigest()
    return value, fingerprint


def stages_from_file(path):
    stages = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(stages, list) or not 1 <= len(stages) <= 12:
        raise ValueError("Stages must contain 1..12 entries")
    names = set()
    for row in stages:
        if not isinstance(row, dict) or set(row) != {"name", "rate", "seconds"}:
            raise ValueError("Stage requires only name/rate/seconds")
        if not isinstance(row["name"], str) or not re.fullmatch(r"[a-z][a-z0-9_-]{0,31}", row["name"]) or row["name"] in names:
            raise ValueError("Stage names must be unique safe labels")
        names.add(row["name"])
        if isinstance(row["rate"], bool) or not isinstance(row["rate"], (float, int)) or not math.isfinite(row["rate"]) or not .01 <= row["rate"] <= 200:
            raise ValueError("Invalid bounded stage rate")
        if type(row["seconds"]) is not int or not 1 <= row["seconds"] <= 3600:
            raise ValueError("Invalid bounded stage duration")
    if sum(r["seconds"] for r in stages) > 3600 or sum(r["rate"] * r["seconds"] for r in stages) > 100000:
        raise ValueError("Stage workload exceeds bounds")
    return stages


def schedule(stages, drain):
    return " ".join(f"rate({r['rate']}/sec) random_arrivals({r['seconds']} sec) rate({r['rate']}/sec)" for r in stages) + f" pause({drain} sec)"


def expected_assignments(total, employees, pattern):
    if pattern == 'balanced':return [total//employees+(i<total%employees) for i in range(employees)]
    if pattern != 'hotspot' or employees<2:raise ValueError('Invalid employee assignment pattern')
    other=total//2
    return [(total+1)//2]+[other//(employees-1)+(i<other%(employees-1)) for i in range(employees-1)]


def timeline(path, stages, employee_count, loops, model, drain, percentiles, employee_pattern='balanced'):
    rows = read_rows(path)
    probes = [r for r in rows if r.get("label") == "probe"]
    clocks = [r for r in rows if r.get("label") == "load/clock"]
    failures = []
    if len(clocks) != 1 or clocks[0].get("success") != "true":
        failures.append("missing_load_clock")
    if clocks and float(clocks[0]["elapsed"]) > 2000:
        failures.append("load_clock_setup_exceeded_2s")
    origin = float(clocks[0]["timeStamp"]) if clocks else min((float(r["timeStamp"]) for r in probes), default=0)
    by_employee = []
    invalid = [r for r in probes if not r.get("perf_employee_slot", "").isdigit() or not 0 <= int(r["perf_employee_slot"]) < employee_count]
    if invalid: failures.append("invalid_employee_slot")
    for i in range(employee_count):
        own = [r for r in probes if r.get("perf_employee_slot") == str(i)]
        successful = [r for r in own if r.get("success") == "true" and r.get("perf_outcome") == "success"]
        rejected=[r for r in own if r.get('perf_outcome')=='overload_rejected' and r.get('responseCode')=='429' and r.get('success')=='false' and r.get('perf_error_code') in {'model_capacity_full','model_user_limit','model_queue_timeout'}]
        by_employee.append(dict(slot=i, requests=len(own), successes=len(successful), rejected=len(rejected), unexpected_failures=len(own)-len(successful)-len(rejected), e2e_ms=percentiles([float(r["elapsed"]) for r in own]), successful_e2e_ms=percentiles([float(r['elapsed']) for r in successful])))
    counts = [r["requests"] for r in by_employee]
    if model == "closed" and any(n != loops for n in counts): failures.append("independent_employee_count_mismatch")
    if model != "closed" and counts != expected_assignments(len(probes),employee_count,employee_pattern): failures.append("round_robin_assignment_mismatch" if employee_pattern=='balanced' else 'hotspot_assignment_mismatch')
    phase_rows = []
    offset = 0
    for stage in stages:
        selected = [r for r in probes if origin + offset*1000 <= float(r["timeStamp"]) < origin + (offset+stage["seconds"])*1000]
        expected = stage["rate"] * stage["seconds"]
        tolerance = max(4, 4*math.sqrt(expected))
        if not selected or abs(len(selected)-expected) > tolerance: failures.append("arrival_stage_count_"+stage["name"])
        phase_rows.append({**stage, "start_offset_seconds": offset, "expected_mean": expected, "count_tolerance": round(tolerance, 3), "actual_starts": len(selected), "all_request_e2e_ms": percentiles([float(r["elapsed"]) for r in selected])})
        offset += stage["seconds"]
    events = []
    starts, completions = Counter(), Counter()
    for r in probes:
        start = float(r["timeStamp"])
        end = start + float(r["elapsed"])
        events += [(start, 1), (end, -1)]
        starts[math.floor((start-origin)/1000)] += 1
        completions[math.floor((end-origin)/1000)] += 1
    inflight = peak = 0
    for _, delta in sorted(events, key=lambda v: (v[0], v[1])):
        inflight += delta; peak = max(peak, inflight)
    last_end = max((t for t, d in events if d == -1), default=origin)
    tail = max(0, (last_end-origin)/1000-offset) if stages else None
    if stages:
        if any(float(r["timeStamp"]) > origin+(offset+1)*1000 for r in probes): failures.append("arrival_start_after_injection_deadline")
        if tail > drain: failures.append("drain_deadline_exceeded")
    per_second = []
    running = 0
    for second in range(max(starts.keys() | completions.keys(), default=0)+1):
        running += starts[second]-completions[second]
        per_second.append(dict(second=second, starts=starts[second], completed=completions[second], client_inflight_end=running))
    fair = sum(counts)**2 / (employee_count*sum(n*n for n in counts)) if any(counts) else None
    return dict(identity_model="independent employees / isolated session+CSRF+private chat", employee_pattern=employee_pattern, employees=by_employee,
                employee_assignment_jain_index=round(fair, 6) if fair is not None else None,
                fairness_scope="request assignment only; not proof of scheduler/service fairness",
                clock_epoch_ms=origin, phases=phase_rows, per_second=per_second, client_peak_inflight=peak,
                client_inflight_scope="HTTP requests at load generator, not server queue depth",
                injection_end_offset_seconds=offset if stages else None, drain_after_injection_seconds=round(tail, 3) if tail is not None else None,
                gate_failures=failures)
