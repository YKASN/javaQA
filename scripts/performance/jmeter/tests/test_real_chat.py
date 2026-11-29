import json
import sys
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from real_chat import classify


def response(*frames,done=True):
    return ''.join('data: '+json.dumps(x)+'\n\n' for x in frames)+('data: [DONE]\n\n' if done else '')


GOOD=[{'type':'text-delta','delta':'Actual answer [1]'}, {'type':'tool-output-available','output':[{'doc_id':'doc'}]},
      {'type':'data-evidence-provenance','data':{'complete':True}}, {'type':'finish'}]


def test_success_requires_finished_bound_answer():
    assert classify(response(*GOOD))
    assert not classify(response(*GOOD,done=False))
    assert not classify(response(*GOOD[:-1]))


def test_http_200_error_or_no_context_is_not_success():
    for frame in ({'type':'error','errorText':'answer_rejected'}, {'type':'data-answer-status','data':{'status':'no_relevant_context'}}):
        assert not classify(response(*GOOD,frame))


def test_empty_or_unbound_answers_and_malformed_frames_fail():
    assert not classify(response(*[x for x in GOOD if x['type']!='tool-output-available']))
    assert not classify(response(*[x for x in GOOD if x['type']!='text-delta']))
    assert not classify('data: malformed\n\ndata: [DONE]\n\n')


def test_relaxed_mode_still_requires_completion_provenance_and_no_errors():
    frames=[x for x in GOOD if x['type']!='tool-output-available']
    assert classify(response(*frames),relaxed=True)
    assert not classify(response(*frames,{'type':'error','errorText':'failed'}),relaxed=True)
    assert not classify(response(*frames,done=False),relaxed=True)
    assert not classify(response(*[x for x in frames if x['type']!='data-evidence-provenance']),relaxed=True)


def test_persistent_chat_plan_uses_explicit_sequenced_prepare_script(tmp_path):
    from argparse import Namespace
    import xml.etree.ElementTree as ET
    from real_chat import plan
    args=Namespace(model='closed',users=2,loops=10,base_url='http://127.0.0.1:28110',timeout_seconds=240,reuse_chats=True)
    target=tmp_path/'persistent.jmx';plan(args,target)
    paths=[p.text for p in ET.parse(target).findall('.//stringProp[@name="filename"]')]
    assert any(p.endswith('real_chat_reuse_prepare.groovy') for p in paths)
    assert any(p.endswith('real_chat_check.groovy') for p in paths)
    args.reuse_chats=False;plan(args,target)
    paths=[p.text for p in ET.parse(target).findall('.//stringProp[@name="filename"]')]
    assert any(p.endswith('real_chat_prepare.groovy') for p in paths)
    assert not any(p.endswith('real_chat_reuse_prepare.groovy') for p in paths)
