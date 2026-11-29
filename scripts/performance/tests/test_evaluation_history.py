import importlib.util
import json
from pathlib import Path
import zipfile
import pytest

spec=importlib.util.spec_from_file_location('evaluation_history',Path(__file__).resolve().parents[1]/'evaluation_history.py')
history=importlib.util.module_from_spec(spec);spec.loader.exec_module(history)


def evidence(tmp_path):
    directory=tmp_path/'artifacts/performance/experiment';directory.mkdir(parents=True)
    (directory/'manifest.json').write_text(json.dumps(dict(started_at_utc='2026-10-25T00:00:00Z',source={'source_sha256':'revision'},workload={'weight_mode':'fast'})))
    (directory/'summary.json').write_text(json.dumps(dict(requests=2,successes=1,gate_failures=['expected_negative'],client_e2e_all_requests_ms={'p95':100})))
    (directory/'results.jtl').write_text('original evidence')
    return directory


def record(root,directory,id='TEST-001'):
    return history.register(evaluation_id=id,label='Expected negative',kind='tooling',
                            outcome='expected-failure',policy='controlled-fixture',change='Check error gate',
                            artifacts=directory,root=root)


def test_freezes_bytes_and_rejects_duplicate_without_overwriting(tmp_path):
    directory=evidence(tmp_path);result=record(tmp_path,directory)
    archive=tmp_path/result['archive']['path'];digest=history.sha256(archive)
    (directory/'results.jtl').write_text('later accidental overwrite')
    with zipfile.ZipFile(archive) as stored:
        assert stored.read('artifacts/performance/experiment/results.jtl')==b'original evidence'
    with pytest.raises(FileExistsError):record(tmp_path,directory)
    assert history.sha256(archive)==digest
    assert result['outcome']=='expected-failure' and result['accepted_successes']==1
    assert result['runs'][0]['gate_failures']==['expected_negative']


def test_incomplete_runs_are_preserved_and_archives_cannot_archive_themselves(tmp_path):
    directory=evidence(tmp_path);(directory/'summary.json').unlink()
    result=record(tmp_path,directory)
    assert result['incomplete_runs']==['experiment'] and result['accepted_requests']==0
    with pytest.raises(ValueError):record(tmp_path,tmp_path/'artifacts/performance/archives','TEST-002')


def test_selected_runs_do_not_absorb_excluded_results(tmp_path):
    directory=evidence(tmp_path)
    (directory/'baseline.json').write_text(json.dumps(dict(runs=[{'name':'other'}],excluded=[{'name':'experiment','reason':'invalid injection'}])))
    result=record(tmp_path,directory)
    assert result['accepted_requests']==0 and result['runs'][0]['selected'] is False
    assert result['exclusions'][0]['reason']=='invalid injection'
    (directory/'baseline.json').write_text(json.dumps(dict(runs=[])))
    empty=record(tmp_path,directory,'TEST-002')
    assert empty['accepted_requests']==0 and empty['runs'][0]['selected'] is False
