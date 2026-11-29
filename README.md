# javaQA

2026-10-30：原 `data-persistence/` 已改名为 `local-assets/`。当前模型位于 `local-assets/models/`；配置和模型默认路径已同步调整。业务持久化仍由Java/MyBatis/MySQL及Java Milvus SDK管理，清理范围见 [目录迁移记录](docs/deployments/ASSET-DIRECTORY-20261030-V1.md)。下方旧日期记录中的原目录名为历史路径。

2026-10-30 三项功能的当前统一入口：[核验结果](docs/optimizations/CROSS-FEATURE-20261030-V1/results.md)、[开关/依赖/恢复契约](docs/optimizations/CROSS-FEATURE-20261030-V1/runbook.md)、[学习说明](docs/optimizations/CROSS-FEATURE-20261030-V1/learning.md)。当前历史采用 java-history-text-v1，仅将有界问答文本作为背景，不继承旧证据/附件依赖或加载旧摘要；本轮新检索、附件读取和发布仍按当前权限检查。普通配置启用 Java 本地准入，生成模型配额网关、文档异步、会话缓存和历史异步投影仍关闭；源码部署不代表全开容量验收。下方日期更早的相反规则是历史记录，以本段和统一契约为准。

2026-10-30 日常系统已切到当前完整工作区，入口为 http://127.0.0.1:5173 ，Java8080/Python8000，沿用日常 `javaqa` MySQL 库。使用 `scripts/start.ps1` / `scripts/stop.ps1` 启停；编译、缓存、临时文件和日志默认写 D:/javaqa-runtime/javaQA-daily/。旧独立应用 JAR 已删除，当前服务直接运行工作区代码。整合 Java/Python 改动后需重启。备份、验证和限制见 [部署 V2](docs/deployments/WORKSPACE-DEPLOY-20261030-V2.md)；用户随后授权删除部分旧归档，历史报告中的“归档保留”仅描述当时状态，见 [保留状态变更](docs/testing/performance/archive-retention-events/20261030-user-purge.md)。

2026-10-29 根据验收修复：[V5结果](docs/optimizations/ASYNC-DOCUMENT-20261029-V5/results.md)记录HTTP连接/协议、Broker订阅重建及工具修复。最终实机样本无503，文档/附件功能与Broker恢复通过；10员工4RPS仍有186次每用户额度拒绝，未通过容量门槛。索引依赖改用D盘的独立存储副本，原C目录及历史证据保留，当前启动方法和限制见报告。

2026-10-29 继续验收：[V4结果](docs/optimizations/ASYNC-DOCUMENT-20261029-V4/results.md)记录容器恢复、有效故障补测与真实MySQL语料副本的JMeter入场测试。4 RPS预检出现36次每用户拒绝和2次连接失败，未进入混合负载或长期容量验收；不视为4 QPS已通过。

2026-11-03 文档/附件设计调整：文档更新通过RocketMQ执行切块、Embedding和索引发布，默认关闭。会话附件直接调用文本提取工具，不再创建MQ任务；上传/重试等待解析结果，解析不持有数据库事务，最多同时解析2个文件，繁忙返回429。身份、归属、版本、hash、过期和加密检查保留。见[调整计划](docs/optimizations/ATTACHMENT-DIRECT-20261103-V1/plan.md)；此前两类任务共同走MQ的报告属于历史证据，不定义当前设计或新性能结论。

2026-10-29 持久层迁移：Java + MyBatis/MySQL 保存业务记录、文档/结构化块/章节、词法 chunk、静态资源和加密附件 BLOB；Milvus 由 Java SDK 统一访问。Python 只保留计算与 Java RPC 客户端，运行时不读取文档 JSON/BM25 pickle，也不直连数据库。范围见 [迁移结果](docs/optimizations/JAVA-PERSISTENCE-20261029-V1/results.md)。旧 `data-persistence/data`、模型和卷保留为迁移输入/权重，不再是当前持久层。下方旧存储说明以本段及迁移手册为准。

> 2026-10-28 当前职责契约 JAVA-BOUNDARY-V3：Java统一历史/Memory复用、最终授权、缓存生命周期、目录与请求编排。Fast/Thinking/auto均只调用一次完整Python `/api/internal/chat/retrieval/stream`，不再提供Fast prepare/answer阶段接口。Java选择的内部Memory携带`authorization=java-verified-v1`及完整来源依赖；Python验证内部身份/execution并在模型使用前向Java批量确认当前权限，不重复逐条筛选历史。企业引用保留原始片段和metadata，允许内容版本变化；附件仍校验当前owner/范围/过期/version/hash。下方较早V1/V2说明为历史，以本段为准。见[实现与验证记录](docs/optimizations/JAVA-BOUNDARY-20261028-V3/results.md)。

> 2026-10-28 JAVA-BUSINESS-MIGRATION-V2：此前约定的业务职责已迁至 Java：目录/统计直接查询 active+site/space 元数据；Fast 由 Java 在同一 lease/deadline 内调用 Python prepare→answer；性能缓存 list/select/fresh-get/put 与独立模拟器调用由 Java 管理。Python 保留无状态检索/上下文/模型/解析/Thinking 算法及计算边界实时 Java 授权。Python 缓存业务桥接删除，旧性能 ask/证据 check/目录列表及内部缓存回调返回410。缓存 epoch、模拟器和 preparation-only 配置归 backend。计时契约 java-business-v2，不与旧成绩混比。本轮未编译/测试/部署，UNVERIFIED。 [本轮完整结果](docs/optimizations/JAVA-BUSINESS-MIGRATION-20261028-V2/results.md)。更早相反描述保留为历史。

> 2026-10-28 Java 证据授权迁移第一阶段：Chat 历史、最终发布及 Memory 复用由 Java EvidenceAuthorization 直接检查当前身份、Chat 所有权、active 文档的 site/space 和附件版本/hash，不再经 Python 转查 Java。Reader 返回保存的企业引用片段及原始元数据（saved_evidence_excerpt），不保证最新正文。Python 保留计算边界授权咨询、检索、模型和答案绑定。源码状态 UNVERIFIED，未编译/测试/部署，无性能提升结论。见 [本轮结果](docs/optimizations/JAVA-EVIDENCE-AUTH-20261028-V1/results.md)。

> 2026-10-28 当前运行契约：用户角色→空间权限由 Java 内存维护，授权事务提交或受保护 permissions-changed 信号刷新；文档更新独立。企业召回内容允许新旧混合，不在模型/返回/Reader/Memory 边界重读正文校验 hash/version；附件及显式历史策略保持原检查。身份、execution、空间过滤仍保留。具体实现、维护和测试见 docs/optimizations/PIPELINE-20261028-V2/。本文更早的相反描述作为旧设计记录，以本段为准。


Current Confluence policy (2026-10-25): **confluence_space_local**. Java owns explicit local user/site/space read grants and synchronized source mappings; Python rechecks current local grants and source hash/version at every model/release/Reader/Memory boundary. Native page-permission HTTP is removed from the default Q&A path. Page restrictions, groups and realtime native ACL synchronization are outside this initial scope. Catalog maintenance requires both the internal service token and a separate publisher token. See [local space setup](docs/access-evidence/local-space-access.md). Historical native-policy reports keep their original meaning.

An independent enterprise Q&A repository copied from AI-QA-Assistant, with separate Git history and remote. Deep Research, administration pages, Topic and Personal Library are removed.

Latest access split: Java resolves employee/supervisor permissions by numeric space ID, with explicit filters for both roles. Python prepares retrieval from Java metadata without reading the whole corpus, then validates candidates and source versions at model/release boundaries. Question-cache reuse follows current space membership rather than the original asker's grade. See [implementation and unverified status](docs/optimizations/JAVA-SPACE-SCOPE-20261027-V1/results.md).

Root files are limited to repository documentation and Git/build ignore rules. Launchers live in `scripts/`, deployment configuration in `deploy/`, and Python configuration in `agent/`. See the [directory guide](docs/project-layout.md).

The next development focus is Java backend engineering: persistence, shared sessions/cache, reliable asynchronous tasks and measurable concurrency. Planned work and acceptance criteria are recorded in the [Java backend roadmap](docs/java-backend-roadmap.md); planned capabilities are not current implementation claims.

A [performance baseline](docs/performance-baseline.md) is available: `./scripts/start.ps1 -Performance` starts real retrieval with an independent 3–4s generation simulator. The profile disables real generation-model HTTP and uses a separate authenticated benchmark endpoint without saving synthetic answers.

The selected formal load-test engine is [Apache JMeter](scripts/performance/jmeter/README.md): fixed concurrency / open arrival plans, business checks, raw JTL, HTML reports and baseline comparison gates. The simulator remains separate; controlled fixtures are not a real knowledge-base capacity baseline.

The application is split into three services:

- `frontend/`: static Vue/Vite interface. No Nitro server, database drivers, authentication secrets or business API handlers.
- `backend/`: Java 21 / Spring Boot 3.5.16. Owns login, sessions/CSRF, users/local ACLs, chats, favorites, votes, branches, attachment encryption/storage/corrections and Memory persistence. Calls Python over authenticated HTTP/SSE.
- `agent/`: internal FastAPI computation service for enterprise retrieval, local-space permission/version checks, document parsing/previews, grounded answers and pure Memory compaction plans. It calls Java for current identity/local grants and attachment access. `toolset/` and `data-pipeline/` provide retrieval/parser infrastructure; `local-assets/models/` holds local model weights.

Install Java 21, Maven 3.9+, Python 3.11+, Node 22 and pnpm 10. Install Python dependencies with `python -m pip install -r agent/requirements.txt`; install frontend dependencies with `pnpm install --frozen-lockfile` in `frontend/`.

Copy `backend/.env.example`, `agent/.env.example`, `frontend/.env.example` to their component `.env` files. Set matching `AGENT_API_KEY`, `AGENT_INTERNAL_TOKEN`, `BACKEND_INTERNAL_TOKEN` on Java and Python; keep the three secrets independent. Set the Java attachment encryption key before uploads. Configure real Confluence account/site bindings and this project's own document/index paths and collections. Default Java storage is fresh H2 under `~/.javaqa/backend`; PostgreSQL is supported. No original database, volumes or indexes are migrated or modified automatically.

Run `./scripts/start.ps1` on Windows or `./scripts/start.sh` on Unix. The launcher starts Python on 8000, Java on 8080 and Vue on 5173, loading each service's configuration independently. Infrastructure is started separately. For direct commands and production deployment see the [runbook](docs/access-evidence/access-evidence-runbook.md).

The development account requires explicit loopback-only `ALLOW_DEV_LOGIN=true`; production uses signed SSO and secure cookies. Enterprise access uses explicit current local user/site/space grants and synchronized source mappings; there is no administrator source bypass. Saved transcripts/favorites are snapshots, while model calls, newly released answers, Memory reuse and citation Reader revalidate current source lineage.

Run `mvn test` in `backend/`, `python -m pytest` in `agent/`, and `pnpm test`, `pnpm exec vue-tsc -p tsconfig.app.json --noEmit`, `pnpm build` in `frontend/`. Frontend build produces static `dist/` and does not run database migrations.

See the [architecture](docs/access-evidence/access-evidence-architecture.md), [integration contract](docs/access-evidence/access-evidence-integration.md) and [migration notes](docs/java-backend-migration-20261025.md). Dated upstream acceptance reports are historical evidence, not acceptance of this migration.
