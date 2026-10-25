# javaQA Web-Agent integration

Current scope: 2026-10-25. Dedicated `/api/research/**`, `/api/topics/**`, `/api/library/**` and `/api/admin/**` handlers and their pages are removed. The Agent no longer registers Research routes or `/api/topics/summarize`. The private service no longer exposes library search/activation.

The retained BFF APIs cover authenticated Chat creation, transcripts, answer streams, modes, branches, selection follow-ups, favorites, enterprise documents and chat attachments. Branches create ordinary owner-bound chats, without creating Topic records. The browser cannot create private-source contexts or persistent Memory payloads.

Agent endpoints include `/health`, `/ready`, `/api/chat`, `/api/chat/stream`, `/api/tools`, `/api/access/**` and token-protected `/api/internal/**` Memory/chat endpoints. `/api/chat/history` remains quarantined. Internal retrieval source selection is limited to `enterprise_kb` and `conversation_attachment`; `personal_library` selection and its context are rejected. Legacy Topic fields are sanitized and never enter model prompts.

BFF-to-Agent authentication uses shared `AGENT_API_KEY` and `AGENT_INTERNAL_TOKEN`. Chat uploads use server-only `ATTACHMENT_INTERNAL_SECRET` and support `draft`/`chat` scope. No upload creates a knowledge base, library document or companion version. Version/hash-bound message evidence remains the Reader authority.

Shared mode returns a Chat run and resumes via `/api/chat-runs/{id}/events`. Run creation, workers and subscriptions enforce enabled identity and direct ownership. No Research dispatcher, worker, event stream or graph checkpoint is used. Historical migration tables remain; there is no destructive migration.

Keep local source ACL, native permission, ContextVar propagation, Snapshot/Tail provenance, source version/hash and final answer release checks. Default automated questions and fixtures are English. Historical reports retain their original results and are not evidence for the reduced product.
