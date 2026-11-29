"""Request-local index scope, not an authorization cache. Java resolves it on every ask."""
from contextvars import ContextVar
SEARCH_DOCUMENTS = ContextVar('java_search_documents', default=None)

SEARCH_BUILDS = ContextVar('java_search_builds', default=None)
