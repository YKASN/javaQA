# Java 持久层运行与迁移

当前数据权威在 `backend/`：MyBatis/MySQL 保存业务记录、文档完整 JSON（含结构化块/章节）、独立词法 chunk、资源和加密附件 BLOB；Java Milvus SDK 保存与查询向量。Python 的 `backend_data` 只是内部 RPC 客户端，`runtime_support` 只含计算契约、过滤和观测。

## 1. 本机运行

本次已验证原生 MySQL 8.0.43，使用项目独立 `.cache/java-persistence-v1/mysql` 和回环端口13306，数据库 `javaqa`；回归另用 `javaqa_verify`。用户名/口令保存在 ignored 的 `backend/.env`，没有写入报告或提交。重启同一原生实例可运行 `scripts/migrations/start-local-mysql.ps1`，该脚本不会初始化、重置或删除数据库。

新环境可选择 `deploy/compose/mysql.yml` 的隔离Docker模板，先在当前终端提供 `MYSQL_PASSWORD` 与独立的 `MYSQL_ROOT_PASSWORD`，再执行 `docker compose -f deploy/compose/mysql.yml up -d`。本次Docker镜像拉取失败，该部署方式尚未验证；不要把模板当作已通过的容器部署。不能同时让原生实例和Docker占用13306。

`backend/.env` 设置 `SPRING_PROFILES_ACTIVE=mysql`、`BACKEND_DATABASE_URL/USER/PASSWORD` 和原有内部服务密钥/附件加密密钥。Java使用 `MILVUS_HOST/PORT` 及 `JAVA_VECTOR_EVIDENCE_COLLECTION/JAVA_VECTOR_SECTION_COLLECTION`，只能使用本项目隔离集合。现有数据在本机19539端口，Evidence新集合为 `javaqa_evidence_java_v1`。新环境应填写自己的端口。Python不需要数据库口令或Milvus连接。

完成基础设施配置后，使用原项目 `scripts/start.ps1` / `scripts/start.sh` 启动。H2兼容配置仍用于测试；不能把已经有新写入的MySQL直接切回旧H2副本。

## 2. 构建与独立验证

为避免其他构建覆盖正在运行的JAR，可在根目录使用：

```powershell
mvn -f backend/pom.xml -Djavaqa.build.directory=C:/javaqa-runtime/build package
```

将生成的Boot JAR复制到新的固定运行路径再启动，记录SHA-256。`mvn test`只验证默认组件；实际MySQL回归还须在终端提供隔离 `JAVAQA_MYSQL_TEST_URL/USER/PASSWORD`，`MySqlPersistenceTest`未配置时会跳过。命令和口令不得一起粘贴进记录。

## 3. 旧H2与附件迁移

停止旧应用写入，保留旧数据库、附件原件和加密密钥。新MySQL启用后，可使用Java的显式迁移模式；以下路径仅是示例：

```powershell
java -jar C:/javaqa-runtime/backend.jar --spring.profiles.active=mysql --server.port=18084 --javaqa.import.enabled=true --javaqa.import.h2-url=jdbc:h2:file:C:/javaqa-runtime/legacy/backend/database --javaqa.import.attachment-dir=C:/javaqa-runtime/legacy/attachments --javaqa.import.exit=true
```

原数据库账号/口令通过 `JAVAQA_IMPORT_USER/PASSWORD` 提供（映射为 `javaqa.import.*`），目标MySQL和附件密钥仍通过后端环境提供。源H2使用只读/IFEXISTS连接，按外键顺序迁移白名单业务表；同主键数据一致时跳过，冲突则回滚并停止。附件密文原样进入BLOB，并验证AAD/解密/hash。没有自动扩展用户空间授权。报告只打印表计数。

## 4. 文档、旧数据与向量迁移

迁移工具单独使用 `scripts/migrations/requirements-legacy.txt` 的旧只读客户端；不要重新加进Agent依赖。先给该终端设置Java `BACKEND_BASE_URL`、`BACKEND_INTERNAL_TOKEN` 和独立 `BACKEND_CATALOG_TOKEN`。普通问答进程无须publisher token。

```powershell
python scripts/migrations/migrate_legacy_data.py --documents C:/javaqa-runtime/legacy/documents --archive-directory C:/javaqa-runtime/legacy/data --vectors --output artifacts/performance/NEW-ID/import.json
```

工具只接受当前项目内部迁移输入，拒绝原始Q&A checkout。上面的外部示例位置须按实际项目根下路径调整。向量迁移还需指定 `LEGACY_MILVUS_HOST/PORT/COLLECTION`、`LEGACY_SECTION_MILVUS_COLLECTION`；它们是显式迁移输入，不是新的运行时连接配置。原文档逐份往返比较，旧数据文件按内容摘要归档至MySQL BLOB，旧功能保持停用。源码、环境、模型、密钥不应作为数据目录输入。

同一输入可重复执行：相同文档/附件归档/稳定向量主键不增逻辑记录；输入改变或版本冲突不会盲覆盖。当前迁移导出协议适用于小于16000条的集合，超限明确停止，必须另做大集合游标协议。未知/不存在的Evidence集合是硬失败；旧Section集合不存在会明确记为缺失，不自动生成或冒充已迁移。原库/目录/集合都不删除。

## 5. 对账与授权读取

```powershell
python scripts/migrations/verify_java_persistence.py --legacy-bm25 C:/javaQA/.cache/legacy/bm25.pkl --actor dev-user --output artifacts/performance/NEW-ID/parity.json
```

该命令比较授权范围内的数据库BM25与旧索引Top5，以及Java/旧Milvus检索Top5/分数；不调用生成或外部评分。旧pickle必须是本人受控的迁移输入，普通请求不读取pickle。

维护API位于 `/internal/persistence/`，需要内部token和publisher token；没有任意SQL执行入口。文档/词法/向量读API位于 `/internal/python/data/`，正文与检索仍检查启用身份、可选execution绑定以及当前Java空间范围；附件继续owner、chat、过期、版本与hash校验。静态资源和签名内容缓存不是源授权缓存。

部门/角色配置同样保存在MySQL的 `configuration/department-access`，经维护API提交后在事务提交后失效空间缓存；外部SQL变更仍需双token `catalog/permissions-changed` 信号。如果旧环境配置了 `DEPARTMENT_ACCESS_FILE`，先在隔离维护端口显式清空该旧属性，再给迁移工具增加 `--department-policy` 指向项目内的旧JSON，逐份对账后启动正式服务。正式服务发现旧file标记但缺少数据库记录会拒绝启动，不会悄悄按其他权限放行。本次实际环境没有旧部门JSON配置，原有显式空间授权原样迁移。

## 6. 备份与回滚

备份MySQL、Milvus新集合与附件加密密钥，校验迁移报告的计数和摘要。`artifacts/performance/archives` 是独立的不可覆盖证据历史，跨机器也要复制并校验SHA-256；其中不包含数据库、正文、模型、口令或密钥，因此不能代替数据备份。旧Python源码ZIP是受保护本地历史，不是当前运行依赖。

数据库出现新写入后，回滚代码前要先停写并对账/反向迁移；不能简单切回过时H2/JSON。历史表和迁移保留，不执行DROP或清空卷。RocketMQ文档/附件任务是后续步骤，此持久层迁移本身不提供消费可靠性或容量验收。
