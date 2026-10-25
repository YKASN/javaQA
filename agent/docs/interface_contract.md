# javaQA Web-Agent interface

The current [API contract](API_CONTRACT.md) and cross-component [integration contract](../../docs/access-evidence/access-evidence-integration.md) define the reduced product as of 2026-10-25.

Only enterprise knowledge and conversation attachments are available for retrieval. Browser input cannot supply authorization, Memory or private-source contexts. The BFF establishes enabled identity, CSRF, Chat ownership, Snapshot/Tail lineage and attachment allowlists. The Agent revalidates current source permissions/hash/version at each model and release boundary. Saved snapshots stay readable under the established local browsing policy.

Research jobs/plans/reports, Topic summaries/members/document pools and Personal Library APIs and their UI are removed. Branch follow-ups create ordinary owner-bound chats. Uploads create only chat attachments. Shared runtime has Chat workers and authenticated resumable Chat SSE; it has no Research worker.

Retired database tables/migrations remain for preservation only. Historical documents describe the original product and do not override this interface.
