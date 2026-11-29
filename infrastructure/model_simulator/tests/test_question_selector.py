from fastapi.testclient import TestClient
from infrastructure.model_simulator.app import Configuration, create_app
import pytest


def test_selector_requires_auth_and_server_labels():
    client = TestClient(create_app(Configuration(token='s'*32), similarity_groups={'Question one?': 'g', 'A paraphrase?': 'g'}))
    body = dict(query='A paraphrase?', allowed_spaces=[dict(site='example.atlassian.net',space_id='101')], prompt='Test prompt',
        candidates=[dict(id='a'*64, question='Question one?', spaces=[dict(site='example.atlassian.net', space_id='101')])])
    assert client.post('/v1/select-question', json=body).status_code == 401
    headers = {'Authorization': 'Bearer '+'s'*32}
    assert client.post('/v1/select-question', headers=headers, json=body).json()['selected_id'] == 'a'*64
    assert client.post('/v1/select-question', headers=headers, json={**body, 'query': '[similar:g] unmarked'}).json()['selected_id'] is None
    assert client.post('/v1/select-question', headers=headers, json={**body, 'group': 'g'}).status_code == 422
    assert client.post('/v1/select-question', headers=headers, json={**body, 'candidates': body['candidates']*21}).status_code == 422


@pytest.mark.parametrize('allowed,site,space,expected',[
    (['101'],'company.invalid','202',False), (['101'],'company.invalid','101',True),
    (['101','202'],'company.invalid','202',True), ([], 'company.invalid','101',False),
    (['101'],'another.invalid','101',False)])
def test_selector_uses_explicit_space_ids_even_for_all_spaces(allowed,site,space,expected):
    client=TestClient(create_app(Configuration(token='s'*32),similarity_groups={'Original?':'g','Paraphrase?':'g'}))
    body=dict(query='Paraphrase?',allowed_spaces=[dict(site='company.invalid',space_id=id) for id in allowed],prompt='Enforce server policy',
        candidates=[dict(id='a'*64,question='Original?',spaces=[dict(site=site,space_id=space)])])
    response=client.post('/v1/select-question',headers={'Authorization':'Bearer '+'s'*32},json=body)
    assert response.status_code==200
    assert (response.json()['selected_id']=='a'*64) is expected
