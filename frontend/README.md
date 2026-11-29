# javaQA Web

Static Vue/Vite UI for chat, favorites, sources and attachments. Java in `../backend` owns authentication and business APIs; there is no Nitro server or database migration step here.

Install with `pnpm install --frozen-lockfile`; copy `.env.example` to `.env` to set `JAVA_BACKEND_URL`. Run `pnpm dev` after Java/Python start, or use the repository launcher. Production `pnpm build` produces `dist/`; serve it with SPA fallback and proxy `/api` to Java. Never expose Python/internal callbacks publicly or put secrets in Vite variables.

Checks: `pnpm test`, `pnpm exec vue-tsc -p tsconfig.app.json --noEmit`, `pnpm build`. Business API/security contracts now live in Java integration tests. See the root runbook for Java-owned storage/session configuration.
