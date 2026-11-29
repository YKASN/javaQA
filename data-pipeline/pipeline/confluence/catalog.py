"""Protected local source publication; no grants are inferred during ingestion."""
import os
from urllib.parse import urlsplit
import requests
from runtime_support.source_catalog import confluence_snapshot


class SourceCatalogClient:
    def __init__(self):
        self.base = os.getenv('BACKEND_BASE_URL', 'http://127.0.0.1:8080').rstrip('/')
        parsed = urlsplit(self.base)
        if parsed.scheme not in ('http', 'https') or not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment or parsed.path:
            raise ValueError('invalid_catalog_backend_url')
        self.headers = {'X-Backend-Internal-Token': os.getenv('BACKEND_INTERNAL_TOKEN', ''),
                        'X-Catalog-Token': os.getenv('BACKEND_CATALOG_TOKEN', '')}
        if any(len(v) < 32 for v in self.headers.values()):
            raise RuntimeError('catalog_publisher_not_configured')
        self.pending = {}

    def post(self, action, body):
        with requests.Session() as session:
            session.trust_env = False
            response = session.post(self.base+'/internal/python/catalog/'+action, json=body,
                                    headers=self.headers, timeout=(3, 30), allow_redirects=False)
        if response.status_code != 200:
            raise RuntimeError('catalog_update_rejected_' + str(response.status_code))
        value = response.json()
        if not isinstance(value, dict):
            raise RuntimeError('catalog_response_invalid')
        return value

    def stage(self, document):
        source = confluence_snapshot(document)
        # Display metadata is optional and never grants access. No extra body read.
        source.update({key: str(document[key]) for key in
                       ('title', 'source_url', 'space', 'doc_type', 'last_updated')
                       if document.get(key) is not None})
        value = self.post('stage', {'sources': [source]})
        token = value.get('tokens', {}).get(source['doc_id'])
        if not isinstance(token, str) or not token:
            raise RuntimeError('catalog_receipt_missing')
        self.pending[source['doc_id']] = token

    def commit(self):
        sources = [dict(doc_id=doc_id, sync_token=token) for doc_id, token in self.pending.items()]
        for offset in range(0, len(sources), 500):
            self.post('commit', {'sources': sources[offset:offset+500]})
        self.pending.clear()

    def deactivate(self, ids):
        for offset in range(0, len(ids), 500):
            self.post('deactivate', {'doc_ids': ids[offset:offset+500]})


def is_confluence(document):
    metadata = document.get('metadata') or {}
    url = document.get('source_url') or metadata.get('source_url') or document.get('address') or ''
    host = urlsplit(url).hostname or ''
    return str(metadata.get('source_type') or '').lower().startswith('confluence') or host.endswith('.atlassian.net')
