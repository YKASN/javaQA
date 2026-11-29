"""CLI producer: Java accepts durable jobs; no embeddings or live vector deletes here."""
import hashlib
import json
from urllib.parse import quote
from backend_data.client import request
from backend_data.documents import save_source_input
from runtime_support.source_catalog import confluence_snapshot
from parsers.registry import parse_file


def submit_document(document, *, chunk_size=2000, overlap=100):
    data = document.model_dump(mode='json')
    source = confluence_snapshot(data)  # Unknown numeric spaces fail closed.
    key = hashlib.sha256(json.dumps({'document': data, 'chunk_size': chunk_size, 'overlap': overlap},
                                   sort_keys=True, ensure_ascii=False).encode()).hexdigest()
    seq = request('GET', '/internal/persistence/jobs/documents/' + quote(document.doc_id, safe='') + '/sequence', publisher=True)
    return request('POST', '/internal/persistence/jobs/documents', publisher=True, body={
        'document': data, 'source': source, 'chunk_size': chunk_size, 'overlap': overlap,
        'expected_seq': seq['desired_seq'], 'idempotency_key': key})


def submit_batch(paths, *, chunk_size, overlap, retractions=()):
    status = request('GET', '/internal/persistence/jobs/status', publisher=True)
    if not status['kb_enabled']:
        raise RuntimeError('kb_async_backend_disabled')
    accepted = []
    for change in retractions:
        request('DELETE', '/internal/persistence/jobs/documents/' + quote(change.document_id, safe=''), publisher=True)
    for path in paths:
        save_source_input(path)
        documents = parse_file(path)
        if not documents:
            raise RuntimeError('parser_returned_no_documents')
        for document in documents:
            receipt = submit_document(document, chunk_size=chunk_size, overlap=overlap)
            document.metadata.update({'sync_status': 'queued', 'async_job_id': receipt['job_id']})
            accepted.append(document)
            print(f"Accepted durable index job: {receipt['job_id']} ({document.doc_id})")
    return accepted
