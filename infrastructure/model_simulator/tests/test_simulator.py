import asyncio
import time

import httpx
import pytest
from fastapi.testclient import TestClient
from infrastructure.model_simulator.app import Configuration, create_app, fingerprint, sleep_at_least

TOKEN = "simulator-test-token-0123456789abcdef"
HEADERS = {"Authorization": "Bearer " + TOKEN}
PAYLOAD = {"request_id": "probe-1", "query": "What is the deadline?",
           "top_k": [{"doc_id": "doc1", "content": "The review deadline is Friday.", "score": .9}]}


def test_authentication_schema_fingerprint_and_no_content_retention():
    async def immediate(_): pass
    app = create_app(Configuration(TOKEN), sleep=immediate)
    with TestClient(app) as client:
        assert client.post("/v1/generate", json=PAYLOAD).status_code == 401
        assert client.get("/metrics").status_code == 401
        response = client.post("/v1/generate", headers=HEADERS, json=PAYLOAD)
        assert response.status_code == 200
        value = response.json()
        assert value["top_k_sha256"] == fingerprint(PAYLOAD["top_k"])
        assert value["top_k_count"] == 1 and value["simulated"] is True
        assert 3000 <= value["delay_target_ms"] <= 4000
        assert len(value["answer"]) == 256
        assert client.post("/v1/generate", headers=HEADERS, json={**PAYLOAD, "top_k": []}).status_code == 422
        assert client.post("/v1/generate", headers=HEADERS, json={**PAYLOAD, "bad": "Private source text"}).status_code == 422
        metrics = client.get("/metrics", headers=HEADERS).text
        assert "javaqa_simulator_completed 1" in metrics
        assert "javaqa_simulator_active 0" in metrics
        assert PAYLOAD["query"] not in metrics and PAYLOAD["top_k"][0]["content"] not in metrics


def test_real_default_delay_is_three_to_four_seconds_and_concurrent():
    async def exercise():
        app = create_app(Configuration(TOKEN))
        async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://simulator") as client:
            started = time.perf_counter()
            responses = await asyncio.gather(*[client.post("/v1/generate", headers=HEADERS,
                json={**PAYLOAD, "request_id": f"parallel-{index}"}) for index in range(4)])
            elapsed = time.perf_counter() - started
            assert all(result.status_code == 200 for result in responses)
            assert all(3000 <= result.json()["delay_target_ms"] <= 4000 for result in responses)
            assert all(result.json()["delay_actual_ms"] >= result.json()["delay_target_ms"] for result in responses)
            assert elapsed < 8, "Four concurrent waits must not become four serialized delays"
            assert app.state.observations["peak"] == 4 and app.state.observations["active"] == 0
    asyncio.run(exercise())


@pytest.mark.parametrize('early', [True, False])
def test_timer_early_wakeup_rechecks_remaining_budget(monkeypatch,early):
    clock=[0.0];waits=[]
    async def timer(seconds):
        waits.append(seconds)
        clock[0] += seconds-.015 if early and len(waits)==1 else seconds+.001
    monkeypatch.setattr(time,'perf_counter',lambda:clock[0])
    monkeypatch.setattr(asyncio,'sleep',timer)
    asyncio.run(sleep_at_least(3))
    assert clock[0]>=3
    assert len(waits)==(2 if early else 1)
    if early: assert waits[1]==pytest.approx(.015)


def test_capacity_rejects_without_queueing_and_cancellation_releases_slot():
    async def exercise():
        entered = asyncio.Event(); release = asyncio.Event()
        async def blocked(_): entered.set(); await release.wait()
        app = create_app(Configuration(TOKEN, max_inflight=1), sleep=blocked)
        async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://simulator") as client:
            first = asyncio.create_task(client.post("/v1/generate", headers=HEADERS, json=PAYLOAD))
            await entered.wait()
            assert (await client.post("/v1/generate", headers=HEADERS, json=PAYLOAD)).status_code == 429
            first.cancel()
            with pytest.raises(asyncio.CancelledError): await first
            assert app.state.observations["active"] == 0
            assert app.state.observations["aborted"] == 1
    asyncio.run(exercise())


@pytest.mark.parametrize("values", [{"token": "short"}, {"token": TOKEN, "min_delay": 4, "max_delay": 3},
    {"token": TOKEN, "max_delay": float("nan")}, {"token": TOKEN, "max_inflight": 0}])
def test_invalid_configuration_fails_closed(values):
    with pytest.raises(ValueError): Configuration(**values)
