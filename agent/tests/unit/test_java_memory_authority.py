"""Java selects reusable Memory; Python rechecks aggregate sources at model use."""
import pytest

from agent.schemas.chat import InternalChatRequest
from agent.service.access_guard import AccessGuard
from agent.service.backend_authority import EXECUTION_SCOPE
from agent.service.permission_service import PermissionResolutionError

pytestmark = pytest.mark.no_storage


class Permissions:
    role_space_policy = True

    def __init__(self):
        self.calls = []
        self.allowed = True

    def get_accessible_doc_ids_strict(self, actor, doc_ids=None):
        self.calls.append((actor, doc_ids))
        return list(doc_ids or []) if self.allowed else []


def request(**changes):
    context = dict(authorization="java-verified-v1", actor=dict(user_id="alice", authenticated=True),
                   chat_id="chat", revision=1, current_message_id="m2", current_sequence=2,
                   provenance_complete=True, tail=[dict(id="m1", sequence=1, revision=1,
                   role="assistant", content="Saved evidence", provenance_complete=True,
                   source_dependencies=[dict(source_type="knowledge", doc_id="doc1",
                                             version="old", content_hash="old")])])
    context.update(changes)
    return InternalChatRequest(query="Continue", user_id="alice", session_id="chat", memory_context=context)


def test_java_selection_preserved_but_model_use_rechecks_one_batch():
    permissions = Permissions()
    guard = AccessGuard(permissions, request(), "trace")
    token = EXECUTION_SCOPE.set(("execution", "token"))
    try:
        sanitized = guard.sanitize_request()
        assert len(sanitized.memory_context.tail) == 1
        assert permissions.calls == [("alice", [])]
        guard.check_dependencies()
        assert permissions.calls[-1] == ("alice", ["doc1"])
        permissions.allowed = False
        with pytest.raises(PermissionResolutionError, match="source_not_found"):
            guard.check_dependencies()
    finally:
        EXECUTION_SCOPE.reset(token)


@pytest.mark.parametrize("changes", [{"provenance_complete": False}, {"authorization": None}])
def test_untrusted_or_incomplete_memory_is_rejected(changes):
    token = EXECUTION_SCOPE.set(("execution", "token"))
    try:
        with pytest.raises(PermissionResolutionError):
            AccessGuard(Permissions(), request(**changes), "trace").sanitize_request()
    finally:
        EXECUTION_SCOPE.reset(token)


def test_java_marker_requires_internal_execution():
    token = EXECUTION_SCOPE.set(None)
    try:
        with pytest.raises(PermissionResolutionError, match="trusted_memory_not_authorized"):
            AccessGuard(Permissions(), request(), "trace").sanitize_request()
    finally:
        EXECUTION_SCOPE.reset(token)
