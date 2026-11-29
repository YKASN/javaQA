import csv
import json
from pathlib import Path
import xml.etree.ElementTree as ET

import pytest
from build_plan import enterprise_plan
import enterprise
import run


def write_rows(tmp_path, rows):
    path=tmp_path/'test.jtl'
    fields=sorted({k for r in rows for k in r})
    with path.open('w',newline='',encoding='utf-8') as stream:
        writer=csv.DictWriter(stream,fieldnames=fields);writer.writeheader();writer.writerows(rows)
    return path


def row(start=1000,slot=0,elapsed=3500,success='true'):
    return dict(label='probe',timeStamp=start,elapsed=elapsed,perf_employee_slot=slot,success=success,perf_outcome='success')


def test_independent_plans_have_no_shared_login_or_cookie_manager():
    for model in ('closed','arrival','burst'):
        for track in ('retrieval','chat-read'):
            data=enterprise_plan(model,track)
            assert (Path(run.HERE)/f'enterprise-{model}-{track}.jmx').read_bytes()==data
            assert b'/api/auth/dev-login' not in data and b'CookieManager' not in data and b'teardown/logout' not in data
            root=ET.fromstring(data)
            assert len(root.findall(".//JSR223Sampler[@testname='load/clock']"))==1
            sampler=root.find('.//HTTPSamplerProxy')
            assert sampler.find('elementProp/collectionProp').get('name')=='Arguments.arguments'
            assert sampler.find("stringProp[@name='HTTPSampler.method']").text == ('GET' if track=='chat-read' else 'POST')
            if track=='chat-read':assert b'check_chat.groovy' in data and b'${enterprise_chat}' in data


@pytest.mark.parametrize('stages',[
    [],[dict(name='bad) rate(10000/sec)',rate=1,seconds=10)],
    [dict(name='burst',rate=float('nan'),seconds=10)],
    [dict(name='burst',rate=True,seconds=10)],
    [dict(name='burst',rate=1,seconds=True)],
    [dict(name='burst',rate=1,seconds=10,script='bad')],
    [dict(name='same',rate=1,seconds=10)]*2])
def test_untrusted_stages_cannot_inject_schedule_or_remove_bounds(tmp_path,stages):
    path=tmp_path/'stages.json';path.write_text(json.dumps(stages))
    with pytest.raises(ValueError):enterprise.stages_from_file(path)


def test_burst_count_drain_and_identity_accounting(tmp_path):
    rows=[dict(label='load/clock',timeStamp=1000,elapsed=2,success='true')]
    rows += [row(start=1100+i*1000,slot=i%2) for i in range(5)]
    path=write_rows(tmp_path,rows)
    value=enterprise.timeline(path,[dict(name='burst',rate=1,seconds=5)],2,2,'burst',5,run.percentiles)
    assert value['gate_failures']==[]
    assert [e['requests'] for e in value['employees']]==[3,2]
    assert value['client_peak_inflight']==4
    assert value['drain_after_injection_seconds']==2.6
    assert sum(r['starts'] for r in value['per_second'])==5
    assert value['per_second'][-1]['client_inflight_end']==0
    assert 'drain_deadline_exceeded' in enterprise.timeline(path,[dict(name='burst',rate=1,seconds=5)],2,2,'burst',1,run.percentiles)['gate_failures']


def test_hotspot_has_intentionally_skewed_assignment_and_keeps_rejections_separate(tmp_path):
    rows=[dict(label='load/clock',timeStamp=1000,elapsed=1,success='true')]
    for i,slot in enumerate([0,1,0,2,0,3,0,1]):
        value=row(start=1100+i*1000,slot=slot,elapsed=10)
        if i==0:value.update(success='false',perf_outcome='overload_rejected',responseCode='429',perf_error_code='model_user_limit')
        if i==2:value.update(success='false',perf_outcome='overload_rejected',responseCode='429',perf_error_code='unknown_limit')
        rows.append(value)
    path=write_rows(tmp_path,rows)
    detail=enterprise.timeline(path,[dict(name='surge',rate=1,seconds=8)],4,1,'burst',3,run.percentiles,'hotspot')
    assert detail['gate_failures']==[]
    assert [r['requests'] for r in detail['employees']]==[4,2,1,1]
    assert detail['employees'][0]['successes']==2
    assert detail['employees'][0]['rejected']==1
    assert detail['employees'][0]['unexpected_failures']==1
    assert detail['employee_assignment_jain_index']<1
    assert 'round_robin_assignment_mismatch' in enterprise.timeline(path,[],4,1,'arrival',3,run.percentiles)['gate_failures']


def test_hotspot_missing_non_hot_employee_assignment_fails(tmp_path):
    rows=[dict(label='load/clock',timeStamp=1000,elapsed=1,success='true')]+[row(start=1100+i,slot=0,elapsed=1) for i in range(10)]
    value=enterprise.timeline(write_rows(tmp_path,rows),[],4,1,'arrival',3,run.percentiles,'hotspot')
    assert 'hotspot_assignment_mismatch' in value['gate_failures']


def test_missing_employee_clock_and_late_injection_cannot_pass(tmp_path):
    path=write_rows(tmp_path,[row(start=1000,slot=7),row(start=12000,slot=0)])
    failures=enterprise.timeline(path,[dict(name='steady',rate=1,seconds=5)],2,1,'arrival',2,run.percentiles)['gate_failures']
    assert {'missing_load_clock','invalid_employee_slot','arrival_start_after_injection_deadline','drain_deadline_exceeded'} <= set(failures)
    path=write_rows(tmp_path,[dict(label='load/clock',timeStamp=1000,elapsed=2500,success='true'),row()])
    assert 'load_clock_setup_exceeded_2s' in enterprise.timeline(path,[],2,1,'closed',15,run.percentiles)['gate_failures']


def test_business_latency_has_no_invented_generation_timings(tmp_path):
    path=write_rows(tmp_path,[row(elapsed=10),row(start=1010,slot=1,elapsed=20)])
    result=run.analyze(path,'closed',2,'chat-read')
    assert result['gate_failures']==[]
    assert result['profile']=='java-owned-chat-read'
    assert set(result['latency_success_only_ms'])=={'client_e2e_ms'}


def test_identity_duplicates_and_impersonation_fail_preflight(tmp_path,monkeypatch):
    people=[dict(user_id='employee-a',session='session-a',csrf='csrf-a',chat_id='chat-a'),dict(user_id='employee-b',session='session-b',csrf='csrf-b',chat_id='chat-b')]
    class Response:
        status_code=200
        def __init__(self,value):self.value=value
        def json(self):return self.value
    class Client:
        def __init__(self):self.cookies={}
        def __enter__(self):return self
        def __exit__(self,*args):pass
        def get(self,url,**kwargs):
            letter=self.cookies['JAVAQA_SESSION'][-1]
            return Response({'user':{'id':'employee-'+letter}} if url.endswith('/session') else {'id':'chat-'+letter,'isOwner':True,'visibility':'private'})
    monkeypatch.setattr(enterprise.requests,'Session',Client)
    path=tmp_path/'private.json';path.write_text(json.dumps(people))
    got,fingerprint=enterprise.identities(path,'http://127.0.0.1:1')
    assert len(got)==2 and len(fingerprint)==64
    people[1]['session']='session-a';path.write_text(json.dumps(people))
    with pytest.raises(ValueError,match='Duplicate'):enterprise.identities(path,'http://127.0.0.1:1')
    people[1]['session']='session-b';people[1]['user_id']='impersonated';path.write_text(json.dumps(people))
    with pytest.raises(ValueError,match='preflight'):enterprise.identities(path,'http://127.0.0.1:1')
