# Java backend migration — 2026-10-25

The user authorized moving both Agent-coupled backend services and the complete `frontend/server` business layer into a new root `backend`. The frontend is now static Vue. Spring Boot owns identity/session/CSRF, business records, chats and final answer release, attachment storage/encryption/versioning, current local grants and persisted Memory. Python remains an internal computation provider with live Java authority callbacks.

The old Nitro API/server and coupled Python private-file/config/worker/migration entry points are removed. Existing parser/retrieval/grounding code remains, along with offline storage helpers used by ingestion and historical tests. Legacy SQL migration journals were moved intact to `backend/legacy-web-migrations` without rewriting historical scores/reports. The independent javaQA Git remote remains unchanged; the original project checkout is not modified.

This is fresh Java application storage, not an old-database conversion. There is no automatic import of original users/chats/library/topic records or Fernet-encrypted Python attachments. Java uses AES-256-GCM with a separate key and only new `app_*` tables. Existing databases/volumes/indexes are not deleted or shared. Account/native bindings and local document grants must be provisioned before enterprise Q&A works.

The removed distributed Nitro run/Redis-worker protocol is not carried forward. Current servlet sessions/execution handles are process-local. Java buffers model text until complete provenance, citation binding and live release checks succeed. Invalid, partial or no-context answers do not create successful assistant records. Branches preserve saved canonical text; attachments retain their original chat binding, so another chat cannot use that private evidence as model context.

Automated verification covers real Java controllers/security/JDBC/encryption with a controlled Python HTTP provider, real Python parser RPC contracts, source/Memory/grounding regressions, and static Vue tests/typecheck/build. These tests do not establish real model/native/Milvus quality acceptance. Historical acceptance scores remain unchanged. Production data conversion, multi-instance session persistence and a fresh real-model acceptance campaign are separate work.

A reproducible live computation smoke is available: build `mvn -f backend/pom.xml package`, then run `python backend/scripts/smoke_compute.py`. It starts the packaged Java app and real Python text parser over HTTP using temporary ports/data and generated secrets, tests session/CSRF, upload/parse, encryption, chat binding, internal authority and deletion, then removes its own temporary state. It does not initialize model/Milvus/native source services.

## Local verification record

On 2026-10-25: Java 13 integration tests passed; Agent 439 passed / 1 skipped; retrieval/parser/storage suites 537 passed / 2 skipped with 17 subtests passed; Vue 79 tests across 18 files passed; Vue typecheck and static production build passed. The live Java/Python parser smoke passed. Skipped cases are not counted as passes. Existing third-party deprecation/CSS parsing and large static bundle warnings remain. These are automated contract/component results, not real model answer-quality or native Confluence/Milvus acceptance.

The old ignored frontend/.output cache could not be removed because automatic approval returned blocked by policy. Current static builds use frontend/dist and do not execute that cache.
