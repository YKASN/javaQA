# Unified infrastructure test image

This image contains database/cache/MQ runtimes only. Local Java/Maven, Python/CUDA, Node/pnpm, JMeter and models remain local. It does not replace the current daily services automatically.

Build context must be prepared on D:/javaqa-runtime/ with only Dockerfile, infra-entrypoint.sh and the verified installed RocketMQ5.3.2 `lib/` jars renamed `rocketmq-lib/`. Do not use the repository root as context or copy component environments, models, databases or exports into an image.

Build with Docker's local image store (existing Milvus2.3.15, etcd3.5.5, MinIO2023 and Redis7.4 bases). MySQL8.0 and the MQ Java17 runtime come from Ubuntu's signed apt repositories. Record actual installed patch versions and the final image digest before accepting the image. Roles are independent containers using the same image, preserving separate MySQL, cache Redis, quota Redis, MQ and vector stores.

**Read the current TEST-PREP result before use. A Dockerfile is not proof that an image built or passed tests.** Supply generated test credentials only at runtime and use fresh D-drive directories. Never point it at daily MySQL or Milvus files, and never clear quota Redis UNKNOWN reservations.
