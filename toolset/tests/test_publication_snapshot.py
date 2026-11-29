from backend_data import documents, vectors, lexical
from runtime_support.search_scope import SEARCH_BUILDS, SEARCH_DOCUMENTS
from backend_data.documents import load_document as java_load_document


def test_vector_snapshot_is_forwarded_before_server_topk(monkeypatch):
    calls = []
    monkeypatch.setattr(vectors, 'actor', lambda: 'alice')
    monkeypatch.setattr(vectors, 'request', lambda *a, **kw: calls.append(kw['body']) or {'rows': []})
    token = SEARCH_BUILDS.set({'doc-a': 'bld_complete'})
    try:
        vectors.MilvusStore().search_similar([1.0, 0.0], top_k=5, doc_ids_filter=['doc-a'])
        assert calls[0]['builds'] == {'doc-a': 'bld_complete'}
        assert calls[0]['filters']['doc_ids'] == ['doc-a']
    finally:
        SEARCH_BUILDS.reset(token)


def test_document_and_lexical_pages_use_same_request_snapshot(monkeypatch):
    monkeypatch.setattr(documents, 'actor', lambda: 'alice')
    calls = []
    def rpc(method, path, **kw):
        calls.append((method, path, kw))
        if method == 'GET':
            return {'document': {'doc_id': 'doc-a'}}
        return {'rows': [{'doc_id': 'doc-a', 'chunk_id': 'c1'}], 'after_doc': 'doc-a', 'after_chunk': 'c1', 'done': True}
    monkeypatch.setattr(documents, 'request', rpc)
    a, b = SEARCH_BUILDS.set({'doc-a': 'bld_old_complete'}), SEARCH_DOCUMENTS.set(('doc-a',))
    try:
        java_load_document('doc-a')
        rows, key = documents.lexical_snapshot()
        assert calls[0][2]['params']['build_id'] == 'bld_old_complete'
        assert calls[1][2]['body']['builds'] == {'doc-a': 'bld_old_complete'}
        assert key == (('doc-a', 'bld_old_complete'),)
        assert len(rows) == 1
    finally:
        SEARCH_BUILDS.reset(a)
        SEARCH_DOCUMENTS.reset(b)
