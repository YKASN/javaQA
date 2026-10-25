from typing import Optional
from fastapi import APIRouter, Depends, HTTPException
from fastapi.responses import StreamingResponse

from agent.schemas.chat import ChatRequest, ChatResponse
from agent.agent import Agent
from agent.auth import verify_agent_key
from agent.streaming.sse import build_sse_event
from agent.service.permission_service import PermissionResolutionError
from agent.api.model_actor import request_model_actor

router = APIRouter(dependencies=[Depends(request_model_actor)])


_agent_instance: Optional[Agent] = None


from agent.runtime.lifecycle import get_application_container

def get_agent() -> Agent:
    return get_application_container().get_agent()


@router.post("/chat", response_model=ChatResponse)
def chat(
    request: ChatRequest,
    agent: Agent = Depends(get_agent),
    _: None = Depends(verify_agent_key),
) -> ChatResponse:
    try:
        return agent.chat(request)
    except PermissionResolutionError as exc:
        raise HTTPException(exc.status_code, exc.code, headers={"Cache-Control": "no-store"}) from exc


@router.get("/chat/history")
def chat_history(
    limit: int = 50,
    agent: Agent = Depends(get_agent),
    _: None = Depends(verify_agent_key),
) -> list[dict]:
    # Legacy global audit plaintext has neither actor scope nor dependencies.
    # Durable, authenticated Web history is the sole conversation read path.
    raise HTTPException(410, "legacy_history_quarantined", headers={"Cache-Control": "no-store"})



@router.get("/tools")
def list_available_tools(
    agent: Agent = Depends(get_agent),
    _: None = Depends(verify_agent_key),
) -> list[dict]:
    """Returns public metadata for all tools registered with the Agent."""
    return agent.registry.list_tool_metadata()


@router.post("/chat/stream")
def chat_stream(
    request: ChatRequest,
    agent: Agent = Depends(get_agent),
    _: None = Depends(verify_agent_key),
) -> StreamingResponse:
    agent.permission_service.get_accessible_doc_ids_strict(request.user_id or "", doc_ids=[])
    def event_stream():
        try:
            for event_name, event_data in agent.stream_chat(request):
                yield build_sse_event(event_name, event_data)
        except Exception:
            yield build_sse_event("error", {"message": "stream_access_or_model_failed"})

    return StreamingResponse(event_stream(), media_type="text/event-stream", headers={"Cache-Control": "no-store", "X-Accel-Buffering": "no"})
