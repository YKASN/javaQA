# javaQA Web

Vue/Vite client and Nitro BFF for ordinary enterprise Q&A. Current pages cover Chat, Favorites, enterprise source reading and chat attachment reading. Research, Topic, Personal Library and administration pages and dedicated APIs have been removed.

Use `pnpm install --frozen-lockfile`, then `pnpm dev`. Configure a fresh Web database, server-owned session identity, Agent credentials and optional attachment secret using `.env.example`. Never reuse the original project's database during tests. Database migration history remains for compatibility; no cleanup operation drops saved records.

Run `pnpm test`, `pnpm exec vue-tsc -p tsconfig.app.json --noEmit` and `pnpm build`. Build applies SQLite migrations unless PostgreSQL is configured; use an isolated database for build verification. Optional shared runtime retains Chat workers and resumable streams only.

Owned chats and favorites read persisted snapshots without source revalidation. New answers, Memory reuse and citation Reader recheck current permissions and evidence versions. Old personal evidence cannot be reused as a generation or Reader source. Topic membership no longer grants Chat access.

See the [integration contract](../docs/access-evidence/access-evidence-integration.md).
