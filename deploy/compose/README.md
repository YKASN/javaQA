# Infrastructure Compose definitions

- `infrastructure.yml`: inherited local Milvus/etcd/MinIO/optional Redis stack.
- `acceptance.yml`: isolated Milvus acceptance stack with explicit external `AI_QA_ACCEPTANCE_VOLUME_ROOT` and ports 19539/9099.
- `scaling.yml`: inherited optional PostgreSQL/Redis integration fixtures; this does not enable the removed Nitro worker protocol.

These files contain infrastructure, not the Vue/Java/Python application. Start application processes with `scripts/start.*`. The obsolete root docker-start scripts were removed because they incorrectly claimed to start the whole product.

Use an explicit project name and inspect ports/container names/mounts before starting any stack. For example, from root: `docker compose -p javaqa-acceptance -f deploy/compose/acceptance.yml config` validates the isolated acceptance configuration after the required external data directory is exported. Do not reuse or delete original project volumes/indexes. Moving these files does not move or alter any existing container data, and this cleanup does not run Docker commands.
