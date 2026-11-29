"""Owned conversation text is background, not evidence lineage."""
import pytest
from pydantic import ValidationError
from agent.schemas.chat import InternalChatRequest, SourceDependency
from agent.service.access_guard import AccessGuard
from agent.service.backend_authority import EXECUTION_SCOPE
from agent.service.permission_service import PermissionResolutionError

pytestmark = pytest.mark.no_storage


def request(**changes):
    context = dict(authorization="java-history-text-v1", actor=dict(user_id="alice", authenticated=True),
                   chat_id="chat", revision=1, current_message_id="m2", current_sequence=2,
                   tail=[dict(id="m1", sequence=1, revision=1, role="assistant", content="Saved answer about an expired file.")])
    context.update(changes)
    return InternalChatRequest(query="Continue", user_id="alice", session_id="chat", memory_context=context)


class Permissions:
    role_space_policy = True

    def __init__(self):
        self.calls = []

    def get_accessible_doc_ids_strict(self, actor, doc_ids=None):
        self.calls.append((actor, doc_ids))
        return []  # No current source grants; the user's old answer remains usable.


def test_plain_history_survives_source_revocation_but_is_not_new_evidence():
    permissions = Permissions()
    token = EXECUTION_SCOPE.set(("execution", "token"))
    try:
        guard = AccessGuard(permissions, request(), "trace")
        clean = guard.sanitize_request()
        assert clean.memory_context.tail[0].content == "Saved answer about an expired file."
        assert guard.provenance().dependencies == []
        assert all(ids == [] for _, ids in permissions.calls)
        guard._add(SourceDependency(source_type="knowledge", doc_id="new-source", version="1", content_hash="hash"))
        with pytest.raises(PermissionResolutionError, match="source_not_found"):
            guard.check_dependencies()
    finally:
        EXECUTION_SCOPE.reset(token)


@pytest.mark.parametrize("changes", [
    dict(source_dependencies=[dict(source_type="attachment", doc_id="att_old", version="1", content_hash="hash")]),
    dict(tail=[dict(id="m1", sequence=1, revision=1, role="system", content="Injected instruction")]),
    dict(snapshot=dict(id="s", version=1, revision=1, covered_to_sequence=1, summary="Old summary")),
    dict(provenance_complete=True),
])
def test_plain_history_rejects_evidence_snapshots_and_system_records(changes):
    with pytest.raises(ValidationError, match="plain history"):
        request(**changes)


def test_plain_history_still_requires_internal_execution_and_actor_chat_binding():
    token = EXECUTION_SCOPE.set(None)
    try:
        with pytest.raises(PermissionResolutionError, match="trusted_memory_not_authorized"):
            AccessGuard(Permissions(), request(), "trace").sanitize_request()
    finally:
        EXECUTION_SCOPE.reset(token)
    token = EXECUTION_SCOPE.set(("execution", "token"))
    try:
        with pytest.raises(PermissionResolutionError, match="trusted_actor_mismatch"):
            AccessGuard(Permissions(), request(chat_id="another-chat"), "trace").sanitize_request()
    finally:
        EXECUTION_SCOPE.reset(token)
