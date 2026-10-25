# javaQA

An independent repository for enterprise knowledge Q&A, based on a source copy of AI-QA-Assistant. Git history and remotes are independent of the original project.

## Product scope

The application provides Fast and Thinking chat, enterprise Confluence retrieval, conversation attachments, saved chats, favorites, selection follow-ups and citation reading. Deep Research, the administration UI, Topic workspaces and Personal Library were removed on 2026-10-25. Attachments are retained only for their chat; uploading does not create a personal knowledge-base document.

The Vue/Vite frontend and Nitro BFF live in `frontend/`. The FastAPI Agent lives in `agent/`; `toolset/`, `data-pipeline/` and `data-persistence/` supply retrieval, parsing and storage. Run `python -m app` from the repository root and `pnpm dev` from `frontend/`. Infrastructure is configured separately with Docker Compose.

## Configuration

Use `agent/.env.example` and `frontend/.env.example` as templates. Keep populated environments, model weights, runtime databases and source exports outside Git. Configure fresh runtime paths for this project; do not point at the original project's database or collections.

The BFF and Agent share `AGENT_API_KEY`, `AGENT_INTERNAL_TOKEN` and one Web database (`TURSO_DATABASE_URL` / `WEB_SQLITE_PATH`). Enterprise retrieval requires local ACLs intersected with current Confluence read permissions, explicit native account bindings and `SOURCE_ACCESS_MODE=native`. Removing administration pages does not remove or bypass these checks. Provision identities and ACLs through the existing deployment/SSO and database configuration.

`ATTACHMENTS_ENABLED=true` enables chat uploads. The Agent hosts `/private-files`; the BFF uses `ATTACHMENT_INTERNAL_SECRET`. `ATTACHMENT_ENCRYPTION_KEY` stays on the Agent. `AI_QA_DATA_DIR`, `RESEARCH_DOCUMENTS_DIR` (legacy name for the enterprise document directory), `BM25_INDEX_PATH` and `ATTACHMENT_DATA_DIR` must refer to this project's isolated data. No Research runtime uses that legacy document-path setting.

## Verification

From `agent/`: `python -m pytest`.

From `frontend/`: `pnpm install --frozen-lockfile`, `pnpm test`, `pnpm exec vue-tsc -p tsconfig.app.json --noEmit`, `pnpm build`. Build runs local migrations, so use a disposable `TURSO_DATABASE_URL` for verification.

See the current [architecture](docs/access-evidence/access-evidence-architecture.md), [API integration](docs/access-evidence/access-evidence-integration.md), [runbook](docs/access-evidence/access-evidence-runbook.md) and [cleanup record](docs/feature-cleanup-20261025.md). Dated acceptance reports and Q1 specifications describe historical versions; their scores do not establish acceptance of javaQA.
