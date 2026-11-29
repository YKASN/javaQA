"""Enterprise candidates use Java metadata, never reread source bodies."""
from types import SimpleNamespace
import pytest
from agent.schemas.chat import ChatRequest
from agent.service.access_guard import AccessGuard
from agent.service.permission_service import PermissionResolutionError

@pytest.mark.parametrize("drift", ["content", "title", "source_version", "content_hash"])
def test_candidates_preserve_returned_metadata_without_loading_bodies(drift):
    allowed = {"one"}
    calls = []
    def access(user, doc_ids=None):
        calls.append(doc_ids)
        return [key for key in (doc_ids or []) if key in allowed]
    def forbidden_load(key):
        raise AssertionError("Enterprise bodies must not be loaded")
    permissions = SimpleNamespace(role_space_policy=True, source_provider=SimpleNamespace(mode="confluence_space_local", _load=forbidden_load), get_accessible_doc_ids_strict=access)
    guard = AccessGuard(permissions, ChatRequest(query="Question", user_id="alice"), "test")
    rows = [dict(doc_id="one", chunk_text="Returned content", title="Saved title", source_version="old", content_hash="old")]
    rows[0][drift] = "Different"
    guard.validate_rerank_candidates("search_documents", rows)
    assert calls == [["one"]]
    assert not guard._dependencies
    guard.capture_tool("search_documents", {"items": rows}, [])
    guard.check_dependencies()
    allowed.clear()
    with pytest.raises(PermissionResolutionError, match="source_not_found"):
        guard.check_dependencies()
