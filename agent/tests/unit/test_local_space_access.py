from types import SimpleNamespace
import pytest
from agent.service.permission_service import PermissionService, PermissionResolutionError
from agent.service.source_access import SourceAccessProvider
from agent.service.access_guard import AccessGuard
from agent.schemas.chat import ChatRequest, SourceDependency
from runtime_support.source_catalog import confluence_snapshot


def service(monkeypatch):
    monkeypatch.setenv('CONFLUENCE_AUTH_ENV_FILE', 'does-not-exist.env')
    monkeypatch.setenv('CONFLUENCE_ACCOUNT_BINDINGS', 'invalid-native-config')
    document = dict(doc_id='doc1', content='Authorized original evidence.', source_version=1,
                    source_url='https://example.atlassian.net/wiki/spaces/A/pages/123/Policy',
                    metadata={'space_id':'101','source_type':'confluence_cloud'})
    record = confluence_snapshot(document);record.pop('doc_id')
    state = dict(allowed=True, record=record, calls=0)
    class Authority:
        def search_scope(self, actor, doc_ids=None):
            result = self.access(actor, doc_ids)
            return dict(policy='confluence_space_local',scope_type='space_ids',
                allowed_doc_ids=result['allowed_doc_ids'],spaces=[dict(site='example.atlassian.net',space_id='101')])
        def access(self, actor, doc_ids=None):
            state['calls'] += 1
            ids = ['doc1'] if state['allowed'] and doc_ids != [] else []
            return dict(policy='confluence_space_local', allowed_doc_ids=ids,
                        sources={id:dict(state['record']) for id in ids}, role='user')
    provider = SourceAccessProvider(mode='confluence_space_local', document_loader=lambda id:document)
    provider.transport = SimpleNamespace(post=lambda *a,**k:pytest.fail('Native permission HTTP must not run'))
    return PermissionService(authority=Authority(), source_provider=provider), state, document


def test_search_preparation_uses_java_metadata_without_loading_all_documents(monkeypatch):
    permissions,state,_=service(monkeypatch)
    permissions.source_provider.document_loader=lambda _:pytest.fail('Preparation must not read source bodies')
    guard=AccessGuard(permissions,ChatRequest(query='What is documented?',user_id='alice',session_id='chat'),'scope')
    assert guard.prepare_tool('search_documents',{'query':'What is documented?'})['filters']['doc_ids']==['doc1']
    state['allowed']=False
    assert guard.prepare_tool('search_documents',{'query':'What is documented?'})['filters']['doc_ids']==[]


def test_local_space_access_ignores_native_credentials_and_rechecks_each_boundary(monkeypatch):
    permissions, state, document = service(monkeypatch)
    assert permissions.get_accessible_doc_ids_strict('alice') == ['doc1']
    assert permissions.get_accessible_doc_ids_strict('alice') == ['doc1']
    assert state['calls'] == 2
    guard = AccessGuard(permissions, ChatRequest(query='What is authorized?',user_id='alice',session_id='chat'),'test')
    guard._add(SourceDependency(source_type='knowledge',doc_id='doc1',version='1',content_hash=state['record']['content_hash']))
    guard.check_dependencies()
    state['allowed'] = False
    with pytest.raises(PermissionResolutionError):guard.check_dependencies()


@pytest.mark.parametrize('field,value',[('source_version','2'),('content_hash','0'*64)])
def test_document_update_does_not_change_role_authorization(monkeypatch,field,value):
    permissions,state,document=service(monkeypatch);state['record'][field]=value
    permissions.source_provider.document_loader=lambda _:pytest.fail('Authorization must not read document')
    guard=AccessGuard(permissions,ChatRequest(query='Question',user_id='alice',session_id='chat'),'role')
    guard.capture_tool('search_documents', {'items':[dict(doc_id='doc1',chunk_text='Old returned content',source_version='1',content_hash='a'*64)]}, [])
    guard.check_dependencies()
    state['allowed']=False
    with pytest.raises(PermissionResolutionError):guard.check_dependencies()


def test_default_permission_provider_is_space_local_even_with_old_native_environment(monkeypatch):
    monkeypatch.setenv('SOURCE_ACCESS_MODE','native')
    monkeypatch.setenv('CONFLUENCE_AUTH_ENV_FILE','missing-native-secret.env')
    permissions=PermissionService(authority=object())
    assert permissions.source_provider.mode=='confluence_space_local'


def test_enterprise_source_read_ignores_old_expected_version_but_rechecks_access(monkeypatch):
    from fastapi import HTTPException, Response
    from agent.api.access_routes import document_source
    permissions,state,document=service(monkeypatch)
    agent=SimpleNamespace(permission_service=permissions)
    returned=document_source('doc1',Response(),expected_version='older',expected_hash='old-hash',user_id='alice',agent=agent)
    assert returned['content']==document['content']
    assert state['calls']==2
    state['allowed']=False
    with pytest.raises(HTTPException) as error:
        document_source('doc1',Response(),user_id='alice',agent=agent)
    assert error.value.status_code==404


def test_historical_source_reader_retains_version_rejection():
    from fastapi import HTTPException, Response
    from agent.api.access_routes import document_source
    permissions=SimpleNamespace(role_space_policy=False,
        get_accessible_doc_ids_strict=lambda *a,**k:['doc1'],
        source_provider=SimpleNamespace(_load=lambda _:dict(doc_id='doc1',content='Current body',source_version='2')))
    with pytest.raises(HTTPException) as error:
        document_source('doc1',Response(),expected_version='1',user_id='alice',agent=SimpleNamespace(permission_service=permissions))
    assert error.value.status_code==409
