import pytest
from pipeline.async_compute import document
from models.document import Document


def sample():
    return Document(doc_id='async-source', title='Operations handbook', space='RAG',
                    content='# Weekly report\n\nEmployees submit the weekly report every Friday.\n',
                    address='', last_updated='2026-10-29', version_id='v1',
                    source_url='https://example.atlassian.net/wiki/pages/123',
                    metadata={'space_id': '1867781'}).model_dump(mode='json')


def test_document_computation_is_pure_and_returns_aligned_complete_artifacts(monkeypatch):
    import backend_data.client
    monkeypatch.setattr(backend_data.client, 'request', lambda *a, **k: pytest.fail('compute must not write storage'))
    calls = []
    def embed(texts):
        calls.append(list(texts))
        return [[1.0, 0.0] for _ in texts]
    result = document({'document': sample(), 'chunk_size': 512, 'overlap': 32}, embed=embed)
    assert result['document']['doc_id'] == 'async-source'
    assert len(result['lexical_rows']) == len(result['evidence']) == len(result['document']['chunks']) > 0
    assert {r['chunk_id'] for r in result['lexical_rows']} == {r['chunk_id'] for r in result['evidence']}
    assert all(r['doc_id'] == 'async-source' and r['embedding'] == [1.0, 0.0] for r in result['evidence'])
    assert calls


@pytest.mark.parametrize('size,overlap', [(1, 0), (512, 512), (9000, 10), (512, -1)])
def test_invalid_chunk_budget_is_rejected(size, overlap):
    with pytest.raises(ValueError, match='invalid_chunk_budget'):
        document({'document': sample(), 'chunk_size': size, 'overlap': overlap}, embed=lambda t: [])


def test_background_protocol_rejects_attachment_kind():
    import json
    import os
    from pathlib import Path
    import subprocess
    import sys
    root = Path(__file__).resolve().parents[2]
    env = os.environ.copy()
    env['PYTHONPATH'] = os.pathsep.join(str(root/p) for p in ('data-pipeline', 'toolset', 'agent', '.'))
    result = subprocess.run([sys.executable, '-m', 'pipeline.async_compute'],
                            input=json.dumps({'kind': 'ATTACHMENT', 'input': {}}).encode(),
                            capture_output=True, env=env, cwd=root, timeout=30)
    assert result.returncode != 0
    assert b'document_jobs_only' in result.stderr


def test_background_host_no_longer_exposes_attachment_route():
    import importlib.util
    from pathlib import Path
    from fastapi.testclient import TestClient
    host = Path(__file__).resolve().parents[2] / 'scripts/async_compute_service.py'
    spec = importlib.util.spec_from_file_location('document_compute_host_test', host)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    with TestClient(module.app) as client:
        assert client.post('/attachments/att_' + 'a'*32, content=b'private text').status_code == 404
