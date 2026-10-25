"""Agent-facing Wiki navigation and source-scoped Evidence retrieval tools."""

from __future__ import annotations

from typing import Any

from data_persistence.wiki import WikiStore

from .base_tool import BaseTool
from .search_tool import SearchTool


class _ScopedWikiTool(BaseTool):
    def __init__(self, store: WikiStore, *, enterprise_knowledge_base_id: str = "") -> None:
        self.store = store
        self.enterprise_knowledge_base_id = enterprise_knowledge_base_id.strip()
    @staticmethod
    def _validated_top_k(value: Any, *, maximum: int) -> int | None:
        if type(value) is not int or not 1 <= value <= maximum:
            return None
        return value

    def _scope(self, value: Any) -> tuple[str, str, str] | None:
        scope = value
        if scope != "enterprise" or not self.enterprise_knowledge_base_id:
            return None
        return scope, "", self.enterprise_knowledge_base_id

    @staticmethod
    def _valid_source_scope(kwargs: dict[str, Any]) -> bool:
        if "source_scope" not in kwargs:
            return True
        value = kwargs["source_scope"]
        return type(value) is str and value in {"enterprise"}


class WikiSearchTool(_ScopedWikiTool):
    def __init__(
        self, store: WikiStore, *, enterprise_knowledge_base_id: str = "",
        search_backend: Any | None = None,
    ) -> None:
        super().__init__(store, enterprise_knowledge_base_id=enterprise_knowledge_base_id)
        self.search_backend = search_backend

    @property
    def name(self) -> str:
        return "wiki_search"

    @property
    def description(self) -> str:
        return (
            "Search authorized Wiki pages for cross-document concepts or entities after Direct Evidence has a "
            "coverage gap. Results are navigation metadata, never final citation Evidence."
        )

    @property
    def parameters(self) -> dict[str, Any]:
        return {
            "type": "object",
            "properties": {
                "query": {"type": "string"},
                "source_scope": {"type": "string", "enum": ["enterprise"], "default": "enterprise"},
                "top_k": {"type": "integer", "minimum": 1, "maximum": 12, "default": 8},
            },
            "required": ["query"],
            "additionalProperties": False,
        }

    def execute(self, **kwargs: Any) -> dict[str, Any]:
        if not self._valid_source_scope(kwargs):
            return {
                "error": "invalid_wiki_query", "pages": [],
                "citation_authority": False,
            }
        query = kwargs.get("query")
        if type(query) is not str or not query.strip():
            return {
                "error": "invalid_wiki_query", "pages": [],
                "citation_authority": False,
            }
        top_k = self._validated_top_k(kwargs.get("top_k", 8), maximum=12)
        if top_k is None:
            return {
                "error": "invalid_wiki_query", "pages": [],
                "citation_authority": False,
            }
        context = self._scope(kwargs.get("source_scope", "enterprise"))
        if context is None:
            return {"error": "wiki_context_unavailable", "pages": [], "citation_authority": False}
        scope, owner, kb = context
        search = self.search_backend.search if self.search_backend is not None else self.store.search_pages
        pages = search(
            query, source_scope=scope, owner_id=owner,
            knowledge_base_id=kb, top_k=top_k,
        )
        return {"pages": pages, "citation_authority": False}


class WikiReadPageTool(_ScopedWikiTool):
    @property
    def name(self) -> str:
        return "wiki_read_page"

    @property
    def description(self) -> str:
        return (
            "Read one authorized Wiki page selected by wiki_search to understand its supported claims and links. "
            "The page guides exploration but is not citation authority."
        )

    @property
    def parameters(self) -> dict[str, Any]:
        return {
            "type": "object",
            "properties": {
                "page_ref": {
                    "type": "string",
                    "minLength": 1,
                    "description": "Wiki page ID or slug returned by wiki_search.",
                },
                "source_scope": {"type": "string", "enum": ["enterprise"], "default": "enterprise"},
            },
            "required": ["page_ref"],
            "additionalProperties": False,
        }

    def execute(self, **kwargs: Any) -> dict[str, Any]:
        page_ref = kwargs.get("page_ref")
        if type(page_ref) is not str or not page_ref.strip():
            return {
                "error": "invalid_wiki_query", "page": None,
                "citation_authority": False,
            }
        if not self._valid_source_scope(kwargs):
            return {
                "error": "invalid_wiki_query", "page": None,
                "citation_authority": False,
            }
        context = self._scope(kwargs.get("source_scope", "enterprise"))
        if context is None:
            return {"error": "wiki_context_unavailable", "page": None, "citation_authority": False}
        scope, owner, kb = context
        page = self.store.read_page(
            page_ref, source_scope=scope, owner_id=owner,
            knowledge_base_id=kb,
        )
        return {"page": page, "citation_authority": False}


class WikiReadSourcesTool(_ScopedWikiTool):
    @property
    def name(self) -> str:
        return "wiki_read_sources"

    @property
    def description(self) -> str:
        return (
            "Resolve a Wiki page or claim to original document-version, Section, and Evidence identifiers. "
            "Use those identifiers to retrieve authoritative Evidence before answering."
        )

    @property
    def parameters(self) -> dict[str, Any]:
        return {
            "type": "object",
            "properties": {
                "page_id": {"type": "string", "minLength": 1},
                "claim_id": {"type": "string", "default": ""},
                "source_scope": {"type": "string", "enum": ["enterprise"], "default": "enterprise"},
            },
            "required": ["page_id"],
            "additionalProperties": False,
        }

    def execute(self, **kwargs: Any) -> dict[str, Any]:
        page_id = kwargs.get("page_id")
        claim_id = kwargs.get("claim_id", "")
        if (
            type(page_id) is not str
            or not page_id.strip()
            or type(claim_id) is not str
        ):
            return {
                "error": "invalid_wiki_query", "sources": [],
                "citation_authority": False,
            }
        if not self._valid_source_scope(kwargs):
            return {
                "error": "invalid_wiki_query", "sources": [],
                "citation_authority": False,
            }
        context = self._scope(kwargs.get("source_scope", "enterprise"))
        if context is None:
            return {"error": "wiki_context_unavailable", "sources": [], "citation_authority": False}
        scope, owner, kb = context
        values = self.store.read_sources(
            page_id, claim_id=claim_id,
            source_scope=scope, owner_id=owner, knowledge_base_id=kb,
        )
        sources = [{
            key: value for key, value in item.items()
            if key in {"claim_id", "document_id", "document_version_id", "section_id", "evidence_id"}
        } for item in values]
        return {"sources": sources, "citation_authority": False}


class WikiSearchEvidenceTool(_ScopedWikiTool):
    """Return to authoritative RAG Evidence using Wiki-derived document priors."""

    VALID_MODES = frozenset({"hybrid", "vector", "bm25"})

    def __init__(
        self,
        store: WikiStore,
        search_tool: SearchTool,
        *,
        enterprise_knowledge_base_id: str = "",
    ) -> None:
        super().__init__(store, enterprise_knowledge_base_id=enterprise_knowledge_base_id)
        self.search_tool = search_tool

    @property
    def name(self) -> str:
        return "wiki_search_evidence"

    @property
    def description(self) -> str:
        return (
            "Resolve an authorized Wiki page or claim to source documents, then run the normal "
            "BM25/vector Evidence retriever inside those documents. Returned Evidence may be cited."
        )

    @property
    def parameters(self) -> dict[str, Any]:
        return {
            "type": "object",
            "properties": {
                "query": {"type": "string"},
                "page_id": {"type": "string", "minLength": 1},
                "claim_id": {"type": "string", "default": ""},
                "source_scope": {
                    "type": "string", "enum": ["enterprise"],
                    "default": "enterprise",
                },
                "top_k": {"type": "integer", "minimum": 1, "maximum": 20, "default": 10},
                "mode": {
                    "type": "string", "enum": ["hybrid", "vector", "bm25"],
                    "default": "hybrid",
                },
            },
            "required": ["query", "page_id"],
            "additionalProperties": False,
        }

    def execute(self, **kwargs: Any) -> dict[str, Any]:
        page_id = kwargs.get("page_id")
        claim_id = kwargs.get("claim_id", "")
        if (
            type(page_id) is not str
            or not page_id.strip()
            or type(claim_id) is not str
        ):
            return {
                "error": "invalid_wiki_query", "items": [],
                "citation_authority": True,
            }
        if not self._valid_source_scope(kwargs):
            return {
                "error": "invalid_wiki_query", "items": [],
                "citation_authority": True,
            }
        query_value = kwargs.get("query")
        if type(query_value) is not str or not query_value.strip():
            return {
                "error": "invalid_wiki_query", "items": [],
                "citation_authority": True,
            }
        top_k = self._validated_top_k(kwargs.get("top_k", 10), maximum=20)
        mode = kwargs.get("mode", "hybrid")
        if top_k is None or not isinstance(mode, str) or mode not in self.VALID_MODES:
            return {
                "error": "invalid_wiki_query", "items": [],
                "citation_authority": True,
            }
        context = self._scope(kwargs.get("source_scope", "enterprise"))
        if context is None:
            return {
                "error": "wiki_context_unavailable", "items": [],
                "citation_authority": True,
            }
        scope, owner, kb = context
        sources = self.store.read_sources(
            page_id,
            claim_id=claim_id,
            source_scope=scope,
            owner_id=owner,
            knowledge_base_id=kb,
        )
        document_ids = list(dict.fromkeys(
            str(item.get("document_id") or "") for item in sources
            if str(item.get("document_id") or "")
        ))[:100]
        if not document_ids:
            return {"items": [], "source_documents": 0, "citation_authority": True}
        allowed_versions: dict[str, set[str]] = {}
        for source in sources:
            document_id = str(source.get("document_id") or "")
            version_id = str(source.get("document_version_id") or "")
            if document_id in document_ids and version_id:
                allowed_versions.setdefault(document_id, set()).add(version_id)

        def current_source(item: dict[str, Any]) -> bool:
            document_id = str(item.get("document_id") or item.get("doc_id") or "")
            version_id = str(item.get("version_id") or "")
            returned_scope = str(item.get("source_scope") or scope)
            return (returned_scope == scope and bool(version_id)
                    and version_id in allowed_versions.get(document_id, set()))

        query = query_value.strip()
        rows = self.search_tool.search(
            query=query,
            top_k=top_k,
            mode=mode,
            filters={"doc_ids": document_ids},
        )
        items = []
        for value in rows:
            if not isinstance(value, dict) or not current_source(value):
                continue
            item = dict(value)
            item["source_scope"] = "enterprise"
            item["document_id"] = str(item.get("document_id") or item.get("doc_id") or "")
            item["knowledge_base_id"] = str(item.get("knowledge_base_id") or kb)
            items.append(item)
        return {
            "items": items,
            "source_documents": len(document_ids),
            "citation_authority": True,
        }
