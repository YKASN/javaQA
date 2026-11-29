"""Java-owned role/space authorization; enterprise content is not reloaded."""
from runtime_support.performance import observe, span, count
from agent.service.backend_authority import BackendAuthority, AuthorityError
from agent.service.source_access import SourceAccessProvider, SourceAccessError

class PermissionResolutionError(RuntimeError):
    source_access_failure = True
    def __init__(self, code, status_code):
        self.code, self.status_code = code, status_code
        super().__init__(code)

class PermissionService:
    @property
    def role_space_policy(self):
        return self.source_provider.mode == 'confluence_space_local'
    policy = 'confluence_space_local'
    def __init__(self, *, authority=None, source_provider=None):
        self.authority = authority or BackendAuthority()
        self.source_provider = source_provider or SourceAccessProvider(mode='confluence_space_local')
    @observe('acl.java_callback')
    def _access(self, user_id, doc_ids=None):
        if not user_id or not user_id.strip():
            raise PermissionResolutionError("identity_required", 401)
        try:
            return self.authority.access(user_id, doc_ids)
        except AuthorityError as exc:
            raise PermissionResolutionError(exc.code, exc.status_code) from exc
    @observe('acl.java_search_scope')
    def get_searchable_doc_ids_strict(self, user_id, *, doc_ids=None):
        """Java space-ID scope, materialized for legacy indexes; no body scan.

        Candidate/model/release checks use Java space metadata as well.
        Enterprise body versions are intentionally not revalidated.
        """
        if not user_id or not user_id.strip():
            raise PermissionResolutionError('identity_required', 401)
        # Explicit injected historical native providers keep their original,
        # stronger check; production BackendAuthority only accepts local-space.
        if self.source_provider.mode != 'confluence_space_local':
            return self.get_accessible_doc_ids_strict(user_id, doc_ids=doc_ids)
        try:
            scope = self.authority.search_scope(user_id, doc_ids)
        except AuthorityError as exc:
            raise PermissionResolutionError(exc.code, exc.status_code) from exc
        count('acl.scope_spaces', len(scope['spaces']))
        count('acl.scope_documents', len(scope['allowed_doc_ids']))
        from runtime_support.search_scope import SEARCH_DOCUMENTS, SEARCH_BUILDS
        SEARCH_DOCUMENTS.set(tuple(scope['allowed_doc_ids']))
        SEARCH_BUILDS.set(scope.get('builds'))
        return scope['allowed_doc_ids']
    @observe('acl.intersection')
    def get_accessible_doc_ids_strict(self, user_id, *, doc_ids=None):
        result = self._access(user_id, doc_ids)
        try:
            if result.get('policy') == 'confluence_space_local':
                return result['allowed_doc_ids']
            # Explicit legacy policy is supported only by injected historical
            # contract providers. BackendAuthority accepts local-space only.
            if result.get('policy') == 'confluence_native':
                return self.source_provider.filter_allowed(user_id, result['allowed_doc_ids'])
            raise SourceAccessError('source_policy_invalid')
        except SourceAccessError as exc:
            raise PermissionResolutionError(exc.code, exc.status_code) from exc
    def require_active_actor(self, user_id):
        self._access(user_id, [])
    def is_admin(self, user_id):
        return self._access(user_id, []).get("role") == "admin"
    def get_accessible_doc_ids(self, user_id):
        return self.get_accessible_doc_ids_strict(user_id)
    def attachment(self, user_id, chat_id, attachment_id, *, binary=False):
        try:
            return self.authority.attachment(user_id, chat_id, attachment_id, binary=binary)
        except AuthorityError as exc:
            raise PermissionResolutionError(exc.code, exc.status_code) from exc
