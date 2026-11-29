# Only infrastructure. No workspace, Python/CUDA, Node, models, .env or business data.
FROM redis:7.4-alpine AS redis
FROM quay.io/coreos/etcd:v3.5.5 AS etcd
FROM minio/minio:RELEASE.2023-03-20T20-16-18Z AS minio
FROM milvusdb/milvus:v2.3.15
ARG INFRA_BUILD_PROXY
ENV DEBIAN_FRONTEND=noninteractive ROCKETMQ_HOME=/opt/rocketmq
RUN if [ -n "$INFRA_BUILD_PROXY" ]; then export http_proxy="$INFRA_BUILD_PROXY" https_proxy="$INFRA_BUILD_PROXY"; fi; \
    apt-get update -o Acquire::Retries=0 -o Acquire::http::Timeout=20 && \
    apt-get install -y --no-install-recommends mysql-server-8.0 openjdk-17-jre-headless && \
    rm -rf /var/lib/apt/lists/* /var/lib/mysql/*
# Redis keeps its musl loader and libraries; Ubuntu's glibc is not replaced.
COPY --from=redis /usr/local/bin/redis-server /usr/local/bin/redis-cli /opt/redis/bin/
COPY --from=redis /lib/ld-musl-x86_64.so.1 /opt/redis/lib/ld-musl-x86_64.so.1
COPY --from=redis /usr/lib/libssl.so.3 /usr/lib/libcrypto.so.3 /opt/redis/lib/
COPY --from=etcd /usr/local/bin/etcd /usr/local/bin/etcdctl /usr/local/bin/
COPY --from=minio /opt/bin/minio /usr/local/bin/minio
# Build context is prepared on D: with only these files and installed MQ libraries.
COPY rocketmq-lib/ /opt/rocketmq/lib/
COPY infra-entrypoint.sh /usr/local/bin/infra-entrypoint
RUN chmod 755 /usr/local/bin/infra-entrypoint && mkdir -p /opt/rocketmq/conf
ENV LD_PRELOAD=""
LABEL io.javaqa.purpose="isolated-infrastructure-test" io.javaqa.rocketmq="5.3.2"
ENTRYPOINT ["/tini", "--", "/usr/local/bin/infra-entrypoint"]
CMD ["help"]
