"""Request-local evidence and Java role/space authorization.

Enterprise content versions may differ from current files. Attachments and
explicit historical policies retain source-version checks.
"""
from __future__ import annotations
from runtime_support.performance import observe, span, count

import os
import time
from contextvars import ContextVar
from threading import RLock
from typing import Any

from agent.schemas.chat import EvidenceProvenance, InternalChatRequest, SourceDependency
from agent.service.permission_service import PermissionResolutionError


CURRENT_ACCESS_GUARD: ContextVar["AccessGuard | None"] = ContextVar("agent_access_guard", default=None)


def check_model_access() -> None:
    guard = CURRENT_ACCESS_GUARD.get()
    if guard is not None:
        guard.check_dependencies()


class AccessGuard:
    def __init__(self, permission_service, request, trace_id: str):
        self.permissions = permission_service
        self.request = request
        self.user_id = request.user_id or ""
        self.trace_id = trace_id
        self._dependencies: dict[tuple, SourceDependency] = {}
        self._lock = RLock()

    def allowed_documents(self, doc_ids: list[str] | None = None) -> list[str]:
        return self.permissions.get_accessible_doc_ids_strict(self.user_id, doc_ids=doc_ids)

    @observe('guard.sanitize')
    def sanitize_request(self):
        # Validate the enabled actor even for direct answers without retrieval.
        self.allowed_documents([])
        updates = {"soul_content": None, "topic_titles": None, "topic_doc_ids": None}
        if isinstance(self.request, InternalChatRequest):
            context = self.request.memory_context
            if context.actor.user_id != self.user_id or context.chat_id != self.request.session_id:
                raise PermissionResolutionError("trusted_actor_mismatch", 403)
            if context.authorization == "java-history-text-v1":
                from agent.service.backend_authority import EXECUTION_SCOPE
                if (EXECUTION_SCOPE.get() is None or not context.actor.authenticated
                        or not getattr(self.permissions, "role_space_policy", False)):
                    raise PermissionResolutionError("trusted_memory_not_authorized", 403)
                # Conversation text is background, never new source evidence.
                updates["memory_context"] = context
            elif context.authorization == "java-verified-v1":
                from agent.service.backend_authority import EXECUTION_SCOPE
                if (EXECUTION_SCOPE.get() is None or not context.actor.authenticated
                        or not context.provenance_complete
                        or not getattr(self.permissions,'role_space_policy',False)):
                    raise PermissionResolutionError("trusted_memory_not_authorized",403)
                records=[*context.tail]+([context.snapshot] if context.snapshot is not None else [])
                if any(not item.provenance_complete for item in records):
                    raise PermissionResolutionError("source_provenance_incomplete",403)
                # Java already selected reusable records. Preserve them, collect
                # lineage, and recheck the combined sources at actual model use.
                for dependency in context.source_dependencies:self._add(dependency)
                for item in records:
                    for dependency in item.source_dependencies:self._add(dependency)
                updates["memory_context"]=context
            else:
                if getattr(self.permissions,'role_space_policy',False) and (context.tail or context.snapshot is not None):
                    raise PermissionResolutionError("java_memory_authorization_required",403)
                # Explicit historical providers retain their isolated contract.
                tail = []
                for item in context.tail:
                    if item.provenance_complete and self._inherit_if_allowed(item.source_dependencies):
                        tail.append(item)
                snapshot = context.snapshot
                if snapshot is not None and (not snapshot.provenance_complete or not self._inherit_if_allowed(snapshot.source_dependencies)):
                    snapshot = None
                updates["memory_context"] = context.model_copy(update={"tail": tail, "snapshot": snapshot})
        return self.request.model_copy(update=updates)

    def _inherit_if_allowed(self, dependencies) -> bool:
        try:
            for dependency in dependencies:
                self._check_one(dependency)
        except PermissionResolutionError as exc:
            if exc.status_code in {403, 404, 409}:
                return False
            raise
        for dependency in dependencies:
            self._add(dependency)
        return True

    def _add(self, dependency: SourceDependency):
        key = (dependency.source_type, dependency.doc_id, dependency.knowledge_base_id, dependency.version_id, dependency.version, dependency.content_hash, dependency.content_kind)
        with self._lock:
            self._dependencies[key] = dependency

    @observe('guard.prepare')
    def prepare_tool(self, name: str, arguments: dict[str, Any]) -> dict[str, Any]:
        self.check_dependencies()
        arguments = dict(arguments)
        if name in {"search_documents", "find_documents"}:
            filters = dict(arguments.get("filters") or {})
            candidates = filters.get("doc_ids", filters.get("doc_id"))
            if isinstance(candidates, str):
                candidates = [candidates]
            if "doc_ids" in filters and "doc_id" in filters:
                singular = filters["doc_id"]
                singular = [singular] if isinstance(singular, str) else singular
                candidates = [value for value in candidates if value in singular]
            filters.pop("doc_id", None)
            # Runtime PermissionService delegates space scope to Java. Explicit
            # historical injected providers can retain their stronger, old check.
            selector = getattr(self.permissions, 'get_searchable_doc_ids_strict',
                               self.permissions.get_accessible_doc_ids_strict)
            filters["doc_ids"] = selector(self.user_id, doc_ids=candidates)
            arguments["filters"] = filters
        elif name == "get_document":
            doc_ids = arguments.get("doc_ids")
            if (not isinstance(doc_ids, list) or not 1 <= len(doc_ids) <= 20
                    or any(not isinstance(value, str) or not value for value in doc_ids)):
                raise ValueError("doc_ids must contain 1 to 20 document IDs")
            if set(doc_ids) - set(self.allowed_documents(doc_ids)):
                raise PermissionResolutionError("source_not_found", 404)
        elif name == "read_attachment_context":
            context = getattr(self.request, "attachment_context", None)
            if context is None or not context.allowed_attachment_ids:
                raise PermissionResolutionError("private_source_not_found", 404)
            selected = context.selected_attachment_ids or context.allowed_attachment_ids
            for attachment_id in selected:
                self._authorize_attachment(attachment_id)
        elif name.startswith("wiki_"):
            # Derived Wiki pages have no complete transitive lineage contract yet.
            # Never pass their titles/summaries to the model as authorized context.
            raise PermissionResolutionError("wiki_provenance_unavailable", 503)
        return arguments

    @observe('guard.rerank_sources')
    def validate_rerank_candidates(self, name: str, rows: list):
        # Validate candidate space access, independently of document content.
        # Unselected ranking candidates are not answer evidence dependencies.
        validation = AccessGuard(self.permissions, self.request, self.trace_id)
        validation.capture_tool(name, {'items': rows}, [])

    @observe('guard.capture')
    def capture_tool(self, name: str, data: dict | None, evidence: list, *, reuse_knowledge_snapshots=False):
        records = [item.model_dump() for item in evidence]
        data = data or {}
        for key in ("documents", "sections", "items"):
            records.extend(item for item in data.get(key, []) if isinstance(item, dict))
        if isinstance(data.get("document"), dict):
            records.append(data["document"])
        for record in records:
            doc_id = str(record.get("doc_id") or record.get("document_id") or record.get("attachment_id") or "")
            if not doc_id:
                if any(record.get(key) for key in ("content", "text", "summary", "title")):
                    raise PermissionResolutionError("source_provenance_unavailable", 503)
                continue
            source_type = "personal" if record.get("source_scope") == "personal" or record.get("source_type") == "personal" or name == "search_library" else "attachment" if record.get("attachment_id") or name in {"search_attachments", "read_attachment_context"} else "knowledge"
            values = {key: record.get(key) for key in ("knowledge_base_id", "document_id", "version_id", "content_hash")}
            values["version"] = record.get("source_version") or record.get("version")
            values["content_kind"] = record.get("content_kind", "excerpt")
            if source_type == "knowledge" and self._historical_policy():
                actual = self._knowledge_snapshot(doc_id)
                document = self.permissions.source_provider._load(doc_id)
                text = record.get("content") or record.get("chunk_text") or record.get("text") or record.get("snippet") or record.get("match_summary")
                # Discovery may return a title when no content passage matched.
                # This is metadata, not an original excerpt; only the exact
                # current title is permitted, and only for discovery records.
                title_only = name == "find_documents" and str(record.get("chunk_id") or "").endswith("::document") and text == document.get("title")
                if text and not title_only and not self._matches_original(str(text), document):
                    raise PermissionResolutionError("source_evidence_changed", 409)
                if record.get("title") and record["title"] != document.get("title"):
                    raise PermissionResolutionError("source_evidence_changed", 409)
                if values["content_hash"] is not None and values["content_hash"] != actual.get("content_hash"):
                    raise PermissionResolutionError("document_version_changed", 409)
                if values["version"] is not None and str(values["version"]) != str(actual.get("source_version")):
                    raise PermissionResolutionError("document_version_changed", 409)
                values["version"] = actual.get("source_version")
                values["content_hash"] = actual.get("content_hash")
            dependency = SourceDependency(source_type=source_type, doc_id=doc_id, **values)
            self._add(dependency)
        self.check_dependencies()

    def _historical_policy(self):
        return getattr(getattr(self.permissions, "source_provider", None), "mode", None) in {"native", "approved_snapshot"}

    def _knowledge_snapshot(self, doc_id: str) -> dict:
        from toolset.tool_layer.evidence_metadata import source_metadata
        document = self.permissions.source_provider._load(doc_id)
        if document is None:
            raise PermissionResolutionError("source_not_found", 404)
        metadata = source_metadata(document)
        if not metadata.get("content_hash"):
            raise PermissionResolutionError("source_provenance_unavailable", 503)
        return metadata

    @staticmethod
    def _matches_original(text: str, document: dict) -> bool:
        # Missing index provenance never licenses rebinding stale text to the
        # current version. Compare against the actual source projection first.
        body = str(document.get("content") or "")
        if text.strip() and text.strip() in body:
            return True
        chunks = sorted((c for c in document.get("chunks", []) if isinstance(c, dict)),
                        key=lambda c: int(c.get("index", 0)))
        if not body and text == "\n\n".join(str(c.get("text") or c.get("chunk_text") or "") for c in chunks):
            return True
        return any(bool(text.strip()) and text.strip() in str(c.get("text") or c.get("chunk_text") or "").strip()
                   for c in document.get("chunks", []) if isinstance(c, dict))

    def _check_one(self, dependency: SourceDependency, *, permission_checked: bool = False):
        if dependency.source_type == "knowledge":
            if not permission_checked and dependency.doc_id not in self.allowed_documents([dependency.doc_id]):
                raise PermissionResolutionError("source_not_found", 404)
            if self._historical_policy():
                current = self._knowledge_snapshot(dependency.doc_id)
                if not dependency.content_hash:
                    raise PermissionResolutionError("source_provenance_unavailable", 403)
                if dependency.content_hash != current.get("content_hash") or (dependency.version is not None and str(dependency.version) != str(current.get("source_version"))):
                    raise PermissionResolutionError("document_version_changed", 409)
            return
        self.permissions.require_active_actor(self.user_id)
        if dependency.source_type == "personal":
            raise PermissionResolutionError("personal_library_removed", 410)
        attachment_id = dependency.doc_id.removeprefix("attachment:")
        remote = self._authorize_attachment(attachment_id)
        if not dependency.content_hash or dependency.version is None:
            raise PermissionResolutionError("source_provenance_unavailable", 403)
        if str(remote.get("evidence_version")) != str(dependency.version):
            raise PermissionResolutionError("document_version_changed", 409)
        if dependency.content_kind == "file":
            if remote.get("sha256") != dependency.content_hash:
                raise PermissionResolutionError("document_version_changed", 409)
        else:
            evidence = self._private_source(attachment_id, evidence=True)
            if not any(item.get("content_hash") == dependency.content_hash for item in evidence.get("items", [])):
                raise PermissionResolutionError("document_version_changed", 409)

    def _authorize_attachment(self, attachment_id):
        remote = self._private_source(attachment_id)
        context = getattr(self.request, "attachment_context", None)
        allowed_ids = context.allowed_attachment_ids if context else []
        allowed = remote.get("owner_id") == self.user_id and (
            remote.get("scope") == "draft" and attachment_id in allowed_ids
            or remote.get("scope") == "chat" and remote.get("chat_id") == self.request.session_id)
        if not allowed or remote.get("status") not in {"ready", "needs_review"} or remote.get("deleted"):
            raise PermissionResolutionError("private_source_not_found", 404)
        expiry = remote.get("expires_at")
        if expiry is not None and int(expiry) <= int(time.time()):
            raise PermissionResolutionError("private_source_not_found", 404)
        return remote

    def _private_source(self, storage_id, *, evidence=False):
        record = self.permissions.attachment(self.user_id, self.request.session_id, storage_id)
        return {"items": record.get("items", [])} if evidence else record

    @observe('guard.dependencies')
    def check_dependencies(self):
        with self._lock:
            dependencies = list(self._dependencies.values())
        # Batch only within this check boundary, never reuse a positive grant
        # across tool/model/persistence boundaries. Multiple chunks from one
        # source must not issue duplicate upstream checks in the same phase.
        knowledge_ids = list(dict.fromkeys(d.doc_id for d in dependencies if d.source_type == "knowledge"))
        if knowledge_ids:
            if set(knowledge_ids) != set(self.allowed_documents(knowledge_ids)):
                raise PermissionResolutionError("source_not_found", 404)
        else:
            self.allowed_documents([])
        for dependency in dependencies:
            self._check_one(dependency, permission_checked=True)

    def provenance(self) -> EvidenceProvenance:
        self.check_dependencies()
        with self._lock:
            dependencies = list(self._dependencies.values())
        return EvidenceProvenance(complete=True, dependencies=dependencies, trace_id=self.trace_id)
