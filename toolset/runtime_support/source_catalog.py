"""Canonical local Confluence identity; never infer space from a display name."""
import hashlib
from urllib.parse import urlsplit

POLICY = 'confluence_space_local'


def confluence_snapshot(document):
    metadata = document.get('metadata') or {}
    url = document.get('source_url') or metadata.get('source_url') or document.get('address') or ''
    parsed = urlsplit(url)
    space = str(metadata.get('space_id') or document.get('space_id') or '')
    if (parsed.scheme != 'https' or not parsed.hostname or parsed.username or parsed.password
            or parsed.port not in (None, 443) or not space.isdigit() or int(space) < 1):
        raise ValueError('confluence_source_identity_missing')
    version = document.get('source_version') or document.get('version') or metadata.get('version') or document.get('last_updated')
    if version is None or not str(version).strip():
        raise ValueError('source_version_missing')
    content = document.get('content')
    if not isinstance(content, str) or not content:
        content = '\n\n'.join(str(c.get('text') or c.get('chunk_text') or '') for c in document.get('chunks', []) if isinstance(c, dict))
    return dict(doc_id=str(document['doc_id']), site=parsed.hostname.lower(), space_id=space,
                source_version=str(version), content_hash=hashlib.sha256(content.encode('utf-8')).hexdigest())
