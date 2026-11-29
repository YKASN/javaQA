"""Closed-loop authenticated HTTP benchmark. It calls no real model and stores no query/source text."""
from __future__ import annotations
import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import csv
from datetime import datetime, timezone
import hashlib
import ipaddress
import json
import math
from pathlib import Path
import threading
import time
from urllib.parse import urlsplit

import requests

ROOT = Path(__file__).resolve().parents[2]
FIELDS = ("client_e2e_ms", "retrieval_with_access_ms", "generation_roundtrip_ms", "release_access_ms",
          "agent_total_ms", "python_compute_ms", "java_python_rpc_ms", "java_controller_ms", "delay_actual_ms", "non_simulated_ms")


def percentile(values, fraction):
    ordered = sorted(values)
    return round(ordered[max(0, math.ceil(len(ordered) * fraction) - 1)], 3) if ordered else None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://127.0.0.1:8080")
    authentication = parser.add_mutually_exclusive_group(required=True)
    authentication.add_argument("--dev-login", action="store_true")
    authentication.add_argument("--cookies-file", type=Path, help="Ignored JSON file containing session and CSRF cookies")
    parser.add_argument("--chat-id", help="An existing chat owned by the signed-in user; otherwise creates one setup chat")
    parser.add_argument("--queries", type=Path, required=True, help="UTF-8 file: one actual KB question per line")
    parser.add_argument("--concurrency", type=int, default=10)
    parser.add_argument("--requests", type=int, default=100)
    parser.add_argument("--warmup", type=int, default=2)
    parser.add_argument("--top-k", type=int, default=5)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    host = urlsplit(args.base_url)
    try:
        local = host.hostname == "localhost" or ipaddress.ip_address(host.hostname).is_loopback
    except (ValueError, TypeError):
        local = False
    if host.scheme != "http" or not local or host.path not in {"", "/"} or host.query or host.fragment or host.username:
        parser.error("Use an explicit loopback Java HTTP URL for this development benchmark")
    if not (1 <= args.concurrency <= 200 and args.concurrency <= args.requests <= 100000
            and 0 <= args.warmup <= 100 and 1 <= args.top_k <= 20):
        parser.error("Invalid concurrency, request count, warmup or TopK")
    raw_queries = args.queries.read_bytes()
    queries = [line.strip() for line in raw_queries.decode("utf-8").splitlines() if line.strip()]
    if not queries or any(len(query) > 16000 for query in queries):
        parser.error("Questions must be nonempty and at most 16000 characters")
    output = args.output or ROOT / "artifacts/performance" / datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
    output.mkdir(parents=True, exist_ok=False)
    base = args.base_url.rstrip("/")
    auth = requests.Session(); auth.trust_env = False
    try:
        if args.cookies_file:
            cookies = json.loads(args.cookies_file.read_text(encoding="utf-8"))
            if not isinstance(cookies, dict) or any(not isinstance(v, str) for v in cookies.values()):
                parser.error("Cookie file must be a JSON string mapping")
            auth.cookies.update(cookies)
        response = auth.get(base + "/api/session", timeout=10); response.raise_for_status()
        csrf = auth.cookies.get("csrf-token")
        if not csrf:
            parser.error("Java did not issue a CSRF cookie; verify local cookie settings")
        headers = {"x-csrf-token": csrf}
        if args.dev_login:
            response = auth.post(base + "/api/auth/dev-login", headers=headers, json={}, timeout=10)
            response.raise_for_status()
        chat = args.chat_id
        if not chat:
            response = auth.post(base + "/api/chats", headers=headers,
                json={"input": "Performance benchmark setup; synthetic answers are never saved.", "weight_mode": "fast"}, timeout=10)
            response.raise_for_status(); chat = response.json()["id"]
        cookie_snapshot = requests.cookies.RequestsCookieJar(); cookie_snapshot.update(auth.cookies)
    finally:
        auth.close()
    thread_local = threading.local()
    sessions = []; sessions_lock = threading.Lock()

    def sample(index):
        if not hasattr(thread_local, "session"):
            thread_local.session = requests.Session(); thread_local.session.trust_env = False
            thread_local.session.cookies.update(cookie_snapshot)
            with sessions_lock: sessions.append(thread_local.session)
        started = time.perf_counter(); row = {"sample": index}
        try:
            response = thread_local.session.post(base + "/api/performance/ask", headers=headers,
                json={"chat_id": chat, "query": queries[index % len(queries)], "top_k": args.top_k}, timeout=(5, 60))
            value = response.json()
            if not response.ok:
                row.update(outcome="http_error", http_status=response.status_code)
            elif value.get("simulated") is not True or value.get("persisted") is not False:
                row.update(outcome="contract_error", http_status=response.status_code)
            elif value.get("status") == "no_context":
                row.update(outcome="no_context", http_status=response.status_code)
            elif value.get("status") != "success" or value.get("top_k_count", 0) < 1:
                row.update(outcome="contract_error", http_status=response.status_code)
            else:
                row.update(outcome="success", http_status=response.status_code, request_id=value["request_id"],
                    timing_contract=value.get('timing_contract','python-orchestration-v1'),
                    top_k_count=value["top_k_count"], top_k_sha256=value["top_k_sha256"],
                    delay_actual_ms=value["delay_actual_ms"], delay_target_ms=value["delay_target_ms"])
                row.update({key: value["timings"][key] for key in FIELDS if key in value.get("timings", {})})
        except (requests.RequestException, ValueError, KeyError, TypeError):
            row.update(outcome="transport_or_contract_error", http_status=0)
        row["client_e2e_ms"] = round((time.perf_counter() - started) * 1000, 3)
        if row.get("outcome") == "success":
            row["non_simulated_ms"] = round(row["client_e2e_ms"] - row["delay_actual_ms"], 3)
        return row

    try:
        # Warmup is explicit and excluded from measured samples and throughput.
        for index in range(args.warmup):
            result = sample(index)
            if result["outcome"] != "success":
                raise SystemExit(f"Warmup failed ({result['outcome']}); check permissions, queries, simulator and profile flags")
        started_utc = datetime.now(timezone.utc).isoformat()
        started = time.perf_counter(); rows = []
        with ThreadPoolExecutor(max_workers=args.concurrency) as workers:
            for future in as_completed([workers.submit(sample, index) for index in range(args.requests)]):
                rows.append(future.result())
        elapsed = time.perf_counter() - started
    finally:
        for session in sessions: session.close()
    successes = [row for row in rows if row["outcome"] == "success"]
    summary = {"profile": "real-retrieval-simulated-generation", "weight_mode": "fast", "started_at_utc": started_utc,
        "load_model": "closed-loop", "identity_model": "one signed-in user / one owned chat / independent worker HTTP pools",
        "concurrency": args.concurrency, "requests": args.requests, "warmup_excluded": args.warmup,
        "top_k_requested": args.top_k, "question_count": len(queries), "questions_sha256": hashlib.sha256(raw_queries).hexdigest(),
        "elapsed_seconds": round(elapsed, 3), "completed_rps": round(len(rows) / elapsed, 3),
        "successful_rps": round(len(successes) / elapsed, 3), "successes": len(successes),
        "outcomes": {outcome: sum(row["outcome"] == outcome for row in rows) for outcome in {row["outcome"] for row in rows}},
        "error_rate": round(sum(row["outcome"] not in {"success", "no_context"} for row in rows) / len(rows), 6),
        "no_context_rate": round(sum(row["outcome"] == "no_context" for row in rows) / len(rows), 6),
        "client_e2e_all_requests_ms": {"p50": percentile([r["client_e2e_ms"] for r in rows], .5),
            "p95": percentile([r["client_e2e_ms"] for r in rows], .95), "p99": percentile([r["client_e2e_ms"] for r in rows], .99)},
        "latency_success_only_ms": {field: {"p50": percentile(values, .5), "p95": percentile(values, .95), "p99": percentile(values, .99)}
                    for field in FIELDS if (values := [row[field] for row in successes if field in row])}}
    with (output / "samples.csv").open("w", newline="", encoding="utf-8") as target:
        writer = csv.DictWriter(target, fieldnames=sorted({key for row in rows for key in row}))
        writer.writeheader(); writer.writerows(rows)
    (output / "summary.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print(json.dumps(summary, indent=2)); print(f"Artifacts: {output}")
    return 0 if len(successes) == args.requests else 1


if __name__ == "__main__":
    raise SystemExit(main())
