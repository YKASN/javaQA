"""Former Python cache owner replaced by stateless compute input validation."""
import pytest
from pydantic import ValidationError
from agent.api.performance_routes import Probe


def test_compute_input_cannot_supply_cache_policy_or_simulator_destination():
    body=dict(user_id='alice',chat_id='chat',request_id='r1',query='When is review due?')
    for key,value in [('contract','a'*64),('allowed_spaces',[]),('simulator_url','https://external.invalid')]:
        with pytest.raises(ValidationError):Probe.model_validate({**body,key:value})


def test_java_provided_top5_count_is_bounded():
    body=dict(user_id='alice',chat_id='chat',request_id='r1',query='Question')
    with pytest.raises(ValidationError):Probe.model_validate({**body,'provided_evidence':[{}]*6})
