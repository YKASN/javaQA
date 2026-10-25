# javaQA repository rules

This is an independent repository bound to `https://github.com/YKASN/javaQA.git`. Never change, delete or reuse the original `C:/Users/Hola/Desktop/Q&A/AI-QA-Assistant` checkout or its Git configuration. Its work was committed as `0c770fd`.

The current product excludes Deep Research, administration pages, Topic workspaces and Personal Library. Do not reintroduce their endpoints, UI, scheduling or personal-library upload side effects. See README and the current access/evidence architecture, integration contract and runbook. Historical Q1 specifications and dated acceptance reports are preserved evidence and do not define current runtime behavior.

Keep server-owned enabled identity, CSRF, local ACL intersected with native Confluence read permission and explicit user/site bindings. No browser authorization contexts, anonymous fallback, admin source bypass or positive-grant cache. Preserve request-local ContextVars across thread pools.

Saved Chat/favorite snapshot browsing follows current local identity, visibility/ownership checks without source-native/hash revalidation. New model calls, answer release, Memory reuse and citation Reader must recheck sources and version/hash. Unknown lineage and retired personal evidence must never be trusted for reuse. Topic membership no longer grants Chat access. Attachments support draft/chat scope only, with owner, expiry, version/hash, parser and review checks.

Never commit populated environments, source exports, model weights or runtime databases. Use isolated project-specific runtime paths, collections and volumes; do not delete original runtime data or reset another checkout. Keep historical migrations/tables rather than introducing destructive drops. `RESEARCH_DOCUMENTS_DIR` is a legacy enterprise document-path name, not an enabled Research feature.

Run `python -m pytest` from `agent/`; run `pnpm test`, `pnpm exec vue-tsc -p tsconfig.app.json --noEmit`, `pnpm build` from `frontend/`. Use an isolated `TURSO_DATABASE_URL` for build because it applies local migrations. Default tests, fixtures, expected answers and grading are English. Codex reviews cases; external grading APIs require explicit user authorization. Separate automated runtime pass, answer quality, browser review and repeated stability; never modify historical scores to claim new acceptance.

Do not merge or push without user authorization. Component instructions remain applicable within this reduced product scope.
