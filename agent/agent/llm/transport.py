"""Compute-only HTTP boundary; task ownership and scheduling belong to Java."""
import os
import json
import time
import uuid
from urllib.parse import urlparse
import requests
from agent.errors.exceptions import LLMError
from agent.service.access_guard import check_model_access


def require_real_model_enabled():
    if os.getenv("PERFORMANCE_TEST_ENABLED", "false").lower() == "true":
        raise LLMError("real_model_calls_disabled_in_performance_profile")


def admitted_post(send, endpoint, **kwargs):
    require_real_model_enabled()
    check_model_access()
    if gateway_enabled():
        return gateway_post(endpoint, **kwargs)
    return send(endpoint, **kwargs)


def gateway_enabled():
    from agent.service.backend_authority import MODEL_GATEWAY_REQUIRED
    return MODEL_GATEWAY_REQUIRED.get() or os.getenv("MODEL_GATEWAY_ENABLED", "false").lower() == "true"


class ModelGatewayError(LLMError):
    """Stable local errors do not trigger hidden requests transport retries."""
    def __init__(self, code, status):
        self.code, self.status_code = code, status
        super().__init__(code)


def gateway_post(endpoint, **kwargs):
    from agent.api.model_actor import MODEL_ACTOR
    from agent.service.backend_authority import EXECUTION_SCOPE, BackendAuthority
    from agent.service.access_guard import CURRENT_ACCESS_GUARD
    from retrieval.reranker import RERANK_DEADLINE
    scope = EXECUTION_SCOPE.get()
    guard = CURRENT_ACCESS_GUARD.get()
    actor = MODEL_ACTOR.get() or (guard.user_id if guard is not None else None)
    secret = os.getenv("MODEL_GATEWAY_TOKEN", "")
    if not scope or not actor or len(secret) < 32:
        raise ModelGatewayError("model_gateway_execution_required", 403)
    if not urlparse(endpoint).path.rstrip("/").endswith("/chat/completions"):
        raise ModelGatewayError("model_gateway_endpoint_not_supported", 422)
    deadline = RERANK_DEADLINE.get()
    remaining = deadline - time.monotonic() if deadline is not None else 0
    if remaining <= 0:
        raise ModelGatewayError("request_deadline_exceeded", 504)
    authority = BackendAuthority()
    if len(authority.token) < 32:
        raise ModelGatewayError("backend_authority_not_configured", 503)
    headers = {"X-Backend-Internal-Token": authority.token, "X-Model-Gateway-Token": secret,
               "X-Backend-Execution-ID": scope[0], "X-Backend-Execution-Token": scope[1],
               "X-User-ID": actor, "X-Model-Attempt-ID": uuid.uuid4().hex}
    session = requests.Session()
    session.trust_env = False
    try:
        response = session.post(authority.base_url + "/internal/python/model/chat/completions",
            json=kwargs.get("json"), headers=headers, timeout=(min(2, remaining), remaining),
            stream=bool(kwargs.get("stream")), allow_redirects=False)
        if response.status_code != 200:
            try:
                code = response.json().get("code", "model_gateway_rejected")
            except (ValueError, AttributeError):
                code = "model_gateway_rejected"
            if not isinstance(code, str) or not code.replace("_", "").isalnum() or len(code) > 100:
                code = "model_gateway_rejected"
            status = response.status_code
            response.close()
            raise ModelGatewayError(code, status)
        close_response = response.close
        def close():
            try:
                close_response()
            finally:
                session.close()
        response.close = close
        if not kwargs.get("stream"):
            session.close()
        return response
    except requests.RequestException as exc:
        session.close()
        raise ModelGatewayError("model_gateway_transport_uncertain", 503) from exc
    except BaseException:
        session.close()
        raise


def gateway_json_request(request):
    response = gateway_post(request.full_url, json=json.loads(request.data or b"{}"))
    try:
        return response.json()
    finally:
        response.close()
