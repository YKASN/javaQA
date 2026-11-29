"""Compute-only performance contracts. Simulator/cache business tests live in Java."""
import hashlib
import json
from types import SimpleNamespace
import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from agent.api.chat_routes import get_agent
from agent.api.performance_routes import router
from agent.config.settings import settings
from agent.schemas.tool_execution import Evidence
from agent.service.access_guard import CURRENT_ACCESS_GUARD

BODY=dict(user_id='alice',chat_id='chat1',request_id='probe-1',query='When is review due?',top_k=2,weight_mode='fast')


def headers():
    return {'Authorization':'Bearer '+settings.AGENT_API_KEY,'X-Agent-Internal-Token':settings.AGENT_INTERNAL_TOKEN,
        'X-User-ID':'alice','X-Backend-Execution-ID':'exec','X-Backend-Execution-Token':'exec-token'}


@pytest.fixture
def service(monkeypatch):
    monkeypatch.setenv('PERFORMANCE_TEST_ENABLED','true')
    monkeypatch.setattr(settings,'HOST','127.0.0.1')
    monkeypatch.setattr(settings,'AGENT_API_KEY','compute-test')
    monkeypatch.setattr(settings,'AGENT_INTERNAL_TOKEN','internal-compute-test')
    state=dict(allowed=True,empty=False,error='',retrievals=0)
    evidence=Evidence(doc_id='doc1',chunk_id='chunk1',title='Review policy',content='Review is due Friday.',score=1,
        retrieval_query=BODY['query'],retrieval_mode='hybrid',source_version=1,content_hash='a'*64)
    def access(actor,doc_ids=None):return [] if not state['allowed'] or doc_ids==[] else ['doc1']
    permissions=SimpleNamespace(policy='confluence_space_local',get_accessible_doc_ids_strict=access)
    def execute(**kwargs):
        state['retrievals']+=1
        return SimpleNamespace(success=not state['error'],error_code=state['error'],evidence=[] if state['empty'] else [evidence])
    agent=SimpleNamespace(permission_service=permissions,tool_executor=SimpleNamespace(execute=execute),
        fast_pipeline=SimpleNamespace(llm=SimpleNamespace(prepare_chat_payload=lambda messages,**kwargs:dict(messages=messages,**kwargs))))
    app=FastAPI();app.include_router(router,prefix='/api/internal');app.dependency_overrides[get_agent]=lambda:agent
    return TestClient(app),state,evidence


def test_retrieval_returns_bound_evidence_and_numeric_observations_without_generation(service):
    client,state,evidence=service
    response=client.post('/api/internal/performance/retrieve',headers=headers(),json=BODY)
    assert response.status_code==200,response.text
    value=response.json();assert value['generation_called'] is False
    assert value['top_k_sha256']==hashlib.sha256(json.dumps(value['evidence'],sort_keys=True,ensure_ascii=False,separators=(',',':')).encode()).hexdigest()
    assert value['evidence'][0]['content']==evidence.content
    assert value['evidence_provenance']['dependencies'][0]['doc_id']=='doc1'
    assert evidence.content not in str(value['observation']) and BODY['query'] not in str(value['observation'])
    assert CURRENT_ACCESS_GUARD.get() is None
    from runtime_support.performance import CURRENT,PARENT
    assert CURRENT.get() is None and PARENT.get() is None


def test_authorized_provided_evidence_skips_search_and_is_rechecked(service):
    client,state,evidence=service
    body={**BODY,'top_k':5,'provided_evidence':[evidence.model_dump(mode='json')]}
    assert client.post('/api/internal/performance/retrieve',headers=headers(),json=body).status_code==200
    assert state['retrievals']==0
    state['allowed']=False
    assert client.post('/api/internal/performance/retrieve',headers=headers(),json=body).status_code==404


def test_profile_auth_execution_empty_failure_and_old_route(service,monkeypatch):
    client,state,_=service
    assert client.post('/api/internal/performance/ask',headers=headers(),json=BODY).status_code==410
    assert client.post('/api/internal/performance/retrieve',headers=headers(),json={**BODY,'user_id':'bob'}).status_code==403
    no_execution={k:v for k,v in headers().items() if not k.startswith('X-Backend-')}
    assert client.post('/api/internal/performance/retrieve',headers=no_execution,json=BODY).status_code==403
    state['empty']=True
    assert client.post('/api/internal/performance/retrieve',headers=headers(),json=BODY).json()['status']=='no_context'
    for code,status in [('tool_capacity_exhausted',429),('embedding_capacity_exhausted',429),('other',503)]:
        state['error']=code
        assert client.post('/api/internal/performance/retrieve',headers=headers(),json=BODY).status_code==status
    monkeypatch.setenv('PERFORMANCE_TEST_ENABLED','false')
    assert client.post('/api/internal/performance/retrieve',headers=headers(),json=BODY).status_code==404


def test_preparation_serializes_model_payload_without_generation(service):
    client,state,_=service
    response=client.post('/api/internal/performance/retrieve',headers=headers(),json={**BODY,'preparation_only':True})
    assert response.status_code==200,response.text
    value=response.json();assert value['test_boundary']=='generation_payload_ready'
    assert value['payload_bytes']>0 and value['generation_called'] is False
    assert 'messages' not in value and 'payload' not in value


def test_performance_profile_blocks_real_model_transports(monkeypatch):
    from agent.llm.transport import admitted_post
    from agent.llm.llm_client import LLMClient
    from agent.errors.exceptions import LLMError
    from urllib.request import Request
    monkeypatch.setenv('PERFORMANCE_TEST_ENABLED','true')
    def forbidden(*args,**kwargs):raise AssertionError('Real model HTTP must never be called')
    with pytest.raises(LLMError,match='real_model_calls_disabled'):admitted_post(forbidden,'https://provider.invalid/chat/completions')
    with pytest.raises(LLMError,match='real_model_calls_disabled'):LLMClient._request_json(Request('https://provider.invalid/chat/completions'))
