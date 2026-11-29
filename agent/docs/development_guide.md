# javaQA development guide

This is the independent repository at https://github.com/YKASN/javaQA.git. The original AI-QA-Assistant checkout and its remote remain unchanged. Never copy or restore its Git directory into this project.

Use `main` as the initial repository branch and `codex/` prefixes for future task branches unless the user requests another name. Do not merge or push without explicit user authorization. Cross-component product cleanup is authorized by the current task; normal changes should keep interfaces, configuration examples and consumer documentation synchronized.

The current product retains Fast/Thinking enterprise Q&A, Chat attachments, persistent Snapshot/Tail Memory, saved chats/favorites and source-bound citations. Deep Research, administration pages, Topic workspaces and Personal Library are removed. Historical Q1/partner documents are evidence of the original product, not current configuration or acceptance.

Follow root AGENTS.md for session/CSRF, local space source permission, provenance and runtime isolation. Never commit credentials, exports, model weights or runtime databases. Tests use temporary storage and controlled providers; real quality acceptance must use actual infrastructure and Codex per-case review.

Run `python -m pytest` from `agent/`. Run `pnpm test`, `pnpm exec vue-tsc -p tsconfig.app.json --noEmit` and `pnpm build` from `frontend/`; the build is static and has no database side effects. Run impacted Toolset, Pipeline and Persistence suites when changing their interfaces. Report skipped integrations and remaining manual/real-model coverage honestly.
