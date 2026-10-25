# javaQA Agent API contract

Current scope: 2026-10-25. Research APIs and Topic summarization are removed. No Research dispatcher or worker runs at startup. Personal Library search and private library activation are removed.

Public business routes require the server bearer key. `/api/chat` and `/api/chat/stream` use the current Chat request/response schema; public requests reject internal Memory and attachment context. `/api/chat/history` returns 410 because global audit text is not scoped history. `/api/tools` lists registered tool metadata. The BFF owns persisted transcripts.

Token-protected `/api/internal/chat/retrieval` and its stream variant receive server-owned identity, Snapshot/Tail Memory and optional attachment context. `retrieval_sources` accepts only enterprise knowledge and conversation attachments. Personal-library contexts are rejected. Legacy Topic context is sanitized and never used as model evidence.

Enterprise `/api/access/**` resolves current enabled identity, local ACL and native Confluence permissions, including exact source hash/version for body reads. Private file APIs mount under `/private-files`; new uploads support draft/chat scope only and do not create companion library documents. Moving draft attachments into a chat requires an explicit chat ID. BFF requests remain protected by session, CSRF and owner checks.

JSON and SSE share Fast/Thinking business pipelines. Fast uses original-query retrieval and one configured generation call. Thinking uses one bounded tool/model loop and local MiniCheck verification. Failures never release rejected answers. See [mode contract](chat_mode_contract.md) and the current [integration contract](../../docs/access-evidence/access-evidence-integration.md).
