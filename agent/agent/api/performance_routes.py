"""Performance retrieval/payload computation only; Java owns cache and simulator."""
from __future__ import annotations
import hashlib
import json
import os
import time
from typing import Literal
from uuid import uuid4
from fastapi import APIRouter, Depends, Header, HTTPException
from pydantic import BaseModel, ConfigDict, Field
from runtime_support.performance import CURRENT, PARENT, Observation, span
from agent.api.chat_routes import get_agent
from agent.api.internal_memory_routes import require_agent_internal_token
from agent.api.model_actor import request_model_actor
from agent.auth import verify_agent_key
from agent.config.settings import settings
from agent.schemas.chat import ChatRequest
from agent.schemas.tool_execution import Evidence
from agent.service.access_guard import AccessGuard, CURRENT_ACCESS_GUARD
from agent.service.permission_service import PermissionResolutionError
from agent.service.backend_authority import EXECUTION_SCOPE


def require_performance_profile():
    if os.getenv('PERFORMANCE_TEST_ENABLED','false').lower()!='true':raise HTTPException(404,'not_found')
    if settings.HOST not in {'127.0.0.1','localhost','::1'}:raise HTTPException(503,'performance_profile_requires_loopback')


router=APIRouter(dependencies=[Depends(require_performance_profile),Depends(verify_agent_key),
    Depends(require_agent_internal_token),Depends(request_model_actor)])


class Probe(BaseModel):
    model_config=ConfigDict(extra='forbid')
    user_id:str=Field(min_length=1,max_length=200)
    chat_id:str=Field(min_length=1,max_length=200)
    request_id:str=Field(pattern=r'^[a-zA-Z0-9_-]{1,100}$')
    query:str=Field(min_length=1,max_length=16000)
    top_k:int=Field(default=5,ge=1,le=20)
    weight_mode:Literal['fast']='fast'
    provided_evidence:list[Evidence]|None=Field(default=None,max_length=5)
    preparation_only:bool=False


@router.post('/performance/ask')
def retired_performance_ask():
    raise HTTPException(410,'performance_orchestration_moved_to_java')


@router.post('/performance/retrieve')
def performance_retrieve(body:Probe,user_id:str=Header(alias='X-User-ID'),agent=Depends(get_agent)):
    if EXECUTION_SCOPE.get() is None:raise HTTPException(403,'execution_handle_required')
    if body.user_id!=user_id:raise HTTPException(403,'trusted_actor_mismatch')
    if body.provided_evidence is not None and (body.top_k!=5 or body.preparation_only):
        raise HTTPException(422,'provided_evidence_not_allowed')
    started=time.perf_counter()
    request=ChatRequest(query=body.query,user_id=user_id,session_id=body.chat_id,top_k=body.top_k,
        weight_mode='fast',retrieval_mode='hybrid')
    guard=AccessGuard(agent.permission_service,request,body.request_id)
    scope=CURRENT_ACCESS_GUARD.set(guard)
    observation=Observation();observation_scope=CURRENT.set(observation);parent_scope=PARENT.set(None)
    try:
        with span('phase.sanitize'):guard.sanitize_request()
        if body.provided_evidence is None:
            with span('phase.tool'):
                result=agent.tool_executor.execute(tool_call_id='perf-'+uuid4().hex,tool_name='search_documents',
                    arguments={'query':body.query,'top_k':body.top_k,'mode':'hybrid','filters':{}},
                    trace_id=body.request_id,retrieval_attempt=1,direct_retrieval=True)
            if not result.success:
                code=getattr(result,'error_code','')
                raise HTTPException(429 if code in {'tool_capacity_exhausted','embedding_capacity_exhausted'} else 503,
                    code if code in {'tool_capacity_exhausted','embedding_capacity_exhausted'} else 'performance_retrieval_failed')
            evidence=[item for item in result.evidence if item.score>=settings.MIN_RETRIEVAL_SCORE][:body.top_k]
        else:
            evidence=body.provided_evidence
            if not evidence or any(item.source_type!='knowledge' for item in evidence):raise HTTPException(422,'invalid_provided_evidence')
            with span('phase.provided_evidence'):guard.capture_tool('search_documents',{},evidence)
        # ToolExecutor captures live results too; explicitly capture so custom controlled executors cannot skip provenance.
        with span('phase.pre_transfer'):guard.capture_tool('search_documents',{},evidence)
        values=[item.model_dump(mode='json') for item in evidence]
        digest=hashlib.sha256(json.dumps(values,sort_keys=True,ensure_ascii=False,separators=(',',':')).encode()).hexdigest()
        result=dict(profile='performance-compute-v2',status='success' if evidence else 'no_context',generation_called=False,
            request_id=body.request_id,weight_mode='fast',access_policy=getattr(agent.permission_service,'policy','confluence_space_local'),
            evidence=values,evidence_provenance=guard.provenance().model_dump(mode='json'),top_k_count=len(values),top_k_sha256=digest)
        if body.preparation_only and evidence:
            from agent.chat.fast import FastPipeline
            from agent.memory.coordinator import MemoryView
            with span('phase.payload_prepare'):
                messages=FastPipeline._messages(request,MemoryView(),evidence,[])
                payload=agent.fast_pipeline.llm.prepare_chat_payload(messages,response_format={'type':'json_object'})
                encoded=json.dumps(payload,ensure_ascii=False,allow_nan=False).encode('utf-8')
                result.update(test_boundary='generation_payload_ready',payload_bytes=len(encoded),payload_sha256=hashlib.sha256(encoded).hexdigest())
        result['observation']=observation.snapshot()
        result['timings']={'python_compute_ms':round((time.perf_counter()-started)*1000,3)}
        return result
    except PermissionResolutionError as error:
        raise HTTPException(error.status_code,error.code) from None
    finally:
        PARENT.reset(parent_scope);CURRENT.reset(observation_scope);CURRENT_ACCESS_GUARD.reset(scope)
