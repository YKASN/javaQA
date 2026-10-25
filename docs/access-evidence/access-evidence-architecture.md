# javaQA access and evidence architecture

Current scope: 2026-10-25. javaQA is an independent repository; Deep Research, administration UI, Topic workspaces and Personal Library are removed.

The browser authenticates through the BFF. The BFF derives an enabled user from its server session, checks CSRF for mutations and ownership for private Chat operations, and calls the Agent with server-side bearer/internal secrets. Topic membership cannot grant access to another user's chat. Enterprise documents retain local ACL intersected with native Confluence read permission and explicit user/site bindings; administrator status never grants source-native access.

Chat supports enterprise sources and selected chat attachments. Uploads create no personal-library companion version. Attachment ownership, chat scope, expiry in epoch seconds, source version/hash, parsing and review checks remain. Removed topic/library attachment scopes cannot be created or promoted. Historic schema tables and migrations remain to avoid destructive data loss, but have no product API.

Ordinary saved Chat lists/transcripts/favorites read persisted snapshots after local identity and applicable visibility/ownership checks. Source revocation does not hide those snapshots. Model calls, new answer release, Memory reuse and citation Reader retain live source/version/hash checks. Unknown lineage is never promoted to trusted evidence. Historical personal evidence fails closed for reuse and citation reading.

ContextVar guards cross thread-pool boundaries; no shared last-request state or positive-grant cache is allowed. Optional caches contain content, never authorization. Shared execution supports Chat leases and resumable SSE only.

Historical acceptance reports describe the upstream feature set and are not current javaQA acceptance.
