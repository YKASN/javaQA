"""One process-wide immutable BM25 model; every read uses the current Java scope."""
import os
from threading import Lock
from .client import actor, request, PersistenceUnavailable
from runtime_support.search_scope import SEARCH_DOCUMENTS, SEARCH_BUILDS
from runtime_support.filtering import normalize_filters

_shared = None
_lock = Lock()


def _snapshot(user, revision):
    rows, doc, chunk = [], '', ''
    while True:
        page = request('GET', '/internal/python/data/lexical/shared', params={
            'user_id': user, 'revision': revision, 'after_doc': doc, 'after_chunk': chunk})
        if page['revision'] != revision:
            raise PersistenceUnavailable('java_persistence_rejected_409')
        rows.extend(page['rows'])
        if page['done']:
            return rows
        following = page['after_doc'], page['after_chunk']
        if following <= (doc, chunk):
            raise PersistenceUnavailable('lexical_cursor_not_advancing')
        doc, chunk = following


class ScopedIndex:
    """Cheap request view. Never expose the shared model's unfiltered metadata APIs."""
    def __init__(self, model, builds):
        self._model, self._builds = model, builds

    def _allowed(self):
        scope = SEARCH_DOCUMENTS.get()
        if scope is None:
            raise RuntimeError('java_search_scope_required')
        pinned = SEARCH_BUILDS.get()
        # Publication can race the request's vector snapshot. Do not pair new lexical chunks with an old build.
        return {doc for doc in scope if doc in self._builds and
                (pinned is None or pinned.get(doc) == self._builds[doc])}

    def search(self, query, top_k=5, filters=None):
        selected = normalize_filters(filters)
        allowed = self._allowed()
        if 'doc_ids' in selected:
            allowed.intersection_update(selected['doc_ids'])
        if not allowed:
            return []
        selected['doc_ids'] = sorted(allowed)
        # Score the common corpus, then filter before TopK: hidden hits cannot consume the user's result slots.
        if self._model.is_empty:
            return []
        return self._model.search(query, top_k=top_k, filters=selected)

    def document_chunks(self, doc_id):
        return self._model.document_chunks(doc_id) if doc_id in self._allowed() else []

    def chunk_by_id(self, doc_id, chunk_id):
        return self._model.chunk_by_id(doc_id, chunk_id) if doc_id in self._allowed() else None

    def document_titles(self, doc_ids):
        return self._model.document_titles(sorted(set(doc_ids) & self._allowed()))

    @property
    def chunk_count(self):
        allowed = self._allowed()
        return sum(1 for row in self._model._chunk_meta if row['doc_id'] in allowed)


def index():
    from retrieval.bm25_index import BM25Index
    global _shared
    user = actor()
    if SEARCH_DOCUMENTS.get() is None:
        raise RuntimeError('java_search_scope_required')
    authority = os.getenv('BACKEND_BASE_URL', 'http://127.0.0.1:8080').rstrip('/')
    revision = request('GET', '/internal/python/data/revision', params={'user_id': user})['revision']
    current = _shared
    if current is not None and current[:2] == (authority, revision):
        return ScopedIndex(current[2], current[3])
    # Single flight covers paging and compilation, preventing duplicate builds on concurrent misses.
    with _lock:
        for attempt in range(3):
            revision = request('GET', '/internal/python/data/revision', params={'user_id': user})['revision']
            if _shared is not None and _shared[:2] == (authority, revision):
                return ScopedIndex(_shared[2], _shared[3])
            try:
                rows = _snapshot(user, revision)
            except PersistenceUnavailable as error:
                if str(error) == 'java_persistence_rejected_409' and attempt < 2:
                    continue
                raise
            rows.sort(key=lambda row: (str(row.get('doc_id', '')), int(row.get('chunk_index', 0)), str(row.get('chunk_id', ''))))
            builds = {row['doc_id']: row['_lexical_build_id'] for row in rows}
            model = BM25Index().build_from_rows(rows)
            # Publish only a complete model. In-flight readers retain the prior immutable snapshot.
            _shared = authority, revision, model, builds
            return ScopedIndex(model, builds)
