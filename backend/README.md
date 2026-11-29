# Java business backend

2026-11-03 缓存路径提速：已启用的缓存默认使用原子读取/维护；模型上下文使用独立 `context-text-v3` 精简文本格式，提交后更新相同键。身份资料仅在当前HTTP同步线程内复用，每次验证table/entity代际与pending，事务内不复用，finally清理，不传播异步线程。单Java写入/停服外部SQL维护约束保持；空间来源授权、实时Session检查及提交行为保留。`CACHE_PATH_OPTIMIZED=false` 保留旧路径供同JAR对照，不启用任何日常功能。实测和未达指标见 [优化结果](../docs/optimizations/CACHE-SPEED-20261103-V1/results.md)。

2026-11-03 分段诊断补充：可分别用 `IDENTITY_PROFILE_CACHE_ENABLED`、`IDENTITY_SESSION_REDIS_ENABLED` 覆盖资料缓存和Session存储；未设置时均继承原 `IDENTITY_REDIS_ENABLED`，普通默认不变。`-Djavaqa.context.diagnostics=true` 仅配合loopback性能模式记录上下文请求的数值跨度和随机关联ID，覆盖入口至响应提交，不记录身份、Session值或正文。四组诊断定位到窗口热读/维护及Session多次远程读取的成本，尚未实施提速优化；见 [分段排查结果](../docs/optimizations/CACHE-PROFILE-20261103-V1/results.md)。

2026-11-03 新增默认关闭的 `IDENTITY_REDIS_ENABLED`：登录 Session 由 Spring Session Redis 保存，活跃用户和聊天元数据读 Redis，MySQL 保留持久化和冷回源。活跃资料滑动续期，冷资料过期；登录 Session 为 30 分钟滑动有效期。执行句柄仍在单个 Java 进程，每次边界检查确认 Redis Session 仍有效。身份/元数据读取位置变化不取消 disabled、owner、revision、CSRF 和来源校验，不缓存空间正向授权。详见 [设计与验证](../docs/optimizations/REDIS-IDENTITY-20261103-V1/plan.md)。

该模式仅支持当前单 Java 写入拓扑。用户/聊天写入必须经过 `MyBatisDatabase`；绕过应用直接 SQL 维护应先停 Java，修改后重启，不能期待没有 CDC 的缓存实时感知外部写入。Java 启动 nonce、Redis run_id 与事务变更代际阻止旧快照复活。Redis Session 故障返回 503，资料缓存本身可回源 SQL。生产启用前需为 Session Redis 配置持久化、内存容量及合适的淘汰策略；本轮隔离测试不是持久化/高可用验收。普通配置仍关闭，未部署日常应用。下方“Session 在进程内”仅适用于关闭该开关的旧模式。

2026-11-03 附件上传/重试直接调用Python文本解析工具，不再走任务MQ；工具HTTP位于SQL事务外，最多同时解析2个，超出返回429。文档切块/Embedding/索引更新仍走RocketMQ。V9只终止旧附件任务并释放预算，保留历史数据；旧进程停止后才可迁移，本次未启动日常库。详见[设计调整](../docs/optimizations/ATTACHMENT-DIRECT-20261103-V1/plan.md)。历史MQ投影是独立默认关闭功能，此次变更范围为文档/附件处理。

2026-10-30 当前历史规则：仅复用所属会话的user/assistant文本，内部契约java-history-text-v1；不加载旧摘要、不追查历史引用/附件、不自动生成旧式摘要。本轮检索/显式文件读取与新证据发布检查继续保留。V5的legacy-owner开关已移除，旧实验须使用冻结源码。见[实施与限制](../docs/optimizations/CHAT-HISTORY-TEXT-20261030-V1/results.md)。

2026-10-29 V5：历史复用批次前后核验owner/revision，逐条来源和附件校验保留；Redis验证后合并续期/版本索引维护，热读3→2次逻辑往返。三个受控250ms配置对照的context P95改善45.08%/81.19%/69.61%；默认100ms尚未通过无bypass验收，缓存仍关闭、history sync，非真实知识库容量。两个独立legacy开关默认false，可回退；见[V5结果](../docs/optimizations/CHAT-CONTEXT-CACHE-20261029-V5/results.md)与[回滚](../docs/optimizations/CHAT-CONTEXT-CACHE-20261029-V5/runbook.md)。

2026-10-29 会话缓存：新增有界 SQL、提交后更新的版本化 Redis List、详情/知识目录内容缓存、短负缓存、Redisson 双检及 Bloom shadow；新增 journal/outbox 和 RocketMQ 幂等历史投影。默认缓存关闭、历史 sync；普通 Chat 的 TopK 缓存未在此打开。配置、异步切换限制和回滚见[运行手册](../docs/optimizations/CHAT-CONTEXT-CACHE-20261029-V2/runbook.md)，验证范围见[结果](../docs/optimizations/CHAT-CONTEXT-CACHE-20261029-V2/results.md)。

2026-10-29 模型调用保护：可选的Java内部模型出站网关按每次HTTP尝试执行Redis滑窗与RPM/Token预扣，使用独立有界线程/连接池、Resilience4j与execution取消；配额Redis独立采用AOF/RDB/命名卷和备份恢复。默认关闭，配置与限制见[运行手册](../docs/optimizations/MODEL-GUARD-20261029-IMPL1/runbook.md)，实际证据见[结果](../docs/optimizations/MODEL-GUARD-20261029-IMPL1/results.md)。它不改变Java空间权限或一次完整Python计算边界。

模型保护V2复测修正了本地Redis结算污染供应商慢调用统计的问题，新增Redis异常类型/计数与故障诊断；完整回归与未解决项见[V2结果](../docs/optimizations/MODEL-GUARD-20261029-V2/results.md)。没有新的吞吐、延迟收益或长期容量结论，默认开关保持不变。

2026-10-29：当前持久层为 MyBatis-Spring-Boot-Starter 3.0.5（Spring Boot 3.5/Java 21）+ MySQL，选择 `SPRING_PROFILES_ACTIVE=mysql`，由 Flyway 执行 `src/main/resources/db/migration/mysql/`。正文/结构化块/章节完整 JSON、词法 chunk、业务状态、静态资源及附件密文 BLOB 均在 MySQL；向量由 Java SDK 管理。H2 保留兼容/回归用途。本机原生 MySQL 8.0.43 已验证；Docker 8.4 模板尚未完成镜像启动验证。详见 [迁移与运行](../scripts/migrations/README.md) 和 [验证结果](../docs/optimizations/JAVA-PERSISTENCE-20261029-V1/results.md)。

> 2026-10-28 JAVA-BUSINESS-MIGRATION-V2：此前约定的业务职责已迁至 Java：目录/统计直接查询 active+site/space 元数据；Fast 由 Java 在同一 lease/deadline 内调用 Python prepare→answer；性能缓存 list/select/fresh-get/put 与独立模拟器调用由 Java 管理。Python 保留无状态检索/上下文/模型/解析/Thinking 算法及计算边界实时 Java 授权。Python 缓存业务桥接删除，旧性能 ask/证据 check/目录列表及内部缓存回调返回410。缓存 epoch、模拟器和 preparation-only 配置归 backend。计时契约 java-business-v2，不与旧成绩混比。本轮未编译/测试/部署，UNVERIFIED。 [本轮完整结果](../docs/optimizations/JAVA-BUSINESS-MIGRATION-20261028-V2/results.md)。更早相反描述保留为历史。

2026-10-28 第一阶段职责迁移：`EvidenceAuthorization` 直接服务 Chat 历史、最终发布、Memory 快照/压缩结果与 Reader 的证据授权。`PythonClient.verify` 已移除；不再从这些路径调用 Python `/api/internal/evidence/check`。企业来源使用当前 active/site/space，允许旧版本；附件保持 owner/chat/expiry/status/version/hash。Reader 返回保存的企业引用片段及原始元数据，`source.read_status=saved_evidence_excerpt`。当前 **UNVERIFIED**（未编译、未测试、未部署），详见 [结果与限制](../docs/optimizations/JAVA-EVIDENCE-AUTH-20261028-V1/results.md)。以下历史 hash/version 统一检查描述由当前政策覆盖。

Java 21 / Spring Boot 3.5.16, Maven 3.9+. Run `mvn test`, `mvn package`, `mvn spring-boot:run`; direct launches require exported environment values. The repository `scripts/start.ps1` / `scripts/start.sh` launcher loads `backend/.env` and starts all three components.

Copy `.env.example` and configure service secrets, fresh database/storage and encryption key. Current daily storage uses the MySQL profile and versioned Flyway migrations under `src/main/resources/db/migration/mysql`; H2 remains for isolated fixtures. Original application data is not imported automatically; historical SQL journals are retained under [`docs/archive/migrations`](../docs/archive/migrations/README.md), outside the runtime source tree. Never point this backend at an original project's runtime directory.

Controllers own browser sessions/CSRF and persisted business records; `PythonClient` delegates retrieval/model computation and stateless parser/preview requests. `/internal/python` is secret-protected live authority for Python. `ExecutionRegistry` binds a turn to the session and chat revision. `ChatService` releases final text only after fresh source/citation checks. Sessions/execution handles are process-local; restart recovers busy chats and marks interrupted parses retryable.

Java owns the space-ID policy. Employees read every active document of their department space; supervisors enumerate known active company spaces, then use the same explicit space predicates. `/internal/python/access/search-scope` returns spaces plus metadata-derived doc IDs for current indexes; `/internal/python/access` rechecks selected sources and versions. Question cache `space-id-v2` uses current source spaces without originating-user grade restrictions. See [current implementation](../docs/optimizations/JAVA-SPACE-SCOPE-20261027-V1/results.md). This source change is unverified; rebuild/restart Java with updated Python/simulator before use.

Live computation smoke (with Python requirements installed): build the jar, then run `python backend/scripts/smoke_compute.py` from root. It uses generated secrets and temporary ports/data, exercises actual Java-to-Python text parsing and cleans up after itself. It is not a real-model/native-source acceptance test.

See the [runbook](../docs/access-evidence/access-evidence-runbook.md) and [migration notes](../docs/java-backend-migration-20261025.md).

## Single-machine performance scope

The default target is one machine with one Java API instance. Performance evaluations use real existing retrieval and independent employees with the 3–4s generation simulator, without real generation API calls or streaming-output capacity tests. See the [30-employee burst/hot-user protocol](../docs/optimizations/ENTERPRISE-SINGLE-20261026-V2/plan.md).

`SQL_OBSERVATION_ENABLED=true` opts into fixed-category JDBC timings; the portable and ordinary runtime default is false. The existing authenticated, loopback performance runtime endpoint then includes connection acquisition/holding, JDBC execute, and commit/rollback counters, failures and microsecond bucket histograms. Hikari observations remain available through DataSource unwrap. It stores no SQL text or parameters. SQL execute excludes preparation/result traversal; holding and execute overlap. The snapshots are process-cumulative observations, not per-request traces, exact percentiles or admission authority. See the [plan](../docs/optimizations/SQL-OBSERVATION-20261026-V1/plan.md), [learning explanation](../docs/optimizations/SQL-OBSERVATION-20261026-V1/learning.md) and [user scope correction](../docs/optimizations/SQL-OBSERVATION-20261026-V1/scope-update.md).

## Instance-local model admission

Main Chat streams and performance model RPCs share an opt-in bounded FIFO gate. Server environment settings are `MODEL_ADMISSION_ENABLED`, `MODEL_ADMISSION_MAX_ACTIVE` (32), `MODEL_ADMISSION_MAX_QUEUED` (16), `MODEL_ADMISSION_MAX_PER_USER` (3 including queued requests), and `MODEL_ADMISSION_WAIT_MS` (15000). Portable defaults remain off; the measured local development profile is explicitly enabled in the ignored component environment. Restart Java to apply settings.

Queued work rechecks current execution/session state outside the gate lock. No database transaction/connection is held while waiting; current source checks remain unchanged. Lightweight evidence/authority calls do not acquire this same model budget. Parse/preview/Memory compaction have separate, not newly validated budgets. This is a single-instance logical RPC limit, not a distributed rate limiter or a strict remote physical-work guarantee after network failure.

JSON probes use explicit admission 429 codes. Once normal Chat has committed SSE headers, overload is a readable error frame and busy/execution cleanup, not a successful answer despite HTTP 200. The authenticated `/api/performance/runtime` numeric endpoint exists only in the existing default-off loopback performance profile; it exposes gate/RPC/Hikari/JVM counters without identities or source data. RPC success and permit completion do not imply released-answer success.

Measured conditions, tradeoffs, rollback and learning explanation: [results](../docs/optimizations/JAVA-ADMISSION-20261026-V1/results.md), [interview walkthrough](../docs/optimizations/JAVA-ADMISSION-20261026-V1/learning-results.md). Restore `MODEL_ADMISSION_ENABLED=false` and restart Java to disable the gate; never delete histories/data to roll back.
# Redis question/Top5 cache

Redis numeric reranker-score caching has been removed. Redis remains available for the independently optional question/Top5 cache. Use `docker compose -p javaqa-cache-v1 -f deploy/compose/redis.yml up -d`, and set `REDIS_HOST`/`REDIS_PORT` (defaults 127.0.0.1:16379). Question cache still uses `QUESTION_TOPK_CACHE_ENABLED`; Java checks current space/source access. Model concurrency `RERANK_CONCURRENCY=1..8` is independent of Redis.

Old numeric-score experiments remain historical evidence. Current removal status and maintenance evidence: [implementation record](../docs/optimizations/REMOVE-RANK-CACHE-20261027-V1/results.md). This source change has not been compiled or tested.


2026-10-28 用户指定8路重排：`RERANK_CONCURRENCY`默认8、支持1..8；Java执行预算默认32（准入仍由开关控制），队列16/每用户3/等待15秒。`real_kb.py --rerank-concurrency 8 --java-active 32`不再限制GPU单副本。复现原限制请显式传`--rerank-concurrency 1 --java-active 8`；旧报告保留原配置与成绩。真实GPU8副本兼容性已检查，新的QPS收益尚未测量。见docs/optimizations/RERANK-8WAY-20261028-V1/。
