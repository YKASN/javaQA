"""Receive real TopK over HTTP and simulate generation without external model calls."""
from __future__ import annotations

import asyncio
from dataclasses import dataclass
import hashlib
import json
import math
import os
import random
import secrets
import time
from typing import Awaitable, Callable

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import PlainTextResponse
from pydantic import BaseModel, ConfigDict, Field, ValidationError


@dataclass(frozen=True)
class Configuration:
    token: str
    min_delay: float = 3.0
    max_delay: float = 4.0
    max_inflight: int = 1000
    response_chars: int = 256

    def __post_init__(self):
        if len(self.token) < 32:
            raise ValueError("SIMULATOR_TOKEN_requires_32_characters")
        if not (math.isfinite(self.min_delay) and math.isfinite(self.max_delay)
                and 0 <= self.min_delay <= self.max_delay <= 60):
            raise ValueError("invalid_simulator_delay")
        if not 1 <= self.max_inflight <= 10000 or not 1 <= self.response_chars <= 8192:
            raise ValueError("invalid_simulator_limits")


class Generation(BaseModel):
    model_config = ConfigDict(extra="forbid")
    request_id: str = Field(pattern=r"^[a-zA-Z0-9_-]{1,100}$")
    query: str = Field(min_length=1, max_length=16000)
    top_k: list[dict] = Field(min_length=1, max_length=20)


class CandidateSpace(BaseModel):
    model_config = ConfigDict(extra='forbid')
    site: str = Field(min_length=1, max_length=253)
    space_id: str = Field(pattern=r'^[1-9][0-9]*$', max_length=200)


class QuestionCandidate(BaseModel):
    model_config = ConfigDict(extra='forbid')
    id: str = Field(pattern=r'^[a-f0-9]{64}$')
    question: str = Field(min_length=1, max_length=2000)
    spaces: list[CandidateSpace] = Field(min_length=1, max_length=5)


class QuestionSelection(BaseModel):
    model_config = ConfigDict(extra='forbid')
    query: str = Field(min_length=1, max_length=16000)
    candidates: list[QuestionCandidate] = Field(max_length=20)
    allowed_spaces: list[CandidateSpace] = Field(max_length=500)
    prompt: str = Field(min_length=1, max_length=4000)


def fingerprint(rows: list[dict]) -> str:
    raw = json.dumps(rows, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode()
    return hashlib.sha256(raw).hexdigest()


async def sleep_at_least(seconds: float):
    """Event-loop timer granularity may wake early; enforce the measured minimum."""
    deadline = time.perf_counter() + seconds
    await asyncio.sleep(seconds)
    while (remaining := deadline - time.perf_counter()) > 0:
        await asyncio.sleep(remaining)


def create_app(config: Configuration, *, sleep: Callable[[float], Awaitable] = sleep_at_least,
               choose_delay: Callable[[float, float], float] = random.uniform,
               similarity_groups: dict[str, str] | None = None) -> FastAPI:
    app = FastAPI(title="javaQA performance model simulator", docs_url=None, redoc_url=None)
    # One event loop / one worker: no request text, content or unbounded per-request state retained.
    state = dict(active=0, peak=0, completed=0, rejected=0, aborted=0, duration_sum=0.0)
    bounds = (1, 2, 3, 3.25, 3.5, 3.75, 4, 4.25, 5, 10, float("inf"))
    buckets = [0] * len(bounds)
    app.state.observations = state
    # Server-owned fixture labels only. Query syntax cannot enable a cache hit.
    groups = dict(similarity_groups or {})
    if len(groups) > 10000 or any(not isinstance(k, str) or not isinstance(v, str)
            or not 1 <= len(k) <= 16000 or not 1 <= len(v) <= 100 for k, v in groups.items()):
        raise ValueError('invalid_similarity_groups')

    def authenticate(request: Request):
        if not secrets.compare_digest(request.headers.get("authorization", ""), "Bearer " + config.token):
            raise HTTPException(401, "simulator_authentication_required")

    @app.get("/health")
    async def health():
        return {"status": "ok", "profile": "simulated-generation", "min_delay_seconds": config.min_delay,
                "max_delay_seconds": config.max_delay, "max_inflight": config.max_inflight, "response_chars": config.response_chars}

    @app.get("/metrics", response_class=PlainTextResponse)
    async def metrics(request: Request):
        authenticate(request)
        lines = [f"javaqa_simulator_{key} {value}" for key, value in state.items() if key != "duration_sum"]
        lines += ['# TYPE javaqa_simulator_duration_seconds histogram']
        for bound, value in zip(bounds, buckets):
            lines.append(f'javaqa_simulator_duration_seconds_bucket{{le="{bound if math.isfinite(bound) else "+Inf"}"}} {value}')
        lines += [f'javaqa_simulator_duration_seconds_sum {state["duration_sum"]}',
                  f'javaqa_simulator_duration_seconds_count {state["completed"]}']
        return "\n".join(lines) + "\n"

    @app.post('/v1/select-question')
    async def select_question(request: Request):
        authenticate(request)
        raw = bytearray()
        async for chunk in request.stream():
            raw.extend(chunk)
            if len(raw) > 256 * 1024:
                raise HTTPException(413, 'selector_payload_too_large')
        try:
            body = QuestionSelection.model_validate_json(raw)
        except ValidationError:
            raise HTTPException(422, 'invalid_selector_request') from None
        group = groups.get(body.query)
        allowed = {(s.site, s.space_id) for s in body.allowed_spaces}
        selected = next((c.id for c in body.candidates if group is not None
            and groups.get(c.question) == group
            and all((s.site, s.space_id) in allowed for s in c.spaces)), None)
        return dict(simulated=True, selector='fixture-group-v1', selected_id=selected)

    @app.post("/v1/generate")
    async def generate(request: Request):
        authenticate(request)
        if state["active"] >= config.max_inflight:
            state["rejected"] += 1
            raise HTTPException(429, "simulator_capacity_exhausted", headers={"Retry-After": "1"})
        state["active"] += 1
        state["peak"] = max(state["peak"], state["active"])
        completed = False
        try:
            raw = bytearray()
            async for chunk in request.stream():
                raw.extend(chunk)
                if len(raw) > 4 * 1024 * 1024:
                    raise HTTPException(413, "simulator_payload_too_large")
            try:
                body = Generation.model_validate_json(raw)
            except ValidationError:
                raise HTTPException(422, "invalid_simulator_request") from None
            digest = fingerprint(body.top_k)
            target = choose_delay(config.min_delay, config.max_delay)
            started = time.perf_counter()
            await sleep(target)  # Does not block other requests while emulating inference latency.
            elapsed = time.perf_counter() - started
            if await request.is_disconnected():
                raise HTTPException(499, "simulator_client_disconnected")
            state["completed"] += 1
            state["duration_sum"] += elapsed
            for index, bound in enumerate(bounds):
                if elapsed <= bound:
                    buckets[index] += 1
            completed = True
            text = "Simulated answer for infrastructure performance measurement. "
            answer = (text * (config.response_chars // len(text) + 1))[:config.response_chars]
            return {"request_id": body.request_id, "simulated": True, "answer": answer,
                    "top_k_count": len(body.top_k), "top_k_sha256": digest,
                    "usage": {"total_tokens": len(raw) + len(answer.encode("utf-8"))},
                    "delay_target_ms": round(target * 1000, 3), "delay_actual_ms": round(elapsed * 1000, 3)}
        finally:
            state["active"] -= 1
            if not completed:
                state["aborted"] += 1

    return app


def configured_app():
    groups = {}
    if path := os.getenv('SIMULATOR_SIMILARITY_GROUPS_FILE'):
        from pathlib import Path
        source = Path(path)
        if source.stat().st_size > 2 * 1024 * 1024:
            raise ValueError('similarity_groups_file_too_large')
        groups = json.loads(source.read_text(encoding='utf-8-sig'))
        if not isinstance(groups, dict):
            raise ValueError('invalid_similarity_groups')
    return create_app(Configuration(token=os.environ.get("SIMULATOR_TOKEN", ""),
        min_delay=float(os.getenv("SIMULATOR_MIN_DELAY_SECONDS", "3")),
        max_delay=float(os.getenv("SIMULATOR_MAX_DELAY_SECONDS", "4")),
        max_inflight=int(os.getenv("SIMULATOR_MAX_INFLIGHT", "1000")),
        response_chars=int(os.getenv("SIMULATOR_RESPONSE_CHARS", "256"))), similarity_groups=groups)
