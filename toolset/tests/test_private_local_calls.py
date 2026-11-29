"""Attachment tools use Java authority, never a co-located business database."""
from types import SimpleNamespace
import pytest
from agent.service.access_guard import CURRENT_ACCESS_GUARD
from tool_layer.attachment_tools import SearchAttachmentsTool


def test_attachment_tool_uses_current_authority_and_does_not_cache_grants():
    calls=[]
    state={"allowed":True}
    def authorize(attachment):
        calls.append(attachment)
        if not state["allowed"]:
            raise RuntimeError("revoked")
        return {"status":"ready","filename":"notes.txt", "items":[{"attachment_id":attachment,"evidence_id":"block1", "content":"Current authority sentinel", "locator":{}}]}
    tool=SearchAttachmentsTool();tool.set_request_context(["att_selected"],["att_selected"])
    token=CURRENT_ACCESS_GUARD.set(SimpleNamespace(_authorize_attachment=authorize))
    try:
        assert tool.execute(query="sentinel")["items"]
        state["allowed"]=False
        with pytest.raises(RuntimeError,match="revoked"):
            tool.execute(query="sentinel")
        assert len(calls)>=2
    finally:
        CURRENT_ACCESS_GUARD.reset(token)
    assert tool.execute(query="sentinel")["error"]=="trusted_attachment_context_required"
