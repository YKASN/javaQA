"""Retired source selectors must not restore removed execution capabilities."""
import pytest
from pydantic import ValidationError

from agent.schemas.chat import InternalChatRequest
from agent.schemas.query_plan import SourceIntent


def test_internal_chat_rejects_retired_personal_source_and_context():
    envelope = dict(query="Question", user_id="alice", session_id="chat",
                    memory_context=dict(actor=dict(user_id="alice", authenticated=True),
                                        chat_id="chat", revision=1, current_message_id="msg",
                                        current_sequence=1, tail=[]))
    for extra in [dict(retrieval_sources=["personal_library"]),
                  dict(personal_library_context=dict(owner_user_id="alice", knowledge_base_id="kb", access_token="0" * 64))]:
        with pytest.raises(ValidationError):
            InternalChatRequest(**envelope, **extra)
    with pytest.raises(ValidationError):
        SourceIntent(sources=["personal_library"])
