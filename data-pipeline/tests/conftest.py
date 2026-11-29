import sys
from pathlib import Path

pipeline_dir = Path(__file__).resolve().parent.parent
project_root = pipeline_dir.parent

for folder in [str(pipeline_dir), str(project_root), str(project_root / 'toolset'), str(project_root / 'agent')]:
    if folder not in sys.path:
        sys.path.insert(0, folder)

# Keep repository maintenance scripts ahead of the Agent scripts package.
if str(project_root) in sys.path:
    sys.path.remove(str(project_root))
sys.path.insert(0, str(project_root))


import json
import os
import pytest

@pytest.fixture(autouse=True)
def java_document_rpc_fixture(monkeypatch, tmp_path):
    """Pipeline unit tests inject Java's storage boundary. Files here are isolated test fixtures only."""
    import backend_data.documents as documents
    import backend_data.client as client
    from pipeline.ingestion import batch, publication
    from pipeline.confluence import lifecycle
    def candidates(doc_id):
        return list(tmp_path.rglob(str(doc_id)+'.json'))
    def load(doc_id, **kwargs):
        paths=candidates(doc_id)
        return json.loads(paths[0].read_text(encoding='utf-8')) if paths else None
    def save(doc_id, value):
        paths=candidates(doc_id)
        configured=Path(os.getenv('RESEARCH_DOCUMENTS_DIR', str(tmp_path/'documents'))).resolve()
        directory=configured if configured.is_relative_to(tmp_path) else tmp_path/'documents'
        path=paths[0] if paths else directory/(doc_id+'.json')
        assert path.resolve().is_relative_to(tmp_path.resolve())
        path.parent.mkdir(parents=True,exist_ok=True);path.write_text(json.dumps(value),encoding='utf-8')
    def iterate():
        for path in sorted(tmp_path.rglob('*.json')):
            value=json.loads(path.read_text(encoding='utf-8'))
            if isinstance(value,dict) and value.get('doc_id'):
                yield value
    monkeypatch.setattr(documents,'load_document',load);monkeypatch.setattr(documents,'save_document',save)
    monkeypatch.setattr(documents,'iter_documents',iterate);monkeypatch.setattr(documents,'save_source_input',lambda path:None)
    monkeypatch.setattr(batch,'save_document',save);monkeypatch.setattr(publication,'save_document',save)
    monkeypatch.setattr(lifecycle,'load_document',load);monkeypatch.setattr(lifecycle,'save_document',save);monkeypatch.setattr(lifecycle,'iter_documents',iterate)
    original=client.request
    def rpc(method,path,**kwargs):
        if path=='/internal/python/catalog/deactivate':return {'deactivated':True}
        return original(method,path,**kwargs)
    monkeypatch.setattr(client,'request',rpc)
