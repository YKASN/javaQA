"""Java is the sole database owner. Fail closed; never fall back to local storage."""
import os
from urllib.parse import urlsplit
import requests


class PersistenceUnavailable(RuntimeError):
    pass


def request(method, path, *, body=None, publisher=False, params=None, raw=None, metadata=None):
    base = os.getenv('BACKEND_BASE_URL', 'http://127.0.0.1:8080').rstrip('/')
    parsed = urlsplit(base)
    token = os.getenv('BACKEND_INTERNAL_TOKEN', '')
    if (parsed.scheme not in {'http', 'https'} or not parsed.hostname or parsed.username is not None or parsed.password is not None
            or parsed.path or parsed.query or parsed.fragment or len(token) < 32):
        raise PersistenceUnavailable('java_persistence_not_configured')
    headers = {'X-Backend-Internal-Token': token}
    user = (params or {}).get('user_id') or (body or {}).get('user_id')
    if user:
        headers['X-User-ID'] = user
    if publisher:
        secret = os.getenv('BACKEND_CATALOG_TOKEN', '')
        if len(secret) < 32:
            raise PersistenceUnavailable('java_publisher_not_configured')
        headers['X-Catalog-Token'] = secret
    if metadata is not None:
        import base64, json
        headers['X-Object-Metadata-B64']=base64.urlsafe_b64encode(json.dumps(metadata,separators=(',',':'),ensure_ascii=False).encode()).decode().rstrip('=')
    try:
        from agent.service.backend_authority import EXECUTION_SCOPE
        scope = EXECUTION_SCOPE.get()
        if scope:
            headers.update({'X-Backend-Execution-ID': scope[0], 'X-Backend-Execution-Token': scope[1]})
    except ImportError:
        pass
    try:
        with requests.Session() as session:
            session.trust_env = False
            response = session.request(method, base + path, json=body, data=raw, params=params,
                                       headers=headers, timeout=(3, 30), allow_redirects=False)
        if response.status_code == 404:
            return None
        if not 200 <= response.status_code < 300:
            raise PersistenceUnavailable('java_persistence_rejected_' + str(response.status_code))
        result = response.json()
        if not isinstance(result, dict):
            raise ValueError('invalid_response')
        return result
    except (requests.RequestException, ValueError) as exc:
        raise PersistenceUnavailable('java_persistence_unavailable') from exc


def actor():
    from runtime_support.content_cache import current_actor
    value = current_actor()
    if not value:
        raise PersistenceUnavailable('identity_required')
    return value
