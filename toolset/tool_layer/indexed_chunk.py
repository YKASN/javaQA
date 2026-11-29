"""Evidence from the returned index row, without consulting current documents."""
import hashlib
import json


def indexed_chunk(row):
    extra = row.get('metadata_json')
    try:
        extra = json.loads(extra) if isinstance(extra, str) else {}
    except (ValueError, TypeError):
        extra = {}
    saved = extra.get('retrieval_provenance', {}) if isinstance(extra, dict) else {}
    saved = saved if isinstance(saved, dict) else {}
    result = {**saved, **row}
    doc_id = str(row['doc_id'])
    chunk_id = str(row.get('chunk_id') or saved.get('chunk_id') or f"{doc_id}::chunk_{row['chunk_index']}")
    text = str(row.get('chunk_text') or row.get('text') or '')
    excerpt_hash = hashlib.sha256(text.encode('utf-8')).hexdigest()
    identity = '\x1f'.join((doc_id, chunk_id, str(result.get('source_version') or ''), excerpt_hash))
    locator = result.get('locator')
    # Do not invent document coordinates or a document hash for legacy rows.
    result.update(chunk_id=chunk_id, excerpt_hash=excerpt_hash,
                  evidence_ref='ev_'+hashlib.sha256(identity.encode()).hexdigest()[:32],
                  locator=locator if isinstance(locator, dict) else None,
                  read_status='indexed_chunk')
    return result
