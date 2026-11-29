"""Live Java authority callbacks, without a business database or grant cache."""
from contextvars import ContextVar
import os
import re
from urllib.parse import urlencode, quote, urlparse
import requests

EXECUTION_SCOPE = ContextVar("java_execution_scope", default=None)
MODEL_GATEWAY_REQUIRED = ContextVar("java_model_gateway_required", default=False)

class AuthorityError(RuntimeError):
    source_access_failure = True
    def __init__(self, code, status_code=503):
        self.code, self.status_code = code, status_code
        super().__init__(code)

class BackendAuthority:
    def __init__(self, *, base_url=None, token=None, transport=None):
        self.base_url = (base_url or os.getenv("BACKEND_BASE_URL", "http://127.0.0.1:8080")).rstrip("/")
        parsed = urlparse(self.base_url)
        if parsed.scheme not in {"http", "https"} or not parsed.hostname or parsed.username or parsed.query or parsed.fragment:
            raise ValueError("invalid_backend_base_url")
        self.token = token if token is not None else os.getenv("BACKEND_INTERNAL_TOKEN", "")
        self.transport = transport or requests.Session()
    def _request(self, method, path, *, body=None, binary=False):
        if len(self.token) < 32:
            raise AuthorityError("backend_authority_not_configured")
        headers = {"X-Backend-Internal-Token": self.token}
        scope = EXECUTION_SCOPE.get()
        if scope:
            headers.update({"X-Backend-Execution-ID": scope[0], "X-Backend-Execution-Token": scope[1]})
        try:
            response = self.transport.request(method, self.base_url + "/internal/python/" + path,
                json=body, headers=headers, timeout=(3, 15), allow_redirects=False)
            if not 200 <= response.status_code < 300:
                status = response.status_code if response.status_code in {401,403,404,409,410,422} else 503
                raise AuthorityError("backend_authority_rejected", status)
            result = response.content if binary else response.json()
            if not binary and not isinstance(result, dict):
                raise ValueError("invalid_authority_response")
            return result
        except AuthorityError:
            raise
        except (requests.RequestException, ValueError, TypeError) as exc:
            raise AuthorityError("backend_authority_unavailable") from exc
    def access(self, user_id, doc_ids=None):
        result = self._request("POST", "access", body={"user_id": user_id, "doc_ids": doc_ids})
        allowed = result.get("allowed_doc_ids")
        if not isinstance(allowed, list) or any(not isinstance(value, str) for value in allowed):
            raise AuthorityError("backend_authority_invalid_response")
        if doc_ids is not None and set(allowed) - set(doc_ids):
            raise AuthorityError("backend_authority_scope_mismatch")
        if (result.get('policy') != 'confluence_space_local' or not isinstance(result.get('sources'), dict)
                or set(result['sources']) != set(allowed)):
            raise AuthorityError('backend_authority_policy_invalid')
        return result
    def attachment(self, user_id, chat_id, attachment_id, *, binary=False):
        path = "attachments/" + quote(attachment_id, safe="") + ("/content" if binary else "")
        return self._request("GET", path + "?" + urlencode({"user_id": user_id, "chat_id": chat_id or ""}), binary=binary)

    def search_scope(self, user_id, doc_ids=None):
        result = self._request('POST', 'access/search-scope', body={'user_id': user_id, 'doc_ids': doc_ids})
        allowed, spaces = result.get('allowed_doc_ids'), result.get('spaces')
        if (result.get('policy') != 'confluence_space_local' or result.get('scope_type') != 'space_ids'
                or not isinstance(allowed, list) or any(not isinstance(d, str) or not d for d in allowed)
                or not isinstance(spaces, list) or any(not isinstance(s, dict)
                    or not isinstance(s.get('site'), str) or not s['site']
                    or not isinstance(s.get('space_id'), str) or len(s['space_id']) > 200
                    or not re.fullmatch(r'[1-9][0-9]*', s['space_id']) for s in spaces)
                or allowed and not spaces):
            raise AuthorityError('backend_search_scope_invalid')
        if doc_ids is not None and set(allowed) - set(doc_ids):
            raise AuthorityError('backend_authority_scope_mismatch')
        return result
