from concurrent.futures import ThreadPoolExecutor
from copy import deepcopy
from threading import Barrier

import pytest

from backend_data import lexical
from backend_data.client import PersistenceUnavailable
from retrieval.bm25_index import BM25Index
from runtime_support.search_scope import SEARCH_DOCUMENTS, SEARCH_BUILDS


@pytest.fixture
def corpus(monkeypatch):
    state = {'revision': 1, 'pages': 0, 'builds': 0, 'rows': [
        {'doc_id': 'public', 'chunk_id': 'p', 'chunk_index': 0, 'text': 'storage settings guide', '_lexical_build_id': 'public'},
        {'doc_id': 'secret', 'chunk_id': 's', 'chunk_index': 0, 'text': 'storage storage storage storage', '_lexical_build_id': 'secret'},
        {'doc_id': 'other', 'chunk_id': 'o', 'chunk_index': 0, 'text': 'network network', '_lexical_build_id': 'other'},
        {'doc_id': 'fourth', 'chunk_id': 'f', 'chunk_index': 0, 'text': 'another topic', '_lexical_build_id': 'fourth'},
        {'doc_id': 'fifth', 'chunk_id': 'v', 'chunk_index': 0, 'text': 'calendar events', '_lexical_build_id': 'fifth'},
    ]}
    monkeypatch.setattr(lexical, '_shared', None)
    monkeypatch.setattr(lexical, 'actor', lambda: 'employee')
    def rpc(method, path, **kw):
        if path.endswith('/revision'):
            return {'revision': state['revision']}
        assert path.endswith('/lexical/shared')
        assert 'doc_ids' not in kw['params']
        state['pages'] += 1
        return {'rows': deepcopy(state['rows']), 'revision': state['revision'], 'done': True}
    monkeypatch.setattr(lexical, 'request', rpc)
    build = BM25Index.build_from_rows
    def counted(self, rows):
        state['builds'] += 1
        return build(self, rows)
    monkeypatch.setattr(BM25Index, 'build_from_rows', counted)
    a, b = SEARCH_DOCUMENTS.set(('public',)), SEARCH_BUILDS.set({'public': 'public'})
    yield state
    SEARCH_DOCUMENTS.reset(a)
    SEARCH_BUILDS.reset(b)


def test_ten_employees_share_one_model_and_permissions_change_without_rebuild(corpus, monkeypatch):
    for turn in range(2):
        for user in range(10):
            monkeypatch.setattr(lexical, 'actor', lambda: str(user))
            doc = 'public' if user % 2 else 'secret'
            SEARCH_DOCUMENTS.set((doc,))
            SEARCH_BUILDS.set({doc: doc})
            assert {r['doc_id'] for r in lexical.index().search('storage')} == {doc}
    assert corpus['builds'] == corpus['pages'] == 1
    view = lexical.index()
    SEARCH_DOCUMENTS.set(())
    assert view.search('storage') == []
    assert view.document_chunks('public') == []
    assert view.chunk_by_id('public', 'p') is None
    assert view.document_titles(['public', 'secret']) == {}
    assert view.chunk_count == 0
    assert corpus['builds'] == 1


def test_scope_filters_before_topk_and_cannot_be_widened(corpus):
    view = lexical.index()
    assert view.chunk_count == 1
    assert view._model.search('storage', top_k=1)[0]['doc_id'] == 'secret'
    assert view.search('storage', top_k=1)[0]['doc_id'] == 'public'
    assert view.search('storage', filters={'doc_ids': ['secret']}) == []
    assert view.search('storage', filters={'doc_ids': []}) == []
    assert view.chunk_by_id('secret', 's') is None
    assert view.document_chunks('secret') == []
    assert view.document_titles(['secret']) == {}
    SEARCH_DOCUMENTS.set(None)
    with pytest.raises(RuntimeError, match='java_search_scope_required'):
        view.search('storage')


def test_publication_replaces_model_without_mutating_inflight_view(corpus):
    old = lexical.index()
    corpus['revision'] = 2
    corpus['rows'][0].update(text='new published storage', _lexical_build_id='bld_new')
    fresh = lexical.index()
    # This request is still pinned to the old complete vector build.
    assert fresh.search('storage') == []
    assert old.chunk_by_id('public', 'p')['text'] == 'storage settings guide'
    SEARCH_BUILDS.set({'public': 'bld_new'})
    assert fresh.chunk_by_id('public', 'p')['text'] == 'new published storage'
    assert old.search('storage') == []
    assert corpus['builds'] == 2


def test_concurrent_cold_users_compile_once(corpus):
    barrier = Barrier(10)
    def query(_):
        SEARCH_DOCUMENTS.set(('public',))
        SEARCH_BUILDS.set({'public': 'public'})
        barrier.wait(timeout=5)
        return lexical.index().search('storage', top_k=1)[0]['doc_id']
    with ThreadPoolExecutor(max_workers=10) as pool:
        assert list(pool.map(query, range(10))) == ['public'] * 10
    assert corpus['builds'] == corpus['pages'] == 1


def test_failed_refresh_does_not_publish_partial_or_silently_use_stale(corpus, monkeypatch):
    old = lexical.index()
    previous = lexical._shared
    corpus['revision'] = 2
    def failed(*args):
        raise PersistenceUnavailable('java_persistence_unavailable')
    monkeypatch.setattr(lexical, '_snapshot', failed)
    with pytest.raises(PersistenceUnavailable):
        lexical.index()
    assert lexical._shared is previous
    assert old.search('storage')[0]['doc_id'] == 'public'


def test_changed_page_revision_retries_whole_snapshot(corpus, monkeypatch):
    snapshot = lexical._snapshot
    attempts = []
    def changed(user, revision):
        attempts.append(revision)
        if len(attempts) == 1:
            corpus['revision'] = 2
            raise PersistenceUnavailable('java_persistence_rejected_409')
        return snapshot(user, revision)
    monkeypatch.setattr(lexical, '_snapshot', changed)
    assert lexical.index().search('storage')[0]['doc_id'] == 'public'
    assert attempts == [1, 2]
    assert corpus['builds'] == 1


def test_empty_corpus_is_a_shared_empty_model(corpus):
    corpus['rows'] = []
    assert lexical.index().search('storage') == []
    assert lexical.index().search('storage') == []
    assert corpus['builds'] == 1
