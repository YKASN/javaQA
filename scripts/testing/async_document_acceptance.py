"""Functional acceptance against a private Java/MQ/compute/Milvus deployment, never generation.

Input document is an explicitly supplied development-corpus export. No document bodies, cookies
or service credentials are included in output. This is not a JMeter capacity benchmark.
"""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import sys
import time
from urllib.parse import quote
import requests

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT/'toolset'), str(ROOT/'data-pipeline')]
from runtime_support.source_catalog import confluence_snapshot


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base-url', required=True)
    parser.add_argument('--document-file', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    from urllib.parse import urlsplit
    uri = urlsplit(args.base_url)
    if uri.hostname not in {'127.0.0.1', 'localhost'} or uri.scheme != 'http' or uri.path or uri.query or uri.fragment:
        raise ValueError('isolated_loopback_backend_required')
    if args.output.exists():
        raise FileExistsError('Use a new immutable result path')
    data = json.loads(args.document_file.read_text(encoding='utf-8-sig'))
    source = confluence_snapshot(data)
    if source['space_id'] != '1867781':
        raise ValueError('Only the explicitly authorized development RAG space is initialized here')
    headers = {'X-Backend-Internal-Token': os.environ['BACKEND_INTERNAL_TOKEN'],
               'X-Catalog-Token': os.environ['BACKEND_CATALOG_TOKEN']}
    session = requests.Session()
    session.trust_env = False
    def call(method, path, *, maintenance=False, expected=200, **kwargs):
        extra = kwargs.pop('headers', {})
        response = session.request(method, args.base_url+path, headers={**(headers if maintenance else {}), **extra},
                                   timeout=(3, 30), allow_redirects=False, **kwargs)
        if response.status_code != expected:
            raise RuntimeError(f'{method} {path} expected {expected}, got {response.status_code}: {response.text[:150]}')
        return response.json()
    def login():
        call('GET', '/api/session')
        csrf = session.cookies.get('csrf-token')
        call('POST', '/api/auth/dev-login', headers={'x-csrf-token': csrf})
        return {'x-csrf-token': session.cookies.get('csrf-token')}
    csrf = login()
    # Normal explicit space grant in this disposable schema, not an authentication bypass.
    call('POST', '/internal/python/catalog/grants', maintenance=True,
         json={'grants': [{'user_id': 'dev-user', 'site': source['site'], 'space_id': source['space_id'], 'can_read': True}]})
    batch = call('POST', '/api/attachment-batches', headers=csrf, json={'scope': 'draft'})
    raw = data['content'].encode()
    accepted_at = time.monotonic()
    upload = call('POST', f"/api/attachment-batches/{batch['id']}/files", expected=202,
                  headers={**csrf, 'X-File-Name-B64': base64.urlsafe_b64encode(b'corpus-excerpt.txt').decode().rstrip('='),
                           'Content-Type': 'text/plain'}, data=raw)
    assert upload['status'] == 'queued' and upload['job_id']
    upload_ms = (time.monotonic()-accepted_at)*1000
    deadline = time.monotonic()+120
    while time.monotonic()<deadline:
        attachment = call('GET', '/api/attachments/'+upload['id'])
        if attachment['status'] in {'ready', 'needs_review'}:
            break
        if attachment['status'] == 'failed':
            raise RuntimeError('attachment_failed_'+str(attachment['error_code']))
        time.sleep(.5)
    else:
        raise RuntimeError('attachment_completion_timeout')
    attachment_ms = (time.monotonic()-accepted_at)*1000
    parsed = call('GET', '/api/attachments/'+upload['id']+'/evidence')['items']
    assert parsed and all(item['attachment_id'] == upload['id'] and item['version'] == 1 for item in parsed)
    evidence_hash = hashlib.sha256(json.dumps(parsed, sort_keys=True).encode()).hexdigest()

    def submit(document, key):
        doc_id = quote(document['doc_id'], safe='')
        seq = call('GET', '/internal/persistence/jobs/documents/'+doc_id+'/sequence', maintenance=True)['desired_seq']
        body = {'document': document, 'source': confluence_snapshot(document), 'idempotency_key': key,
                'expected_seq': seq, 'chunk_size': 2000, 'overlap': 100}
        first = call('POST', '/internal/persistence/jobs/documents', maintenance=True, expected=202, json=body)
        repeat = call('POST', '/internal/persistence/jobs/documents', maintenance=True, expected=202, json=body)
        assert first['job_id'] == repeat['job_id']
        return first['job_id']
    def completed(job):
        start = time.monotonic()
        deadline = start+180
        while time.monotonic()<deadline:
            value = call('GET', '/internal/persistence/jobs/'+job, maintenance=True)
            if value['status'] == 'SUCCEEDED':
                return value, (time.monotonic()-start)*1000
            if value['status'] in {'FAILED', 'EXPIRED', 'SUPERSEDED', 'CANCELLED'}:
                raise RuntimeError('document_job_'+value['status']+'_'+value['error_code'])
            time.sleep(.5)
        raise RuntimeError('document_completion_timeout')
    suffix = hashlib.sha256(os.urandom(32)).hexdigest()[:16]
    first, first_ms = completed(submit(data, 'acceptance-v1-'+suffix))
    scope = call('POST', '/internal/python/access/search-scope', maintenance=True, json={'user_id': 'dev-user'})
    assert data['doc_id'] in scope['allowed_doc_ids']
    assert scope['builds'][data['doc_id']] == first['result']['build_id']
    old_snapshot = scope['builds']
    exported = call('GET', '/internal/persistence/vectors/evidence/export', maintenance=True)['rows']
    assert exported
    query = exported[0]['embedding']
    def search(snapshot):
        return call('POST', '/internal/python/data/vectors/evidence/search', maintenance=True,
                    json={'user_id': 'dev-user', 'vector': query, 'top_k': 5,
                          'filters': {'doc_ids': [data['doc_id']]}, 'builds': snapshot})['rows']
    hits1 = search(old_snapshot)
    assert hits1 and all(hit['doc_id'] == data['doc_id'] for hit in hits1)
    assert len({h['chunk_id'] for h in hits1}) == len(hits1)
    updated = json.loads(json.dumps(data))
    updated.setdefault('metadata', {})['version'] = 'async-acceptance-v2-'+suffix
    second, second_ms = completed(submit(updated, 'acceptance-v2-'+suffix))
    assert second['result']['build_id'] != first['result']['build_id']
    hits_old = search(old_snapshot)
    assert [(h['doc_id'], h['chunk_id']) for h in hits_old] == [(h['doc_id'], h['chunk_id']) for h in hits1]
    old = call('GET', '/internal/python/data/documents/'+quote(data['doc_id'], safe=''), maintenance=True,
               params={'user_id': 'dev-user', 'build_id': old_snapshot[data['doc_id']]})['document']
    assert old['metadata'].get('version') == data['metadata'].get('version')
    scope2 = call('POST', '/internal/python/access/search-scope', maintenance=True, json={'user_id': 'dev-user'})
    assert scope2['builds'][data['doc_id']] == second['result']['build_id']
    assert search(scope2['builds'])
    result = {'contract': 'async-document-functional-v3', 'classification': 'real-development-document/local-model/real-parser',
              'document_input_sha256': hashlib.sha256(args.document_file.read_bytes()).hexdigest(),
              'attachment_accept_ms': upload_ms, 'attachment_complete_ms': attachment_ms,
              'attachment_evidence_count': len(parsed), 'attachment_evidence_sha256': evidence_hash,
              'document_jobs': [{'attempts': first['attempts'], 'complete_ms': first_ms, **first['result']},
                                {'attempts': second['attempts'], 'complete_ms': second_ms, **second['result']}],
              'duplicate_submit_same_job': True, 'old_snapshot_preserved': True, 'new_build_selected': True,
              'visible_chunk_ids_unique': True, 'generation_calls': 0, 'performance_acceptance': False}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open('x', encoding='utf-8') as stream:
        json.dump(result, stream, indent=2)
        stream.write('\n')
    print(json.dumps(result))


if __name__ == '__main__':
    main()
