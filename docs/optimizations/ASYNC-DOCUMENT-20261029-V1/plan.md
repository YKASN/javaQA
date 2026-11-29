# 文档异步解析与索引更新：实施与评测计划

## 1. 版本、结论与边界

- 版本：`ASYNC-DOCUMENT-20261029-V1`；日期：2026-10-29（Asia/Shanghai）。
- 状态：**PLANNED / NOT IMPLEMENTED / NOT BENCHMARKED**。本轮只检查代码、制定方案和归档；没有修改运行代码、启动服务、迁移数据或执行测试。
- 目标：知识库增量文档经 RocketMQ 异步切块、Embedding、更新 Evidence/Section/BM25 索引；会话附件经独立队列异步提取文本。Java 负责业务状态与发布，Python 保留解析、切块、Embedding 和索引计算。
- 可靠性目标：允许重复投递及重复计算，但同一业务任务只产生一次有效发布，重复消息不能增加可见逻辑 chunk，过期执行者不能覆盖新结果。**不承诺跨 MySQL、RocketMQ、文件系统和 Milvus 的端到端 exactly-once。**
- 性能目标：请求不等待重计算；后台有界处理，避免拖累在线问答。异步化本身不能证明 CPU/GPU、磁盘或数据库争用已经消失。
- 保持默认单机、一个 Java API 实例。新增本机后台计算进程，不以集群、跨节点锁或负载均衡为前提。

本版沿用 JAVA-BOUNDARY-V3 与 EMBED-PARALLEL-V1：Java 业务权威和单次 Python 问答计算 RPC 不变。企业内容允许新旧版本召回，保留真实证据元数据；不恢复正文新鲜度扫描或 hash/version 拒绝。附件继续执行所有权、draft/chat 范围、到期、删除、版本、hash、解析与审阅检查。空间权限缓存仍按既有授权变更信号失效，不借后台任务扩展授权。

## 2. 代码现状与实际缺口

以下是静态代码事实，不代表本轮运行验证。

| 位置 | 当前行为 | 本版需要补足 |
| --- | --- | --- |
| `backend/.../AttachmentService.java` | 上传保存加密文件与数据库记录，事务提交后投递到 2 worker / 16 等待的内存线程池；解析结果按 evidence_version 条件更新 | 已经异步；缺少持久队列、宕机恢复、任务租约和可靠投递；afterCommit 后进程崩溃可遗留 parsing |
| `AttachmentController.java` | 最多读取约 50 MiB 请求体到内存，上传方法内计算 hash、加密并写盘；批次最多 10 文件 / 100 MiB | MQ 不会消除上传传输、内存和落盘成本，需要单独测量并有界处理 |
| `pipeline/ingestion/batch.py`、`publication.py` | CLI 在当前执行流程中解析、切块、Embedding、写 Section/Evidence、保存 JSON、重建 BM25，再提交 Java catalog | 转为持久任务和可恢复发布；不能未经测量就宣称当前知识库更新堵塞了 Java HTTP 线程 |
| `pipeline/indexing/vectors.py`、`storage/milvus_store.py` | 按 doc_id 先删后插；Milvus 主键是自动生成 INT64，chunk_id 是普通字段 | SQL 唯一键不能防止 Milvus 重复插入；旧 worker 的删除还可能误删新结果 |
| `pipeline/confluence/catalog.py`、`SpaceAccess.stage/commit` | stage 会把当前目录记录置为 inactive；Python pending 回执只保存在进程内；BM25 成功后 commit | 增量更新不能长期下线原文档；发布回执和重试状态需持久化，Python 不再决定业务激活 |
| `BM25Index`、`SearchDocumentsTool.bm25_index` | 批处理重建全量 pickle；搜索实例首次加载后保存在内存 | 仅替换磁盘文件不足以让运行中的搜索看到更新；并发重建会覆盖其他文档更新 |
| `backend/pom.xml`、`application.yml`、`schema.sql` | 默认 H2 文件库，依赖包含 PostgreSQL、Redis；没有 MySQL 驱动或 RocketMQ 客户端；存在 H2 MERGE/DDL 方言 | MySQL 适配是实施前置工作，不能把当前系统写成已经接入 MySQL/RocketMQ |

Compose 中 Milvus 镜像声明为 `v2.3.15`，并不证明本机正在运行同版本。实施时记录服务端和 pymilvus 实际版本；本次访问的旧版官方 upsert 文档重定向到了新版入口，不能据新版文档认定旧部署兼容。

## 3. 组件分工与消息边界

```mermaid
flowchart LR
    U[上传请求 / 增量同步提交] --> J[Java 校验与耐久落盘]
    J --> DB[(MySQL 业务记录 + job + outbox)]
    DB --> P[Java outbox 发布器]
    P --> KQ[RocketMQ 知识库 Topic]
    P --> AQ[RocketMQ 附件 Topic]
    KQ --> KC[Java 知识库消费者]
    AQ --> AC[Java 附件消费者]
    KC --> R[(Redis 去重提示与短租约)]
    AC --> R
    KC --> KW[隔离 Python 索引 worker]
    AC --> AW[隔离 Python 解析 worker]
    KW --> ST[候选向量 / 词法产物 / manifest]
    AW --> AR[解析结果]
    ST --> C[Java 条件发布]
    AR --> C
    C --> DB
    DB --> Q[在线问答读取已发布数据]
```

建议 RocketMQ 5.x Java SDK 的 SimpleConsumer，拉取前先预留本类 worker 额度，长任务续消息不可见时间并续数据库租约。具体 broker、SDK、镜像 digest 在实施预检中固定和验证；不在此虚构补丁版本。

| 类型 | 独立 Topic / 消费组（拟定） | 允许的处理 |
| --- | --- | --- |
| 知识库 | `javaqa.kb.incremental.v1` / `javaqa-kb-index-v1` | 解析输入快照、切块、Embedding、Evidence/Section 向量与 BM25 增量产物、发布或撤下 |
| 附件 | `javaqa.attachment.parse.v1` / `javaqa-attachment-parse-v1` | 解析文本、表格/OCR 元数据，生成待审阅证据；不写企业知识库索引 |

分别配置并发、积压上限、重试、死信和告警。同一消费组内分两种 tag 不足以隔离消费线程及积压。两路在同机仍共享物理资源，所以还必须有第 9 节的预算。

消息只带 `schema_version,event_id,job_id,task_type,resource_id,target_seq,trace_id` 等小型标识，不带正文、二进制、Cookie、CSRF、API 密钥或任意本地路径。输入快照引用、hash、配方指纹存数据库；消费者根据 job_id 读取权威记录，校验消息字段与记录相符。消息过大或未知 schema 进入隔离处理，不能直接运行。

## 4. 持久状态与唯一约束

建议 MySQL 8.4/InnoDB 独立项目 schema。**业务记录、job、outbox 必须在同一数据源的本地事务内提交**；不把业务留 H2、仅把任务放 MySQL 后声称原子性。

| 拟新增/扩展对象 | 关键字段与约束 | 用途 |
| --- | --- | --- |
| `app_async_jobs` | id；`dedup_key BINARY(32) UNIQUE NOT NULL`；type/resource/target_seq；input_hash；recipe_hash；state；attempt；fence；lease_until；deadline_at；error_code | 每个逻辑任务一条权威记录；状态、期限与重试可追溯 |
| `app_async_outbox` | id；job_id；dispatch_seq；payload；state；next_send_at；publisher_owner/lease；`UNIQUE(job_id,dispatch_seq)` | 事务内留下待发事实；重发同一事件或恢复补发均可对账 |
| `app_async_attempts` | `UNIQUE(job_id,fence)`；worker_id；heartbeat；阶段；产物摘要；开始/结束/错误 | 分辨一次任务的多个实际执行，保留失败和过期尝试 |
| `app_document_builds` | build_id；job/fence；recipe_hash；Evidence/Section/BM25/JSON manifest；expected counts；state | 管理每篇文档的候选发布包，不是权限缓存 |
| 文档权威记录 | desired_seq；active_build_id；publication_revision；tombstone；当前 site/space | 原子切换当前发布结果，删除/空间迁移防旧任务复活 |
| `app_attachments` | 保留 evidence_version/hash/owner/scope/expiry；增加 parse_job_id 或等效绑定 | 重试、删除、修订、任务完成的竞争必须条件更新 |

dedup_key 由服务器对规范化业务元组计算 SHA-256，存完整元组供冲突核对，唯一键所有组成项不可为空。知识库元组包括 site、source_id、操作、权威 target_seq、输入 hash、parser/chunker/embedding/index schema 配方指纹。附件包括 attachment_id、evidence_version、输入 hash、parser 配方。相同逻辑提交返回既有 job；冲突输入返回 409，不因 MQ messageId 不同创建新任务。不同附件即使字节相同也不能共享权限或证据。

Java 为每个资源分配单调 target_seq，重复来源通知先按已存 revision/hash/操作合并；不要按消息到达顺序判断哪个来源版本更新，也不要对不透明版本字符串做字典序比较。若来源无法提供可靠顺序，只标记需重新获取当前快照，再产生新任务；不得让任意晚到旧快照覆盖新版本。删除/空间移动也增加 seq。source_version 仍只是证据标签，不是企业问答的新鲜度授权条件。

状态：`PENDING → RUNNING → SUCCEEDED`；暂时故障进入 `RETRY_WAIT → RUNNING`；终态包括 `FAILED / CANCELLED / SUPERSEDED`。所有重试保留 attempt 记录。过期租约由巡检器通过条件更新回收，不依赖用户手工点重试。业务取消与终态后都不允许普通消息重新开始任务；人工重放需创建有审计的新 attempt 或新逻辑任务。

## 5. 可靠投递、Redis 去重与条件提交

### 5.1 请求提交与 outbox

1. Java 按原有身份/CSRF/批次或双 token publisher 检查接受操作。先完成受限大小的耐久输入落盘，再在短事务内写业务记录、job、outbox；事务不等待 RocketMQ、解析或 Embedding。
2. 文件使用受控项目目录、临时文件、完成写入后原子重命名；保留附件 AES-GCM 和 hash 验证。文件成功但事务失败形成孤儿，由带保留期的巡检清理，不能误删其他 checkout 数据。数据库成功但文件丢失进入可见失败/恢复状态，不能报告成功解析。
3. Java 发布器短事务领取 outbox 后释放锁，再发 MQ，broker 确认后条件标记 SENT。发送成功后宕机会再次发送同一 event_id，这是设计内的重复投递。
4. MySQL 或输入存储不可用时不返回“已接受”；MQ 不可用但 outbox 已提交时可返回任务，受积压阈值限制，继续重发。绝不能先返回成功再仅靠内存回调发送。

### 5.2 消费领取与 Redis

1. 消费者先获取本类可用执行额度，再拉取消息。Redis 使用项目命名空间，例如 `javaqa:async:v1:claim:<job_id>`，`SET NX PX` 值为本 attempt 的随机 owner token；释放和续租必须 compare-owner 原子执行。
2. Redis 的完成标记/租约只是减少重复查询和计算的提示。命中 DONE 仍确认 MySQL 终态；Redis 重启、驱逐、TTL 到期或整个不可用时，以数据库任务状态与 CAS 为准，保持小并发降级；Redis 不能单独决定 ACK 或业务成功。
3. 数据库短事务条件领取：仅 PENDING、到期 RETRY_WAIT 或 lease 已过期的 RUNNING 可领取；领取时 `fence=fence+1`、attempt 增加、写 worker/lease。只有更新行数为 1 才运行。长计算绝不占用数据库行锁。
4. 处理期间同时维护数据库 lease 和 MQ invisible duration；续租必须匹配 job/fence/worker。任一续租失效则停止后续副作用，尽力取消 Python；即使计算晚返回也只能留下隔离产物，不能发布。
5. 完成时 Java 在短事务内核对 job/fence、资源 desired_seq、deadline、删除/到期及适用授权，把产物发布与 job SUCCEEDED 一起提交，再 ACK。数据库提交成功、ACK 丢失的重投只查终态并 ACK。

终态重复消息直接确认。遇到已有健康 RUNNING 的重复消息，可在确认数据库 lease 后 ACK 该副本，前提是巡检器已经具备第 5.3 节的补发保证；未确认持久状态不得 ACK。claim 失败不是业务失败，不无限抛异常制造重试风暴。

### 5.3 重试、巡检与死信

业务重试统一由 MySQL 控制：初始执行加最多 3 次自动重试，拟定间隔 10/60/300 秒并加随机抖动，同时受绝对 deadline 限制。暂时性失败在事务中写 RETRY_WAIT、next_attempt_at 和新 outbox，再 ACK 当前消息；若事务失败则不 ACK，使用 MQ 重投。业务次数与 broker 投递次数分开计数，防止两层无限相乘。

巡检器扫描到期 RETRY_WAIT、失联 RUNNING、无投递进展 PENDING 和未发送 outbox，以 CAS 确保每个恢复 dispatch_seq 仅生成一次。MQ 只是唤醒渠道，MySQL 可恢复事实不能因 MQ 保留期、误 ACK 或 Redis 丢失而消失。达到业务上限写 FAILED 并告警；broker 因持续基础设施故障耗尽投递次数进入 DLQ 时，由独立巡检将 job 对账为可见失败/待恢复。死信重放只能提交受保护的内部操作，不新增管理页面。

## 6. 知识库索引：解决真正的外部写入幂等

不能继续使用 `delete(doc_id) + insert(auto_id)` 并只在外层加 Redis 锁。该方式在租约超时、写入结果未知和 worker 重叠时仍会重复或误删。

### 6.1 候选构建与确定性主键

1. Java 固化输入快照与 recipe 指纹；Python 在独立后台进程解析、切块、Embedding。重试不得悄悄换模型或配方。
2. 使用**新建的独立 Evidence 与 Section 集合**，显式稳定主键、`auto_id=false`。键由 site/source、job/fence、索引类型、chunk 序号及内容摘要确定，长度在 schema 限制内。每次 fence 使用独立 build_id，旧 worker 只能写自己的构建。
3. 同一 attempt 的未知结果重试使用相同完整 payload 和主键 upsert；不同 attempt 写不同 build。验收的是逻辑主键和可见 chunk 唯一，不把 Milvus 内部 MVCC 版本/待压缩数据称为业务重复写入已彻底为零。
4. 存储类型、维度、模型精度、provenance、site/space、source_version 与 excerpt 信息都进 manifest。只有 Evidence、Section（允许明确的 0 项）、词法索引与 JSON 都完成并做可见性读回，才 READY_TO_PUBLISH。不能只检查写 API 返回成功或 flush 就直接认定在线可查。

实施预检必须在隔离集合上验证实际 Milvus/pymilvus 的稳定主键 upsert、超时重试及读一致性。若旧版本不能满足，先单独完成兼容版本/集合迁移并记录证据，再继续；不静默退回先删后插，也不直接升级原环境。

### 6.2 BM25 增量与在线加载

每篇文档产出不可变 BM25 chunk 记录及统计增量；单一有界词法发布器从“最新已发布内存索引”执行 replace-document，更新词项统计与 IDF，避免每个 consumer 全量扫描/覆盖同一个 pickle。输入只读解析/索引产物，不在问答时读正文。数据规模扩大后另评估词法引擎，不在本版引入。

后台在锁外准备新快照，通过短锁/指针交换发布；搜索请求持有旧快照至结束，后续请求读取新快照。同机词法发布器串行处理发布准备，基于最新已发布映射构造读模型，提交时验证相关 publication_revision，过期准备必须重新增量合并，不能覆盖别的文档更新。用持久发布日志、checkpoint 与文档 manifest 恢复内存状态。checkpoint 若合并重建，只在后台受限执行，临时文件写完并原子换名；不能让问答线程负责反序列化整个大索引。必须验证 BM25 排序与同输入完整重建的一致性。

### 6.3 发布与检索契约

完整 manifest 耐久保存后，Java先取得在线读模型的预装载回执，绑定build_id、manifest hash和Python进程启动ID，再条件切换每篇文档的 active_build_id，同时更新业务目录元数据和任务终态。在线 Python 按 Java 随请求提供的发布映射选择已预载的完整读模型；新进程在readiness通过前恢复数据库已发布清单。读模型缺失时限时等待恢复或明确报错，不能对新请求静默使用不匹配的半成品；切换前已开始的请求可继续其旧完整快照。SUCCEEDED表示耐久发布完成，“已可检索”另经在线读回见证计时，不以预装载回执替代最终可见性验收。

新集合中的向量候选、Section、BM25、相邻 chunk/章节扩展都要在取 TopK **之前**应用“本次读取快照的 doc_id → build_id”限制，再与 Java 授权的 site/space/doc_ids 求交。若表达式需分批，按各批 topK 合并全局结果，记录额外成本。不得只取 TopK 后丢弃未发布构建，否则会被废弃版本占据候选而损失召回。旧 manifest/内存快照须保留至所有在途读者结束，孤儿构建按保留期对账清理。

这里的 build_id 是**每篇文档的写入发布指针**，不是全局语料 generation 或权限凭证；不在模型/release/Reader/Memory 阶段拿它与当前正文版本比较。已返回的历史企业证据仍可按现有策略使用，不被重标为最新。

同一 site/space 的普通更新在构建期间保留旧完整文档。新文档完成前不激活。删除或空间迁移由 Java 立即停用旧目录映射、增加 desired_seq/tombstone，再异步清理；不能为了更新可用性把旧空间内容暴露给新空间员工。旧任务即使最后结束也因 seq/fence/tombstone 不匹配而 SUPERSEDED。

首次迁移把当前索引导入新集合与 manifest，在隔离副本验证向量、BM25、目录和引用位置，再切换配置；不在线修改旧 auto_id schema，不删除原索引。全部写入口（包括原 CLI）切到 Java job 协议后，异步模式才允许开启，避免旧 writer 绕过 fence。

## 7. 附件：从内存异步迁到耐久异步

复用现有批次、上传、查询、重试与删除 API，不引入 Personal Library/Topic 上传。创建附件时同事务写 PARSE job/outbox，公开状态增加 queued；保留 parsing、ready、needs_review、failed、deleted，并同步前端状态/错误映射。

上传接口建议返回 202、attachment_id、job_id、status_url；只有附件文件、元数据、任务和 outbox 均耐久后才算接受。前端复用附件查询轮询、加入退避，ready 前禁止作为可用附件提交问答。needs_review 沿用现有审阅规则，不把低置信度结果自动视为可信。202 契约变更需要前后端契约回归。

解析 worker 使用独立本机 Python 服务/进程，不能继续把重 OCR 发送给在线 Agent 的同一执行资源。Java 只按已绑定的 job/attachment/version/hash 提供受保护的短期计算输入；消息不携带浏览器权限，消费者不持有过期用户 Session。业务授权由 Java 按持久 owner、当前启用身份、scope、chat、expiry 检查。人工操作仍要求当前 Session/CSRF。

完成事务必须同时检查：job/fence 有效、附件未删未过期、owner 启用、预期 evidence_version/hash、parse_job_id。结果更新影响 0 行就丢弃并记 SUPERSEDED/CANCELLED，不能强写。自动重投不增加 evidence_version；用户显式重试按现有语义增加版本并创建新逻辑任务。删除、过期和人工修订必须使旧任务失效，保留证据修订与 AAD 加密校验。

上传仍需网络与落盘。评测若发现内存/加密/落盘是主因，再实施受限流式上传：限长输入流、增量 hash、临时加密文件，在 hash 完成后封装认证信息；不能破坏现有 AAD 中的 hash 绑定。此步骤独立测量，不把它的效果计为 MQ 本身收益。预览同步接口仍需自己的资源上限，本版不宣称已异步化全部文件操作。

## 8. 故障与竞争验收清单

| 注入点 | 预期业务结果 |
| --- | --- |
| 落盘后、数据库提交前崩溃 | 没有“已接受”任务；孤儿文件可安全回收 |
| 业务事务提交后、发 MQ 前崩溃 | outbox 恢复投递，任务不丢 |
| broker 确认后、outbox SENT 前崩溃 | 重投同一事件，无新增逻辑任务 |
| 同一事件并发投递 100 次；不同 event_id 指同一 job | 唯一任务；一个有效领取；最终发布一次 |
| Redis 过期、清空、断开 | 退回 MySQL CAS；不丢任务、不重复发布 |
| 旧 worker 超时，新 worker 领取后旧 worker 继续返回 | 旧 fence 无发布权，不能删除/覆盖新 build |
| Evidence 成功但 Section/BM25 失败；upsert 超时结果未知 | 旧完整版本仍可用，候选不暴露，重试逻辑主键不增加 |
| 任务成功提交后 ACK 丢失 | 重投查询 SUCCEEDED，直接 ACK |
| v2/v1 乱序、删除后旧消息、迁移空间后旧结果 | newer seq/tombstone 生效；旧消息不能复活或串空间 |
| 附件解析期间删除、过期、禁用 owner、人工修订或再次重试 | 旧结果条件提交失败；不写回无效证据 |
| MQ/worker 停止并超过消息保留窗口 | 持久 job/outbox 对账恢复，或明确可见失败，不能永久 parsing |
| 重试耗尽、毒消息、死信重放 | 有限重试、失败可见、重放可审计；没有无限热循环 |
| 达到积压/磁盘/字节预算 | 新请求明确 429/503；不挤爆内存，不静默同步计算 |

这张表是待验证要求，本轮没有执行其中任何故障实验。

## 9. 单机资源预算与背压

以下只是**起测参数**，按基线预检后冻结，不能当作已证明的最佳配置：

| 项目 | 起测建议 |
| --- | --- |
| 在线预算 | 保持 rerank 8、Java model RPC 32/queue16/per-user3/wait15s、tool32/pending16、query embedding worker4；对照期间不混改 |
| 知识库后台 | 文档并发 1、Embedding batch8、CPU intra-op2；起始显式 CPU，使用同一模型/归一化策略；离线记录实际维度、精度 |
| 附件后台 | 解析并发 1、OCR 子进程总并发 1，独立进程/有界 RPC 队列，限制 CPU/RSS/子进程树与墙钟时间 |
| 内存待执行 | 先有 permit 才拉消息，本地预取不超过可用执行槽，不把 broker 积压搬进 JVM |
| 耐久积压 | 知识库非终态最多100个/2 GiB输入；附件最多100个/1 GiB输入、每用户最多4个；另设最老年龄告警 |
| lease/期限 | lease60s、heartbeat15s；附件执行上限5min、知识库单文档15min；接受至终态绝对期限60min；MQ invisible duration 同步续期 |
| 磁盘保护 | 输入、候选产物和 broker store 分别配额，低于预留空间停止接收；孤儿清理不能删除 archives |

积压计数/字节额度在数据库事务内原子预占，不能“先 COUNT 再 INSERT”发生超卖；终态/取消释放，巡检对账修复。MQ/worker 不健康时暂停拉取并对接受量施加阈值，不靠连续消费失败限流。MySQL 连接池、CPU/GPU、RSS、I/O 都要采样，使用专用小型 worker 连接预算，避免耗尽 API 连接。

后台显式绑定设备，不能因模型默认行为偷偷上 GPU。若后续希望共用当前 GPU，单列新实验比较：在线单独、后台 CPU、后台 GPU；检查显存和问答尾延迟，不能以 CUDA stream 数量推断隔离。操作系统可执行的进程/容器资源上限及实际生效情况必须记录。

## 10. 分阶段实施顺序

| 阶段 | 具体交付 | 进入下一阶段的门槛 |
| --- | --- | --- |
| P0 基线与存储适配 | 冻结当前源/config/data；审计 Repository、SpaceAccess 和 schema 方言；添加 MySQL 驱动、版本化增量迁移、独立 Compose/数据目录；适配 MERGE、DDL、TEXT容量、布尔/时间和索引长度 | 实际 MySQL 上会话/CSRF/空间授权/附件/Chat/Memory 回归通过；旧 H2 数据原样保留，迁移计数与关键记录对账 |
| P1 耐久任务基础 | job/attempt/outbox、CAS lease/fence、发布器、两 Topic/group、Redis 去重、巡检、DLQ 对账、指标；两类异步开关默认 off | 提交/发送/ACK 崩溃窗口及 Redis 不可用回归通过；MySQL 短事务不跨计算 |
| P2 附件迁移 | 接入 outbox、隔离 Python 解析 worker、状态/202/轮询、删除/修订/重试保护、遗留 parsing 对账 | 故障矩阵附件项及现有证据安全回归通过 |
| P3 索引写入与发布 | 新稳定主键集合、candidate manifest、BM25 增量/热切换、Java active_build CAS、检索前构建过滤、CLI producer 迁移 | 原结果/排序/证据位置对照；部分失败、乱序、旧 worker 和空间迁移回归通过 |
| P4 混合负载与恢复 | 扩展正式 JMeter runner 的任务提交/轮询/唯一任务对账轨道，执行第11节矩阵，保存所有失败 | 安全与数据一致性硬门槛全部满足，并逐项报告性能是否达标 |

拟改动范围：`backend/` 的配置、迁移、AttachmentService/Controller、SpaceAccess、后台任务组件；`data-pipeline/` 的 producer/compute worker、index publication；`data-persistence/` 的新集合写入；`toolset/` 的发布快照过滤和 BM25 读模型；`frontend/` 的附件状态；`deploy/compose/` 与 `scripts/performance/jmeter/`。不新增管理页面，不恢复已移除功能。独立计算服务可接受 Java 的受限任务 RPC，不能让 Python 获取用户/任务业务表写权限。

## 11. 基线、工作负载与验收标准

### 11.1 可比基线

先记录 A0：当前 H2、附件内存异步、CLI 索引的混合负载现状。P0 完成后，在同一 MySQL、同模型/数据/集合布局/硬件上建立 A1：不开 MQ、保持旧调度的对照；B：开启持久任务与新发布。索引 schema/读模型迁移先单独取得过渡基线，之后冻结再测 MQ 调度；不能把换数据库、换索引和异步化收益混算。

每组再有 online-only 和 background-only 对照。若某组旧链路没有可比的“提交响应”接口，记 N/A，用开始至可检索和在线问答影响比较，不制造同步 API 基线。现有 30 秒 QPS 短筛只作选负载参考，不能复用为本版混合负载/长期容量成绩。

配置、源码快照（当前 checkout dirty，不能只记 HEAD）、JAR、JMX/Groovy、模型/设备/精度、语料/索引/授权、冷热状态、组件版本/资源上限、Redis/MQ状态及种子全部记录指纹。评测只在隔离开发/性能数据库、项目专用集合/目录/卷中执行。

### 11.2 负载矩阵

正式入口保持 `scripts/performance/jmeter/run.py`，需先增加版本化任务轨道与对账输出，当前 runner **尚不具备该版异步任务验收能力**。用真实已有文档、真实本地模型/索引和真实附件解析，不用 synthetic fixture 替代真实系统；English 用例与断言。已有非敏感开发语料可授权给独立测试员工，正常 Session/CSRF/site+space 检查保留，清单不归档。

| 组别 | 负载设计 |
| --- | --- |
| 稳态 | 10名独立员工，Fast问答4 RPS、30min；知识库每60s更新1文档；附件每30s提交1份，含真实可解析小文件和大文件分桶 |
| 问答与后台突发 | 30min内每5min问答升至8 RPS持续60s；某次同时提交20文档和20附件，记录注入时间、字节、页数、chunk分布 |
| 热用户 | 相同总到达率下80%请求来自一个员工，报告该员工与其他员工完成/等待/拒绝，检查 per-user 预算 |
| 有界过载 | 提交超过冻结的任务/字节额度；已知429/503仍计失败与拒绝，检查磁盘/积压不越界及停止注入后的排空 |
| 故障恢复 | 稳态中逐个停止worker、阻断Redis、重启broker、注入MySQL短暂不可用与重复/乱序；每次独立证据目录 |

以上速率/规模是待试的 workload-v1，不是现有能力承诺。预检若无法承载 online-only 4 RPS，先记录失败并发布 workload-v2 后再正式比较，不在失败结果中悄悄降低负载。每种可比配置至少3轮、交错执行；按轮和合并原始样本报告分位数，不平均各轮P95。

在线性能只使用真实授权 TopK + 独立3–4s生成模拟器，校验 `weight_mode=fast`，关闭真实生成HTTP与外部评分API，不持久化模拟答案，不增加流式容量轨道。附件/索引则执行真实计算。

### 11.3 指标与预先门槛

| 指标/检查 | 拟定验收线 |
| --- | --- |
| 正确性硬门槛 | 已接受job全部可对账；丢失0、重复有效发布0、可见重复chunk0、旧worker覆盖0、跨owner/space证据0；终态输出计数/hash/引用与预期一致 |
| 提交响应 | 分开记录全上传耗时、服务端完整接收后至耐久接受、MQ发送、队列等待、计算、发布、可检索时刻；耐久接受P95目标≤1s，不把50MiB网络传输压入此门槛 |
| 问答影响 | 在稳态/预定突发范围，成功P95≤15s且相对同版本online-only增幅≤10%；非预期错误0、正常负载拒绝0；成功率与全部请求延迟同时报告 |
| 附件完成 | ≤5MiB且≤50页常规文本，接受至ready/needs_review P95≤60s；大文件/OCR独立桶P95目标≤300s，按具体页数冻结后评测 |
| 索引完成 | ≤1MiB提取文本、≤500chunks/文档，接受至可检索P95目标≤120s；大文档分桶，不能用小文档分布证明全部满足 |
| 恢复 | 单次故障恢复后任务≤60s重新推进；停止输入后总排空≤10min；超时任务有明确终态/原因，不能从统计删除 |
| 有界性 | 应用非终态数/字节、本地inflight、连接、子进程与磁盘在预算内；超载有显式拒绝且恢复，无OOM、无限积压或无限重试 |

这些门槛都是**计划目标，尚无实测支持**。记录唯一 job 的接受率、成功完成率、失败/取消/过期/取代率和端到端P50/P95/P99；轮询HTTP成功数、重投次数、202数量均不得充当任务完成吞吐。超时未完成样本保留为失败/删失，不能只算成功者制造低延迟。在线问答、后台处理容量、答案质量、浏览器状态和长稳分别下结论。

回归执行入口：`backend/` 下 `mvn test`，`agent/` 下 `python -m pytest`，`frontend/` 下 `pnpm test`、`pnpm exec vue-tsc -p tsconfig.app.json --noEmit`、`pnpm build`；另按组件配置运行 data-pipeline、data-persistence、toolset 相关测试。H2/Mock测试不能替代真实MySQL/RocketMQ/Redis/Milvus故障验证。执行时保留每条命令、退出码及数量；本轮不执行。

## 12. 上线切换、回滚与证据

开关拟为 `KB_ASYNC_INDEX_ENABLED`、`ATTACHMENT_ASYNC_PARSE_ENABLED`，默认false；上线按附件、知识库分别切换，先停旧调度并对账遗留parsing/CLI运行状态，禁止新旧writer并发操作同一目标。组件环境在各自目录，不增加根.env；新Compose使用独立项目名、目录、卷、端口，不复用原checkout资源。

回滚时先停止接受新任务、暂停拉取、增加资源fence并取消/排空在途计算；保存outbox/attempts/manifest与队列进度，再切回上一完整索引/词法读模型和兼容的业务代码。已接受任务要么继续排空，要么显示可恢复失败，不能因关闭开关而遗失。回到旧附件线程池前必须先使MQ任务失效；数据库/schema不做破坏性降级，不删除历史迁移或索引。MySQL存储适配与MQ开关分开回滚；新写入存在时，不能直接切回过时H2副本。凭据轮换/发布动作不在本轮执行。

本规划与学习说明一起登记为 planning-only / not-run，保存静态核查文件指纹和归档SHA-256。以后每个实施阶段、失败实验、修复复测都用新ID登记至 `docs/testing/performance/history/`、`HISTORY.md` 与 `artifacts/performance/archives/`；结果另写 results.md，不改历史成绩。归档不含正文导出、附件原件、模型、数据库、Cookie或凭据。归档属受保护历史，迁移/备份必须复制并验hash；本地落盘不等于已提交或异地备份。

## 13. 官方依据与待验证推论

查阅日期：2026-10-29。以下只支持组件语义；上述业务协议、预算和指标是本项目设计，需实现与验证。

- [RocketMQ 消费重试](https://rocketmq.apache.org/docs/featureBehavior/10consumerretrypolicy/)：失败/超时可触发重投，重试耗尽可进死信；文档区分SimpleConsumer的不可见时间与PushConsumer行为，并明确限流不应靠持续消费失败实现。因此采用预留额度再拉取，业务重试由任务状态控制。
- [Redis 锁模式](https://redis.io/docs/latest/develop/clients/patterns/distributed-locks/)：带过期时间的互斥仅在有效期内成立，释放应校验持有者。由此设计Redis提示层与MySQL fence；Redis租约不是外部索引发布的最终凭据。
- [MySQL 8.4 锁定读](https://dev.mysql.com/doc/refman/8.4/en/innodb-locking-reads.html)：可用短事务行锁领取queue-like记录，SKIP LOCKED适合此类争用规避，不能当作一般一致性读取。实际迁移必须验证MySQL行为。
- [Milvus upsert](https://milvus.io/docs/upsert-entities.md)：更新依据主键；当前页面包含新版本语义。本版只据此选定稳定主键方向，不把新版特性套到Compose声明的2.3.15上；实际版本兼容试验是P0/P3门槛。

学习顺序、示例、面试问答见同版本 [learning.md](learning.md)。
