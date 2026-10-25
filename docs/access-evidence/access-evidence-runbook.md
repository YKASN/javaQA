# javaQA development runbook

Current scope: 2026-10-25. Use this runbook for the independent javaQA repository. Historical Research and Personal Library runbooks are not current configuration.

1. Install Python dependencies with `python -m pip install -r requirements.txt` and Web dependencies with `pnpm install --frozen-lockfile` from `frontend/`.
2. Configure new ignored environments using component `.env.example` files. Give javaQA its own database, source/document paths, private-file storage and vector collections. Do not delete or reuse original project volumes/indexes. `LOCAL_EMBEDDING_MODEL_DIM` must match actual embedding and collection schemas.
3. Web `TURSO_DATABASE_URL` and Agent `WEB_SQLITE_PATH` refer to the same new database. Apply the migration journal with `pnpm db:migrate`. Historical Topic/library tables remain unused; no DROP operation is part of cleanup.
4. Configure native Confluence access with `SOURCE_ACCESS_MODE=native`, ignored `CONFLUENCE_AUTH_ENV_FILE` and explicit account/site bindings. Provision enabled identities and local ACLs using deployment/database configuration; the administration UI is absent.
5. Share `AGENT_API_KEY` / `AGENT_INTERNAL_TOKEN` between Web and Agent. For attachments, enable `ATTACHMENTS_ENABLED` and share `ATTACHMENT_INTERNAL_SECRET`; only Agent needs the encryption key. Uploads remain chat-scoped.
6. Start infrastructure separately. Run `python -m app` from the root and `pnpm dev` from `frontend/`. Check Agent `/health`, `/ready` and authenticated chat/source endpoints. `/ready` checks retrieval preload, not answer quality.
7. For shared mode, use explicit Web/shared-storage migrations, then `python -m cluster_worker relay` and `python -m cluster_worker chat` from `agent/`. Research workers and checkpoint setup are removed.

Verification: run `python -m pytest` in `agent/`; run `pnpm test`, `pnpm exec vue-tsc -p tsconfig.app.json --noEmit`, `pnpm build` in `frontend/`. Build applies migrations, so verify against a new disposable `TURSO_DATABASE_URL`. Never point mutating tests at original runtime data. Development login/insecure cookies remain loopback-only settings.

A real product acceptance run must use actual answer models, embedding/Milvus, parser, session/CSRF and native permissions. Codex reviews each answer; do not call an external grading API without explicit user authorization. Historical Q1/partner reports and their scores remain unchanged.
