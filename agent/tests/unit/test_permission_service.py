"""Java callback failures cannot create grants or anonymous access."""
from types import SimpleNamespace
import pytest
from agent.service.permission_service import PermissionService, PermissionResolutionError
from agent.service.backend_authority import AuthorityError, BackendAuthority, EXECUTION_SCOPE


def test_authority_is_rechecked_and_intersected_with_native_permission():
    calls = []
    class Authority:
        def access(self, user, ids=None):
            calls.append((user,ids))
            return {'policy':'confluence_native','allowed_doc_ids':['local-only','both'], 'role':'admin'}
    service = PermissionService(authority=Authority(), source_provider=SimpleNamespace(filter_allowed=lambda user, ids:[v for v in ids if v=='both']))
    assert service.get_accessible_doc_ids_strict('alice') == ['both']
    assert service.get_accessible_doc_ids_strict('alice') == ['both']
    assert len(calls)==2


def test_backend_outage_and_unknown_identity_fail_closed():
    class Authority:
        def access(self,*args):raise AuthorityError('backend_unavailable')
    service=PermissionService(authority=Authority(),source_provider=object())
    with pytest.raises(PermissionResolutionError):service.get_accessible_doc_ids('alice')
    with pytest.raises(PermissionResolutionError):service.get_accessible_doc_ids('')
    assert not hasattr(service,'_connect')


def test_execution_context_and_service_secret_are_only_http_headers():
    calls=[]
    class Transport:
        def request(self,*args,**kwargs):
            calls.append((args,kwargs))
            return SimpleNamespace(status_code=200,json=lambda:{'policy':'confluence_space_local','sources':{},'allowed_doc_ids':[],'role':'user'})
    authority=BackendAuthority(token='t'*32,transport=Transport())
    token=EXECUTION_SCOPE.set(('execution','server-owned-token'))
    try:authority.access('alice',[])
    finally:EXECUTION_SCOPE.reset(token)
    _,request=calls[0]
    assert request['headers']['X-Backend-Execution-ID']=='execution'
    assert request['json']=={'user_id':'alice','doc_ids':[]}
    assert request['allow_redirects'] is False
    assert EXECUTION_SCOPE.get() is None


def test_callback_cannot_widen_requested_scope():
    transport=SimpleNamespace(request=lambda *a,**k:SimpleNamespace(status_code=200,json=lambda:{'allowed_doc_ids':['other']}))
    with pytest.raises(AuthorityError,match='scope_mismatch'):
        BackendAuthority(token='t'*32,transport=transport).access('alice',['requested'])
