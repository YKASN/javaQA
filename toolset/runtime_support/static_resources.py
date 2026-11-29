"""Code defaults and Java-owned versioned application resources; no SQL access."""
import os
import hashlib
import json
from .content_cache import canonical, get_or_load

RETRIEVAL_RULES = {'scope_stop_words': ['how','does','the','current','what','which','from','this','that','meeting','list','all','four','and','for','with','into','their','there','where']}
RETRIEVAL_CONSTANTS = {'cjk_bm25_weight': 2.0, 'default_bm25_weight': 1.0}

class ResourceUnavailable(RuntimeError):
    pass

def validate(name, kind, value):
    import re
    if not re.fullmatch(r'[a-z][a-z0-9_.-]{0,119}', name) or kind not in {'prompt', 'dictionary', 'labels', 'constants'}:
        raise ValueError('invalid_application_resource')
    if len(canonical(value).encode()) > 262144:
        raise ValueError('application_resource_too_large')
    if kind == 'prompt' and (not isinstance(value,str) or not value.strip()):
        raise ValueError('invalid_prompt_resource')
    if kind in {'dictionary','constants'} and not isinstance(value,dict):
        raise ValueError('invalid_dictionary_resource')
    if kind == 'labels' and (not isinstance(value,list) or any(not isinstance(item,str) for item in value)):
        raise ValueError('invalid_labels_resource')

def resource(name, default, kind='prompt'):
    validate(name, kind, default)
    if os.getenv('STATIC_RESOURCES_DB_ENABLED', 'false').lower() not in {'true','1','yes','on'}:
        return default
    from backend_data.client import request
    try:
        result = request('GET', '/internal/python/data/static/' + name)
        if not result or not result.get('found'):
            return default
        def load():
            payload=result['payload']
            if hashlib.sha256(payload.encode()).hexdigest()!=result['content_hash']:
                raise ResourceUnavailable('application_resource_hash_mismatch')
            value=json.loads(payload);validate(name,kind,value);return value
        return get_or_load('static',{'name':name,'kind':kind,'revision':result['revision'],'hash':result['content_hash']},load)
    except ResourceUnavailable:
        raise
    except Exception as exc:
        raise ResourceUnavailable('application_resource_unavailable') from exc

def publish(name, kind, value, *, only_missing=False):
    validate(name, kind, value)
    from backend_data.client import request
    return request('PUT', '/internal/persistence/objects/static/' + name, body={'value':value,'only_missing':only_missing}, publisher=True)
