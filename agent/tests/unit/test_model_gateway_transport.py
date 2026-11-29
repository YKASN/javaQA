from contextlib import contextmanager
import time
from urllib.request import Request

import pytest

from agent.llm import transport
from agent.api.model_actor import MODEL_ACTOR
from agent.service.backend_authority import EXECUTION_SCOPE
from retrieval.reranker import RERANK_DEADLINE


@contextmanager
def bound(monkeypatch):
    monkeypatch.setenv("MODEL_GATEWAY_ENABLED", "true")
    monkeypatch.setenv("MODEL_GATEWAY_TOKEN", "g" * 32)
    monkeypatch.setenv("BACKEND_INTERNAL_TOKEN", "b" * 32)
    monkeypatch.setenv("BACKEND_BASE_URL", "http://127.0.0.1:8080")
    monkeypatch.setenv("PERFORMANCE_TEST_ENABLED", "false")
    actor = MODEL_ACTOR.set("alice")
    execution = EXECUTION_SCOPE.set(("exec", "secret"))
    deadline = RERANK_DEADLINE.set(time.monotonic() + 10)
    try:
        yield
    finally:
        RERANK_DEADLINE.reset(deadline)
        EXECUTION_SCOPE.reset(execution)
        MODEL_ACTOR.reset(actor)


class Reply:
    status_code = 200
    def __init__(self):
        self.closed = False
    def json(self):
        return {"choices": []}
    def close(self):
        self.closed = True


class Session:
    def __init__(self):
        self.calls = []
        self.closed = False
        self.reply = Reply()
    def post(self, *args, **kwargs):
        self.calls.append((args, kwargs))
        return self.reply
    def close(self):
        self.closed = True


def test_gateway_routes_bound_context_without_forwarding_provider_secret(monkeypatch):
    session = Session()
    # BackendAuthority creates a transport too; explicitly provide fresh factories for both.
    monkeypatch.setattr(transport.requests, "Session", lambda: session)
    with bound(monkeypatch):
        response = transport.admitted_post(lambda *_a, **_k: pytest.fail("direct model request"),
            "https://provider.invalid/v1/chat/completions", json={"model": "allowed"},
            headers={"Authorization": "Bearer upstream-secret"}, stream=True)
        args, kwargs = session.calls[0]
        assert args[0] == "http://127.0.0.1:8080/internal/python/model/chat/completions"
        assert kwargs["headers"]["X-User-ID"] == "alice"
        assert kwargs["headers"]["X-Backend-Execution-ID"] == "exec"
        assert "Authorization" not in kwargs["headers"]
        assert kwargs["allow_redirects"] is False
        assert session.trust_env is False
        assert not session.closed
        response.close()
        assert session.closed and response.closed


def test_missing_execution_cannot_fall_back_to_direct_http(monkeypatch):
    with bound(monkeypatch):
        token = EXECUTION_SCOPE.set(None)
        try:
            with pytest.raises(transport.ModelGatewayError, match="execution_required"):
                transport.admitted_post(lambda: pytest.fail("bypass"), "https://p.invalid/chat/completions", json={})
        finally:
            EXECUTION_SCOPE.reset(token)


def test_quota_rejection_is_stable_and_not_automatically_retried(monkeypatch):
    session = Session(); session.reply.status_code = 429
    session.reply.json = lambda: {"code": "model_tokens_exhausted"}
    monkeypatch.setattr(transport.requests, "Session", lambda: session)
    with bound(monkeypatch):
        with pytest.raises(transport.ModelGatewayError, match="model_tokens_exhausted"):
            transport.gateway_post("https://p.invalid/chat/completions", json={})
    assert len(session.calls) == 1 and session.closed


def test_uncertain_local_transport_does_not_trigger_a_direct_retry(monkeypatch):
    session = Session()
    def timeout(*args, **kwargs):
        session.calls.append((args, kwargs))
        raise transport.requests.Timeout()
    session.post = timeout
    monkeypatch.setattr(transport.requests, "Session", lambda: session)
    with bound(monkeypatch):
        with pytest.raises(transport.ModelGatewayError, match="transport_uncertain"):
            transport.gateway_json_request(Request("https://p.invalid/chat/completions", data=b"{}"))
    assert len(session.calls) == 1


def test_performance_profile_still_blocks_real_generation_before_gateway(monkeypatch):
    monkeypatch.setenv("PERFORMANCE_TEST_ENABLED", "true")
    with pytest.raises(Exception, match="real_model_calls_disabled"):
        transport.admitted_post(lambda: pytest.fail("model called"), "https://p.invalid/chat/completions")


def test_expired_deadline_and_unsupported_native_endpoints_fail_closed(monkeypatch):
    with bound(monkeypatch):
        with pytest.raises(transport.ModelGatewayError, match="endpoint_not_supported"):
            transport.gateway_post("https://p.invalid/native/generate", json={})
        token = RERANK_DEADLINE.set(time.monotonic() - 1)
        try:
            with pytest.raises(transport.ModelGatewayError, match="deadline_exceeded"):
                transport.gateway_post("https://p.invalid/chat/completions", json={})
        finally:
            RERANK_DEADLINE.reset(token)


def test_java_required_gateway_cannot_be_disabled_by_local_switch(monkeypatch):
    from agent.service.backend_authority import MODEL_GATEWAY_REQUIRED
    session = Session()
    monkeypatch.setattr(transport.requests, "Session", lambda: session)
    with bound(monkeypatch):
        monkeypatch.setenv("MODEL_GATEWAY_ENABLED", "false")
        token = MODEL_GATEWAY_REQUIRED.set(True)
        try:
            transport.admitted_post(lambda *_a, **_k: pytest.fail("gateway bypass"),
                "https://p.invalid/chat/completions", json={}).close()
            assert len(session.calls) == 1
        finally:
            MODEL_GATEWAY_REQUIRED.reset(token)


def test_internal_gateway_requirement_and_actor_context_are_reset():
    import asyncio
    from fastapi import Request
    from agent.api.model_actor import request_model_actor
    from agent.service.backend_authority import MODEL_GATEWAY_REQUIRED
    request = Request({"type": "http", "headers": [(b"x-model-gateway-required", b"true"),
        (b"x-user-id", b"alice"), (b"x-backend-execution-id", b"exec"), (b"x-backend-execution-token", b"secret")]})
    async def exercise():
        dependency = request_model_actor(request)
        await anext(dependency)
        assert MODEL_GATEWAY_REQUIRED.get() and MODEL_ACTOR.get() == "alice"
        await dependency.aclose()
        assert not MODEL_GATEWAY_REQUIRED.get() and MODEL_ACTOR.get() is None and EXECUTION_SCOPE.get() is None
    asyncio.run(exercise())
