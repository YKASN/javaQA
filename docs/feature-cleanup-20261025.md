# javaQA feature cleanup — 2026-10-25

javaQA is a new Git repository at `YKASN/javaQA`, created from a source copy. The original `Q&A/AI-QA-Assistant` directory remains bound to its original remote; its pending work was checkpointed as `0c770fd` before the new repository was initialized.

Removed product features: Deep Research, administration pages (including legacy file/dashboard/pipeline management pages), Topic workspaces and Personal Library. Their dedicated pages, endpoints, components and Research execution modules are deleted. Chat startup no longer constructs the Research scheduler. Uploads no longer duplicate data into a personal library. Chat branching and selection follow-ups remain owner-scoped ordinary chats.

Kept capabilities: Fast/Thinking Q&A, enterprise retrieval, login/session/CSRF, native/local source permissions, chat attachments/parsing, saved chats/favorites, citation reading and Snapshot/Tail Memory. Ordinary chat shares citation-mark formatting with the removed report UI; that formatter remains under `citationMarkdown.ts`.

Historical report scores, Q1 specifications, migration history and runtime data are preserved. Legacy personal evidence cannot be reused for generation or citation reading. Topic membership no longer grants Chat access. No source grants, original database, vector collection or volume is deleted. `RESEARCH_DOCUMENTS_DIR` survives solely as the existing enterprise document-path setting.

Automated tests use controlled providers and isolated temporary databases. Real model/native-permission quality, browser UI review and repeat stability require a separate acceptance run. No merge or remote push is performed by this cleanup.

## Validation of the reduced product

- Agent default suite: 438 passed, 2 skipped.
- Toolset, Data Pipeline and Data Persistence: 547 passed, 2 skipped; 17 subtests passed.
- Frontend: 211 passed, 1 skipped across 45 files.
- `vue-tsc -p tsconfig.app.json --noEmit`: passed.
- `pnpm build`: passed using a new disposable SQLite database outside the checkout.

Skipped tests require external shared Redis/PostgreSQL infrastructure or other optional integration prerequisites. These deterministic checks do not establish live model/native-permission quality, browser layout approval or repeat stability. The original checkout remains clean after its checkpoint commit; the new repository starts with a root commit and has no inherited Git history or object alternates.
