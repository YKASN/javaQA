"""Run the pinned JMeter CLI and enforce business/performance gates on its JTL results."""
from __future__ import annotations
import argparse
import base64
import csv
from datetime import datetime, timezone
import hashlib
import ipaddress
import json
import math
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tempfile
import zipfile
from urllib.parse import urlsplit
from urllib.request import urlopen

from build_plan import VARIABLES
from install import ROOT, VERSION, ensure_installed
from jtl import read_rows

HERE = Path(__file__).resolve().parent
STAGES = [name.removeprefix("perf_") for name in VARIABLES if name.endswith("_ms")]


def percentiles(values):
    ordered = sorted(values)
    return {"p" + str(p): round(ordered[max(0, math.ceil(len(ordered)*p/100)-1)], 3) if ordered else None
            for p in (50, 95, 99)}


def analyze(path, model, expected=None, track="retrieval", allow_admission_rejections=False):
    all_rows = read_rows(path)
    rows = [row for row in all_rows if row.get("label") == "probe"]
    setup_failed = sum(row.get("success") != "true" for row in all_rows if row.get("label", "").startswith("setup/") or row.get("label") == "warmup")
    contracts = {row.get('perf_timing_contract') or 'python-orchestration-v1' for row in rows if row.get('perf_outcome') == 'success'}
    stage_names = [field for field in STAGES if field not in {'context_load_ms',('agent_total_ms' if contracts == {'java-business-v2'} else 'python_compute_ms')}]
    stages = {field: [] for field in stage_names} if track == "retrieval" else {"context_load_ms": []} if track == "context-read" else {}
    outcomes, elapsed = {}, []
    successes = 0
    starts, ends = [], []
    for row in rows:
        duration = float(row["elapsed"]); elapsed.append(duration)
        start = float(row["timeStamp"]); starts.append(start); ends.append(start + duration)
        outcome = row.get("perf_outcome") or "transport_or_contract_error"
        if outcome == "success" and row.get("success") != "true": outcome = "jmeter_error"
        outcomes[outcome] = outcomes.get(outcome, 0) + 1
        if outcome == "success":
            successes += 1
            for field in stages:
                try:
                    number = float(row["perf_" + field])
                    if math.isfinite(number): stages[field].append(number)
                except (KeyError, ValueError): pass
    seconds = (max(ends) - min(starts))/1000 if starts else 0
    total = len(rows)
    failures = []
    if len(contracts)>1: failures.append('mixed_timing_contracts')
    if setup_failed: failures.append("setup_or_warmup_failed")
    if not total: failures.append("no_measured_probes")
    if any(len(values) != successes for values in stages.values()): failures.append("incomplete_stage_metrics")
    if successes != total: failures.append("failed_or_empty_context_probes")
    known_codes={"model_capacity_full","model_user_limit","model_queue_timeout","tool_capacity_exhausted","embedding_capacity_exhausted"}
    rejected=[r for r in rows if r.get("responseCode")=="429" and r.get("perf_outcome")=="overload_rejected" and r.get("perf_error_code") in known_codes and r.get("success")=="false"]
    if allow_admission_rejections and successes+len(rejected)==total and "failed_or_empty_context_probes" in failures:
        failures.remove("failed_or_empty_context_probes")
    if allow_admission_rejections and not successes: failures.append("no_completed_answers")
    if model == "closed" and total != expected: failures.append("measured_count_mismatch")
    return {"engine": "Apache JMeter", "jmeter_version": VERSION,
        "profile": {"retrieval":"real-retrieval-simulated-generation","chat-read":"java-owned-chat-read","context-read":"java-chat-context-v2"}[track], "weight_mode": "fast", "load_model": model,
        "identity_model": "one signed-in user / one session and owned setup chat shared across JMeter threads",
        "requests": total, "successes": successes, "outcomes": outcomes, "setup_failures": setup_failed,
        "known_admission_rejections":len(rejected), "allow_admission_rejections":allow_admission_rejections,
        "admission_rejection_rate":round(len(rejected)/total,6) if total else None,
        "unexpected_failure_rate":round((total-successes-(len(rejected) if allow_admission_rejections else 0))/total,6) if total else None,
        "latency_admission_rejected_ms":percentiles([float(r["elapsed"]) for r in rejected]),
        "elapsed_seconds": round(seconds, 3), "completed_rps": round(total/seconds, 3) if seconds else 0,
        "successful_rps": round(successes/seconds, 3) if seconds else 0,
        "error_rate": round((total - successes - outcomes.get("no_context", 0))/total, 6) if total else None,
        "no_context_rate": round(outcomes.get("no_context", 0)/total, 6) if total else None,
        "client_e2e_all_requests_ms": percentiles(elapsed),
        "latency_success_only_ms": {**{field: percentiles(values) for field, values in stages.items()},
            "client_e2e_ms": percentiles([float(row["elapsed"]) for row in rows if row.get("success") == "true" and row.get("perf_outcome") == "success"])},
        "sample_start_epoch_ms": min(starts) if starts else None, "sample_end_epoch_ms": max(ends) if ends else None,
        "gate_failures": failures}


def compare_performance(summary, prior, tolerance):
    differences, failures = {}, []
    metrics = (("e2e_p95", summary["client_e2e_all_requests_ms"]["p95"], prior["client_e2e_all_requests_ms"]["p95"]),
        ("overhead_p95", summary["latency_success_only_ms"]["non_simulated_ms"]["p95"],
            prior["latency_success_only_ms"]["non_simulated_ms"]["p95"]))
    for name, now, old in metrics:
        if not isinstance(old,(float,int)) or isinstance(old,bool) or not math.isfinite(old):
            raise ValueError("Baseline metric must be finite: "+name)
        differences[name] = {"baseline_ms":old,"current_ms":now}
        if now is None or not math.isfinite(now) or now > old + abs(old)*tolerance/100:
            failures.append(name+"_regression")
    return differences,failures


def source_files(track=None):
    paths = set()
    folders=("backend/src","scripts/performance/jmeter") if track=="context-read" else (
        "backend/src", "agent/agent", "toolset", "data-pipeline/pipeline", "data-pipeline/models", "data-pipeline/parsers",
        "infrastructure", "scripts", "deploy/compose")
    for folder in folders:
        paths.update(path for path in (ROOT/folder).rglob('*') if path.is_file() and
                     path.suffix in {'.py', '.java', '.groovy', '.jmx', '.yml', '.xml', '.sql', '.lua', '.conf'})
    roots=('backend/pom.xml','scripts/performance/chat_context_steady.py','scripts/performance/chat_context_fixture.py','scripts/performance/enterprise_fixture.py',
           'scripts/performance/smoke.py','scripts/performance/evaluation_history.py','deploy/compose/redis.yml') if track=="context-read" else (
        'backend/pom.xml', 'agent/serve.py', 'agent/app.py', 'agent/requirements.txt')
    paths.update(ROOT/name for name in roots if (ROOT/name).is_file())
    return sorted(paths)


def source_identity(track=None):
    try:
        commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
        dirty = bool(subprocess.check_output(["git", "status", "--porcelain"], cwd=ROOT, text=True))
    except (OSError, subprocess.CalledProcessError): commit, dirty = None, None
    digest = hashlib.sha256()
    for path in source_files(track):
        digest.update(path.relative_to(ROOT).as_posix().encode()); digest.update(path.read_bytes())
    return {"commit": commit, "dirty": dirty, "source_sha256": digest.hexdigest(),
        "scope":"java-chat-context-v2" if track=="context-read" else "complete-retrieval-workspace"}


def write_properties(path, values):
    def escape(value):
        return str(value).replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r").encode("ascii", "backslashreplace").decode("ascii")
    path.write_text("\n".join(str(key) + "=" + escape(value) for key, value in values.items()) + "\n", encoding="ascii")


def main():
    if '--track' in sys.argv and sys.argv[sys.argv.index('--track')+1:] and sys.argv[sys.argv.index('--track')+1]=='real-chat':
        from real_chat import main as real_chat_main
        return real_chat_main()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://127.0.0.1:8080")
    auth = parser.add_mutually_exclusive_group(required=True)
    auth.add_argument("--dev-login", action="store_true")
    auth.add_argument("--cookies-file", type=Path)
    auth.add_argument("--identities-file", type=Path, help="Private independent user_id/session/csrf/chat_id JSON array; never archived")
    parser.add_argument("--queries", type=Path, required=True)
    parser.add_argument("--model", choices=("closed", "arrival", "burst"), default="closed")
    parser.add_argument("--preparation-only", action="store_true")
    parser.add_argument("--track", choices=("retrieval", "chat-read", "context-read"), default="retrieval")
    parser.add_argument("--stages-file", type=Path, help="Versioned burst array of name/rate/seconds")
    parser.add_argument("--allow-admission-rejections",action="store_true",help="Overload experiment only: designated Java admission 429s remain rejected, not successful")
    parser.add_argument("--users", type=int, default=10)
    parser.add_argument("--employee-pattern",choices=['balanced','hotspot'],default='balanced',help='Hotspot assigns half of open-arrival requests to slot0; independent identities only')
    parser.add_argument("--loops", type=int, default=10)
    parser.add_argument("--ramp-seconds", type=int, default=0)
    parser.add_argument("--rate", type=float, default=1)
    parser.add_argument("--duration-seconds", type=int, default=60)
    parser.add_argument("--drain-seconds", type=int, default=65)
    parser.add_argument("--arrival-seed", type=int, default=42)
    parser.add_argument("--warmup", type=int, default=2)
    parser.add_argument("--top-k", type=int, default=5)
    parser.add_argument("--weight-mode",choices=("fast",),default="fast")
    parser.add_argument("--access-policy", choices=("confluence_space_local",), default="confluence_space_local")
    parser.add_argument("--environment-id", default="unverified")
    parser.add_argument("--simulator-url",default="http://127.0.0.1:8011",help="Loopback simulator health URL for workload provenance")
    parser.add_argument("--max-p95-ms", type=float)
    parser.add_argument("--max-overhead-p95-ms", type=float)
    parser.add_argument("--baseline", type=Path, help="Prior summary.json; matching manifest.json is required")
    parser.add_argument("--allow-regression-percent", type=float, default=10)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--jmeter-home", type=Path)
    args = parser.parse_args()
    url = urlsplit(args.base_url)
    try: local = url.hostname == "localhost" or ipaddress.ip_address(url.hostname).is_loopback
    except (ValueError, TypeError): local = False
    if not local or url.scheme != "http" or url.path not in {"", "/"} or url.query or url.fragment or url.username:
        parser.error("The default-off performance profile must target an explicit loopback Java HTTP URL")
    from enterprise import identities, stages_from_file, schedule, timeline
    people = None; topology_hash = None; stages = []
    if args.model == "burst" and (not args.identities_file or not args.stages_file):
        parser.error("Burst requires independent identities and a versioned --stages-file")
    if args.stages_file and args.model != "burst": parser.error("Stages file is valid only for burst")
    if args.track != "retrieval" and not args.identities_file: parser.error("Business track requires independent identities")
    if args.track != "retrieval" and args.preparation_only: parser.error("Preparation-only is a retrieval boundary")
    if args.allow_admission_rejections and (not args.identities_file or args.track!="retrieval" or args.model=="closed"):
        parser.error("Explicit overload rejection classification requires independent retrieval arrival/burst")
    if args.baseline and args.track != "retrieval": parser.error("Business baseline automatic comparison is not implemented; retain separate version reports")
    if args.max_overhead_p95_ms and args.track != "retrieval": parser.error("Generation overhead is not a business-read metric")
    if args.model == "arrival" and not args.identities_file and args.warmup != 0:
        parser.error("Shared-user arrival requires independent prewarm then --warmup 0 to avoid catch-up bursts")
    if not (1 <= args.users <= 200 and 1 <= args.loops and args.users*args.loops <= 100000 and 0 <= args.ramp_seconds <= 3600
        and math.isfinite(args.rate) and .01 <= args.rate <= 200 and 1 <= args.duration_seconds <= 3600
        and 1 <= args.drain_seconds <= 300 and 0 <= args.warmup <= 100 and 1 <= args.top_k <= 20 and args.arrival_seed != 0):
        parser.error("Invalid bounded JMeter workload parameters")
    if args.employee_pattern=='hotspot' and (not args.identities_file or args.model=='closed'):
        parser.error('Hotspot requires independent employees and an open-arrival model')
    if args.identities_file:
        try: people, topology_hash = identities(args.identities_file, args.base_url.rstrip("/"))
        except (ValueError, OSError) as error: parser.error(str(error))
        if args.users != len(people): parser.error("--users must equal the number of independent employees (arrival RPS remains separate)")
        if args.model == "burst":
            try: stages = stages_from_file(args.stages_file)
            except (ValueError, OSError) as error: parser.error(str(error))
        elif args.model == "arrival": stages = [dict(name="steady",rate=args.rate,seconds=args.duration_seconds)]
    if args.baseline and args.environment_id == "unverified": parser.error("Baseline comparison requires an explicit verified --environment-id")
    if not math.isfinite(args.allow_regression_percent) or args.allow_regression_percent < 0:
        parser.error("Invalid regression tolerance")
    for limit in (args.max_p95_ms, args.max_overhead_p95_ms):
        if limit is not None and (not math.isfinite(limit) or limit <= 0): parser.error("Latency gates must be positive finite values")
    questions_raw = args.queries.read_bytes()
    questions = [line.strip() for line in questions_raw.decode("utf-8").splitlines() if line.strip()]
    if not questions or any(len(question) > 16000 for question in questions): parser.error("Invalid question dataset")
    simulator_url=urlsplit(args.simulator_url)
    try: simulator_local=simulator_url.hostname == "localhost" or ipaddress.ip_address(simulator_url.hostname).is_loopback
    except (ValueError,TypeError): simulator_local=False
    if not simulator_local or simulator_url.scheme != "http" or simulator_url.path not in {"","/"} or simulator_url.query or simulator_url.fragment or simulator_url.username:
        parser.error("Simulator health must use an explicit loopback HTTP URL")
    simulator_config={"profile":"not-used-business-read","generation_called":False}
    if args.track == "retrieval":
        with urlopen(args.simulator_url.rstrip("/")+"/health",timeout=5) as response:
            simulator_config=json.loads(response.read(4096))
        if simulator_config.get("profile") != "simulated-generation" or simulator_config.get("status") != "ok":parser.error("Invalid simulator health contract")
    home = (args.jmeter_home or ensure_installed()).resolve()
    jar = home/"bin/ApacheJMeter.jar"
    java = shutil.which("java")
    if not java or not jar.exists(): parser.error("Java and a complete pinned JMeter distribution are required")
    command = [java, "-Djava.awt.headless=true", "-Xms256m", "-Xmx1g", "-jar", str(jar)]
    version = subprocess.run(command + ["-v"], capture_output=True, text=True, timeout=30)
    if version.returncode or VERSION not in version.stdout: parser.error("This plan is validated against JMeter " + VERSION)
    output = (args.output or ROOT/"artifacts/performance/jmeter"/datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")).resolve()
    output.mkdir(parents=True, exist_ok=False)
    workload = {name: getattr(args, name) for name in ("model", "users", "loops", "ramp_seconds", "rate", "duration_seconds", "drain_seconds", "arrival_seed", "warmup", "top_k", "weight_mode", "access_policy", "allow_admission_rejections", "employee_pattern")}
    workload['chat_cache']={key:os.environ.get(key) for key in ('CHAT_CONTEXT_CACHE_ENABLED','CHAT_DETAIL_CACHE_ENABLED',
        'KNOWLEDGE_METADATA_CACHE_ENABLED','CHAT_NEGATIVE_CACHE_ENABLED','CHAT_REDISSON_ENABLED','CHAT_BLOOM_MODE',
        'SPRING_DATA_REDIS_TIMEOUT','CHAT_CONTEXT_LEGACY_OWNER_CHECKS','CHAT_CACHE_LEGACY_MAINTENANCE','CHAT_CACHE_NAMESPACE','CHAT_CONTEXT_WINDOW_MODE','CHAT_CONTEXT_ROUNDS','CHAT_HISTORY_MODE','CHAT_HISTORY_ROCKET_ENABLED')}
    workload['model_guard'] = {key: os.environ.get(key) for key in (
        'MODEL_GUARD_ENABLED','MODEL_GUARD_SIMULATOR','MODEL_TOKEN_ACCOUNTING','MODEL_GUARD_MODELS',
        'MODEL_PROVIDER_WORKERS','MODEL_ATTEMPT_MS','MODEL_IDLE_MS','MODEL_SLOW_MS',
        'MODEL_QUOTA_RECOVERY_MS','MODEL_EXECUTION_MAX_ATTEMPTS','MODEL_QUOTA_RPM','MODEL_QUOTA_MODEL_RPM',
        'MODEL_QUOTA_USER_RPM','MODEL_QUOTA_TPM','MODEL_QUOTA_MODEL_TPM','MODEL_QUOTA_USER_TPM')}
    if people:
        workload.update(track=args.track, identity_mode="independent", identity_topology_sha256=topology_hash, stages=stages)
    java_runtime = subprocess.run([java,"-version"],capture_output=True,text=True,timeout=10)
    manifest = {"simulator":simulator_config, "java_runtime": (java_runtime.stdout+java_runtime.stderr).strip(), "jmeter_heap": "-Xms256m -Xmx1g", "engine": "Apache JMeter", "jmeter_version": VERSION, "started_at_utc": datetime.now(timezone.utc).isoformat(),
        "source": source_identity(args.track), "machine": {"system": platform.system(), "architecture": platform.machine(), "processor": platform.processor(), "logical_cpus": os.cpu_count()},
        "workload": workload, "questions_sha256": hashlib.sha256(questions_raw).hexdigest(), "question_count": len(questions),
        "environment_id": args.environment_id, "auth_mode": "independent" if people else "dev" if args.dev_login else "cookies",
        "contract": "java-chat-context-v2" if args.track == "context-read" else "java-owned-chat-read" if args.track == "chat-read" else "generation-payload-ready-java-business-v2" if args.preparation_only else "performance-only-json-java-business-v2", "gates": {"max_p95_ms": args.max_p95_ms,
            "max_overhead_p95_ms": args.max_overhead_p95_ms, "allow_regression_percent": args.allow_regression_percent},
        "plan_files": {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in sorted(HERE.iterdir()) if path.suffix in {".jmx", ".groovy"}}}
    # Baseline comparability excludes the changed source identity, but includes runtime environment and workload.
    comparable = {key: manifest[key] for key in ("engine", "jmeter_version", "java_runtime", "jmeter_heap", "simulator", "machine", "workload", "questions_sha256", "environment_id", "auth_mode", "contract", "plan_files")}
    manifest["comparability"] = comparable
    prior = None
    if args.baseline:
        old_manifest = json.loads(args.baseline.with_name("manifest.json").read_text(encoding="utf-8"))
        if comparable != old_manifest.get("comparability"): parser.error("Baseline workload/environment/plan does not match")
        prior = json.loads(args.baseline.read_text(encoding="utf-8"))
        if prior.get("gate_failures"): parser.error("A failed run cannot be used as a passing baseline")
        try: compare_performance(prior,prior,args.allow_regression_percent)
        except (KeyError,TypeError,ValueError): parser.error("Baseline summary has invalid or incomplete metrics")
    (output/"manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    with zipfile.ZipFile(output/'source-under-test.zip', 'x', compression=zipfile.ZIP_DEFLATED) as archive:
        for path in source_files(args.track):
            archive.write(path, path.relative_to(ROOT).as_posix())
    if source_identity(args.track)['source_sha256'] != manifest['source']['source_sha256']:
        raise RuntimeError('Source changed while snapshotting; preserve this interrupted output and use a new run directory')
    cache = ROOT/".cache/jmeter"; cache.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="run-", dir=cache) as directory:
        private = Path(directory)
        if people:
            (private/"identities.json").write_text(json.dumps(people),encoding="utf-8")
            # All network preparation is outside the Open Model scheduler's clock.
            import requests
            for index in range(args.warmup):
                person = people[index % len(people)]
                cookies={"JAVAQA_SESSION":person["session"], "csrf-token":person["csrf"]}
                if args.track == "retrieval":
                    response=requests.post(args.base_url.rstrip("/")+"/api/performance/ask",cookies=cookies,
                        headers={"x-csrf-token":person["csrf"]},json=dict(chat_id=person["chat_id"],query=questions[0],top_k=args.top_k,weight_mode="fast"),timeout=65,allow_redirects=False)
                    value=response.json()
                    if response.status_code != 200 or value.get("status") != "success" or value.get("weight_mode") != "fast" or value.get("persisted") is not False:
                        raise RuntimeError("Independent external warmup failed; preserve manifest and use a fresh output directory")
                elif args.track == "context-read":
                    response=requests.post(args.base_url.rstrip("/")+"/api/performance/context",cookies=cookies,
                        headers={"x-csrf-token":person["csrf"]},json=dict(chat_id=person["chat_id"],weight_mode="fast"),timeout=5,allow_redirects=False)
                    value=response.json()
                    if response.status_code != 200 or value.get("profile") != "java-chat-context-v2" or value.get("persisted") is not False:
                        raise RuntimeError("Context external warmup failed")
                else:
                    response=requests.get(args.base_url.rstrip("/")+"/api/chats/"+person["chat_id"],cookies=cookies,timeout=5,allow_redirects=False)
                    if response.status_code != 200 or response.json().get("isOwner") is not True: raise RuntimeError("Business external warmup failed")
        dataset = private/"queries.csv"
        with dataset.open("w", encoding="utf-8", newline="") as target:
            csv.writer(target, quoting=csv.QUOTE_ALL).writerows((question,) for question in questions)
        properties = {**workload, "server_host": url.hostname, "server_port": url.port or 80, "auth_mode": manifest["auth_mode"],
            "plan_dir": HERE.as_posix(), "queries_csv": dataset.as_posix(),
            "warmup_query_b64": base64.b64encode(questions[0].encode()).decode(), "sample_variables": ",".join(VARIABLES),
            "jmeter.save.saveservice.output_format": "csv", "jmeter.save.saveservice.timestamp_format": "ms",
            "jmeter.save.saveservice.print_field_names": "true", "jmeter.save.saveservice.response_data": "false",
            "jmeter.save.saveservice.response_data.on_error": "false", "jmeter.save.saveservice.responseHeaders": "false",
            "jmeter.save.saveservice.requestHeaders": "false", "jmeter.save.saveservice.samplerData": "false",
            "jmeter.save.saveservice.assertion_results_failure_message": "true", "jmeter.save.saveservice.subresults": "false",
            "aggregate_rpt_pct1": "50", "aggregate_rpt_pct2": "95", "aggregate_rpt_pct3": "99",
            "jmeter.reportgenerator.sample_filter": "^probe$", "jmeter.reportgenerator.overall_granularity": "1000"}
        properties["preparation_only"] = str(args.preparation_only).lower()
        properties["top_k"] = args.top_k
        if people:
            properties.update(identity_mode="independent",identities_file=(private/"identities.json").as_posix(),
                arrival_schedule=schedule(stages,args.drain_seconds))
        if args.cookies_file:
            cookies = json.loads(args.cookies_file.read_text(encoding="utf-8"))
            if not isinstance(cookies, dict): parser.error("Cookie file must be a JSON string mapping")
            for cookie, key in (("JAVAQA_SESSION", "javaqa.session"), ("csrf-token", "javaqa.csrf")):
                value = cookies.get(cookie)
                if not isinstance(value, str) or not value or any(char in value for char in "\r\n;"):
                    parser.error("Cookie file requires valid session and CSRF string values")
                properties[key] = value
        config = private/"run.properties"; write_properties(config, properties)
        with (output/"console.log").open("w", encoding="utf-8") as console:
            plan_name=f"enterprise-{args.model}-{args.track}.jmx" if people else args.model+".jmx"
            result = subprocess.run(command + ["-n", "-t", str(HERE/plan_name), "-q", str(config),
                "-l", str(output/"results.jtl"), "-j", str(output/"jmeter.log")], cwd=home/"bin", stdout=console, stderr=subprocess.STDOUT)
        if not (output/"results.jtl").exists(): raise RuntimeError("JMeter produced no JTL; inspect console.log")
        summary = analyze(output/"results.jtl", args.model, args.users*args.loops,args.track,args.allow_admission_rejections)
        if args.preparation_only:summary["profile"]="real-retrieval-generation-payload-ready"
        if people:
            detail=timeline(output/"results.jtl",stages,len(people),args.loops,args.model,args.drain_seconds,percentiles,args.employee_pattern)
            summary["identity_model"]=detail["identity_model"]
            summary["enterprise"]=detail
            summary["gate_failures"].extend(detail["gate_failures"])
        summary["access_policy"] = args.access_policy
        if args.model == "arrival":
            summary.update(nominal_arrival_rate=args.rate, scheduled_duration_seconds=args.duration_seconds,
                drain_seconds=args.drain_seconds, observed_probe_start_count=summary["requests"],
                starts_per_scheduled_second=round(summary["requests"]/args.duration_seconds,3))
        if result.returncode: summary["gate_failures"].append("jmeter_process_failed")
        for limit, observed, name in ((args.max_p95_ms, summary["client_e2e_all_requests_ms"]["p95"], "e2e_p95_limit"),
            (args.max_overhead_p95_ms, summary["latency_success_only_ms"].get("non_simulated_ms",{}).get("p95"), "overhead_p95_limit")):
            if limit is not None and (observed is None or observed > limit): summary["gate_failures"].append(name)
        if prior:
            differences, failures = compare_performance(summary,prior,args.allow_regression_percent)
            summary["baseline_comparison"] = differences
            summary["gate_failures"].extend(failures)
        if summary["requests"]:
            with (output/"dashboard.log").open("w", encoding="utf-8") as console:
                dashboard = subprocess.run(command + ["-g", str(output/"results.jtl"), "-q", str(config),
                    "-o", str(output/"html"), "-j", str(output/"dashboard-jmeter.log")], cwd=home/"bin", stdout=console, stderr=subprocess.STDOUT)
            if dashboard.returncode or not (output/"html/index.html").exists(): summary["gate_failures"].append("html_report_failed")
    if source_identity(args.track)['source_sha256'] != manifest['source']['source_sha256']:
        summary['gate_failures'].append('source_changed_during_run')
    (output/"summary.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    if output.is_relative_to(ROOT/'artifacts/performance'):
        sys.path.insert(0, str(ROOT/'scripts/performance'))
        from evaluation_history import register
        archived = register(
            evaluation_id=datetime.now(timezone.utc).strftime('RUN-%Y%m%dT%H%M%S%fZ'),
            label='JMeter / '+output.name, kind='jmeter-run',
            outcome='failed' if summary['gate_failures'] else 'passed',
            policy=args.access_policy, change='Automatic capture of completed JMeter run',
            artifacts=output,
            notes='Single-run gates only; fixture/real-data classification, expected negatives and formal acceptance belong to the linked version report.')
        print('Evidence archive: '+archived['archive']['path'])
    print(json.dumps(summary, indent=2)); print(f"Artifacts: {output}")
    return 1 if summary["gate_failures"] else 0


if __name__ == "__main__": raise SystemExit(main())
