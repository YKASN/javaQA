"""Carry an authenticated Java execution handle across computation threads."""
from fastapi import Request, HTTPException
from agent.service.backend_authority import EXECUTION_SCOPE, MODEL_GATEWAY_REQUIRED
from contextvars import ContextVar

MODEL_ACTOR = ContextVar("java_model_actor", default=None)

async def request_model_actor(request: Request):
    from runtime_support.search_scope import SEARCH_DOCUMENTS, SEARCH_BUILDS
    execution = request.headers.get("X-Backend-Execution-ID")
    secret = request.headers.get("X-Backend-Execution-Token")
    if bool(execution) != bool(secret) or (execution and (len(execution) > 200 or len(secret) > 200)):
        raise HTTPException(422, "invalid_execution_handle")
    token = EXECUTION_SCOPE.set((execution, secret) if execution else None)
    actor_token = MODEL_ACTOR.set(request.headers.get("X-User-ID"))
    gateway_token = MODEL_GATEWAY_REQUIRED.set(request.headers.get("X-Model-Gateway-Required") == "true")
    search_token = SEARCH_DOCUMENTS.set(None)
    builds_token = SEARCH_BUILDS.set(None)
    try:
        yield
    finally:
        EXECUTION_SCOPE.reset(token)
        MODEL_ACTOR.reset(actor_token)
        MODEL_GATEWAY_REQUIRED.reset(gateway_token)
        SEARCH_DOCUMENTS.reset(search_token)
        SEARCH_BUILDS.reset(builds_token)
