"""Document RPCs. All durable content lives in Java-owned database tables."""
import os
from pathlib import Path
from urllib.parse import quote
from .client import actor, request
from runtime_support.search_scope import SEARCH_BUILDS, SEARCH_DOCUMENTS


def resolve_documents_dir():
    """Legacy import location only, never a runtime persistence destination."""
    return Path(os.getenv('RESEARCH_DOCUMENTS_DIR', str(Path(__file__).resolve().parents[2] / '.cache/legacy-input-documents'))).resolve()


def load_document(doc_id, *, publisher=False):
    path = '/internal/persistence/documents/' if publisher else '/internal/python/data/documents/'
    result = request('GET', path + quote(doc_id, safe=''), publisher=publisher,
                     params=None if publisher else {'user_id': actor(), 'build_id': (SEARCH_BUILDS.get() or {}).get(doc_id)})
    return result.get('document') if result else None


def save_document(doc_id, data):
    from tool_layer.evidence_metadata import chunk_metadata
    current = request('GET', '/internal/persistence/documents/' + quote(doc_id, safe=''), publisher=True)
    rows = lexical_rows(data)
    return request('POST', '/internal/persistence/documents', publisher=True,
                   body={'document': {**data, 'doc_id': doc_id}, 'lexical_rows': rows,
                         'expected_revision': current['revision'] if current else -1})


def lexical_rows(data):
    from tool_layer.evidence_metadata import chunk_metadata
    rows = []
    for chunk in data.get('chunks', []):
        text = chunk.get('markdown_text') or chunk.get('text', '')
        rows.append({**chunk_metadata(data, {**chunk, 'text': text}),
            'doc_id': data['doc_id'], 'chunk_id': chunk['chunk_id'], 'chunk_index': chunk.get('index', 0),
            'index': chunk.get('index', 0), 'section_path': chunk.get('section_path', []),
            'text': text, 'index_text': chunk.get('index_text') or text,
            'title': data.get('title', ''), 'space': data.get('space', ''),
            'space_id': str((data.get('metadata') or {}).get('space_id') or ''),
            'doc_type': data.get('doc_type', ''), 'last_updated': data.get('last_updated', ''),
            'source_url': data.get('source_url', '')})
    return rows


def list_documents():
    return [document['doc_id'] for document in iter_documents()]


def iter_documents():
    after = ''
    while True:
        page = request('GET', '/internal/persistence/documents', publisher=True, params={'after': after, 'limit': 100})
        rows = page['documents']
        for item in rows:
            yield item['document']
        if len(rows) < 100:
            return
        after = rows[-1]['document']['doc_id']


def delete_document(doc_id):
    document = load_document(doc_id, publisher=True)
    if document:
        save_document(doc_id, {**document, 'active_version': False})

def save_source_input(path):
    import hashlib
    path=Path(path);content=path.read_bytes()
    return request('PUT','/internal/persistence/blobs/source:'+hashlib.sha256(content).hexdigest(),publisher=True,raw=content,
                   metadata={'filename':path.name,'kind':'source_input'})


def lexical_snapshot():
    user = actor()
    builds = SEARCH_BUILDS.get()
    if builds is not None:
        doc = chunk = ''
        rows = []
        while True:
            page = request('POST', '/internal/python/data/lexical/snapshot', body={
                'user_id': user, 'doc_ids': list(SEARCH_DOCUMENTS.get() or ()),
                'builds': builds, 'after_doc': doc, 'after_chunk': chunk})
            rows.extend(page['rows'])
            doc, chunk = page['after_doc'], page['after_chunk']
            if page['done']:
                return rows, tuple(sorted(builds.items()))
    # One stable database revision across all pages; retry a concurrent publication.
    for _ in range(3):
        initial = request('GET', '/internal/python/data/revision', params={'user_id': user})['revision']
        doc = chunk = ''
        rows = []
        while True:
            page = request('GET', '/internal/python/data/lexical', params={'user_id': user, 'after_doc': doc, 'after_chunk': chunk})
            rows.extend(page['rows'])
            doc, chunk = page['after_doc'], page['after_chunk']
            if page['done']:
                break
        final = request('GET', '/internal/python/data/revision', params={'user_id': user})['revision']
        if initial == final:
            return rows, final
    raise RuntimeError('index_publication_changed')
