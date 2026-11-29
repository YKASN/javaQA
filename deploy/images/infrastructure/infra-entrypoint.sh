#!/bin/sh
set -eu
role=${1:-help}; shift || true
case "$role" in
  mysql)
    : "${MYSQL_ROOT_PASSWORD:?Inject a test password at runtime}"
    mkdir -p /var/run/mysqld /var/lib/mysql
    chown mysql:mysql /var/run/mysqld /var/lib/mysql
    if [ ! -d /var/lib/mysql/mysql ]; then
      mysqld --initialize-insecure --user=mysql --datadir=/var/lib/mysql
      mysqld --user=mysql --skip-networking --socket=/var/run/mysqld/init.sock & init_pid=$!
      trap 'kill "$init_pid" 2>/dev/null || true' EXIT
      for n in $(seq 1 60); do mysqladmin --socket=/var/run/mysqld/init.sock ping --silent && break; sleep 1; done
      # Password is generated as hex by the setup tool; reject SQL metacharacters.
      case "$MYSQL_ROOT_PASSWORD" in *[!a-fA-F0-9]*) echo 'Use a generated hex test password' >&2; exit 2;; esac
      mysql --socket=/var/run/mysqld/init.sock -uroot <<SQL
ALTER USER 'root'@'localhost' IDENTIFIED BY '$MYSQL_ROOT_PASSWORD';
CREATE USER 'javaqa'@'%' IDENTIFIED BY '$MYSQL_ROOT_PASSWORD';
CREATE DATABASE javaqa_test CHARACTER SET utf8mb4;
GRANT ALL ON javaqa_test.* TO 'javaqa'@'%';
SQL
      kill "$init_pid"; wait "$init_pid"; trap - EXIT
    fi
    exec mysqld --user=mysql --bind-address=0.0.0.0 --datadir=/var/lib/mysql "$@";;
  redis)
    exec /opt/redis/lib/ld-musl-x86_64.so.1 --library-path /opt/redis/lib /opt/redis/bin/redis-server "$@";;
  etcd) exec etcd "$@";;
  minio) exec minio "$@";;
  milvus) export LD_PRELOAD=/milvus/lib/libjemalloc.so; exec /milvus/bin/milvus run standalone "$@";;
  namesrv|broker|proxy)
    case "$role" in namesrv) main=org.apache.rocketmq.namesrv.NamesrvStartup;; broker) main=org.apache.rocketmq.broker.BrokerStartup;; proxy) main=org.apache.rocketmq.proxy.ProxyStartup;; esac
    exec java -Xms128m -Xmx512m -Drocketmq.home.dir=/opt/rocketmq -Duser.home=/data -cp '/opt/rocketmq/conf:/opt/rocketmq/lib/*' "$main" "$@";;
  help) echo 'Roles: mysql redis etcd minio milvus namesrv broker proxy. Use isolated persistent mounts; never mount current daily data.';;
  *) echo "Unknown infrastructure role: $role" >&2; exit 2;;
esac
