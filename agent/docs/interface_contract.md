# javaQA Vue–Java–Python interface

2026-10-29 ASYNC-DOCUMENT-V3：启用附件异步开关后，上传耐久接受返回 HTTP 202，附件视图含 `job_id`、`status_url` 和 `status=queued`；前端按状态退避轮询，后台开始后为 `parsing`。仅 `ready`/`needs_review` 可继续现有选择与审阅流程；失败、删除、修订、到期和人工重试保留版本/hash/owner/范围检查。超出后台积压额度返回 429，不能回退同步解析。知识库维护提交需双 token，202 不等于索引已发布；详见[运行手册](../../docs/optimizations/ASYNC-DOCUMENT-20261029-V3/runbook.md)。

> 2026-10-29 MODEL-GUARD：保持Java业务权威与单次Python计算RPC。启用后，实际模型HTTP改经带独立凭证和execution的Java内部出站网关，每attempt扣RPM/Token；Java强制标志跨Python线程上下文传递，禁止失败后直连回退。浏览器不持有网关凭证或选择provider URL。JSON性能路由保留429/503/504失败；已经建立的Chat SSE以错误帧提示稍后重试。来源权限、附件和最终发布检查保持原契约；模拟生成不保存答案。见[实施记录](../../docs/optimizations/MODEL-GUARD-20261029-IMPL1/results.md)。

> 2026-10-28 JAVA-BUSINESS-MIGRATION-V2：此前约定的业务职责已迁至 Java：目录/统计直接查询 active+site/space 元数据；Fast 由 Java 在同一 lease/deadline 内调用 Python prepare→answer；性能缓存 list/select/fresh-get/put 与独立模拟器调用由 Java 管理。Python 保留无状态检索/上下文/模型/解析/Thinking 算法及计算边界实时 Java 授权。Python 缓存业务桥接删除，旧性能 ask/证据 check/目录列表及内部缓存回调返回410。缓存 epoch、模拟器和 preparation-only 配置归 backend。计时契约 java-business-v2，不与旧成绩混比。本轮未编译/测试/部署，UNVERIFIED。 [本轮完整结果](../../docs/optimizations/JAVA-BUSINESS-MIGRATION-20261028-V2/results.md)。更早相反描述保留为历史。

> 2026-10-28 第一阶段迁移：Java 的历史/Memory 复用和最终发布直接校验证据，不再请求 Python 再回调 Java。引用 Reader 保持 `{evidence, source}` 形状，企业 `source.content` 为当时引用片段，保留原始 metadata，`read_status=saved_evidence_excerpt`；不会校验它与当前企业正文相同。附件仍按当前版本/hash。Python 保留计算边界实时授权及模型算法。未编译/测试/部署（UNVERIFIED），见 ../../docs/optimizations/JAVA-EVIDENCE-AUTH-20261028-V1/。

> 2026-10-28 当前运行契约：用户角色→空间权限由 Java 内存维护，授权事务提交或受保护 permissions-changed 信号刷新；文档更新独立。企业召回内容允许新旧混合，不在模型/返回/Reader/Memory 边界重读正文校验 hash/version；附件及显式历史策略保持原检查。身份、execution、空间过滤仍保留。具体实现、维护和测试见 docs/optimizations/PIPELINE-20261028-V2/。本文更早的相反描述作为旧设计记录，以本段为准。


Current Confluence policy (2026-10-25): **confluence_space_local**. Java owns explicit local user/site/space read grants and synchronized source mappings; Python rechecks current local grants and source hash/version at every model/release/Reader/Memory boundary. Native page-permission HTTP is removed from the default Q&A path. Page restrictions, groups and realtime native ACL synchronization are outside this initial scope. Catalog maintenance requires both the internal service token and a separate publisher token. See [local space setup](../../docs/access-evidence/local-space-access.md). Historical native-policy reports keep their original meaning.

The current [API contract](API_CONTRACT.md) and cross-component [integration contract](../../docs/access-evidence/access-evidence-integration.md) define the reduced product as of 2026-10-25.

Only enterprise knowledge and conversation attachments are available for retrieval. Browser input cannot supply authorization, Memory or private-source contexts. The Java backend establishes enabled identity, CSRF, Chat ownership, Snapshot/Tail lineage and attachment allowlists. The Agent revalidates current source permissions/hash/version at each model and release boundary. Saved snapshots stay readable under the established local browsing policy.

Research jobs/plans/reports, Topic summaries/members/document pools and Personal Library APIs and their UI are removed. Branch follow-ups create ordinary owner-bound chats. Uploads create only chat attachments. Java serves verified final-answer SSE. The old Nitro/Redis Chat workers and resumable-run protocol are removed; sessions and execution handles are local to one Java process.

Historical SQL migrations remain under `docs/archive/migrations`; Java owns `app_*` tables and does not import the original application database automatically. Historical documents describe the original product and do not override this interface.

Only the explicit loopback performance response includes bounded `observation.version=1` numeric spans/counts for internal timing. Java preserves them and adds RPC-before/after timings; JMeter exports them without request/source content. Ordinary Chat/Memory/citation contracts and authorization checks are unchanged; see [API contract](API_CONTRACT.md).

2026-10-27 current reranker computes scores directly; the Java/Python numeric-score cache and internal endpoints have been removed. Bounded independent models and GPU inference remain. Redis is still available for the separate question/Top5 cache, whose TTL never replaces current source checks.

2026-10-27 latest space-ID policy: Java maps employee/supervisor roles to explicit numeric space sets; all source queries, including supervisors, apply that set. Python preparation calls `/internal/python/access/search-scope` for metadata-only index filters and performs no whole-corpus JSON validation. Candidates and release boundaries still check live Java authority and actual source content/version. Question cache `space-id-v2` is filtered by Java current source spaces; Python and the selector no longer compare grades. Browser input cannot set authoritative scope. Java/Python/simulator updates require coordinated deployment. This implementation is unverified per the user's no-tests instruction; see `../../docs/optimizations/JAVA-SPACE-SCOPE-20261027-V1/`.


2026-10-28：默认关闭的 `PERFORMANCE_PREPARATION_ONLY=true` 只用于显式 loopback 性能配置。保留真实检索/重排和授权，用正式 Fast 提示词及客户端构造函数完成生成请求 JSON 序列化即返回；无生成HTTP或模拟等待，禁用问题缓存。标记 `generation_payload_ready`、`generation_called=false`，返回包体字节数/摘要，不返回内容。仅覆盖首轮文本，无附件/Memory，不代表完整Chat容量。JMeter必须加 `--preparation-only` 核对边界，与旧生成完成成绩分开记录。复现用 real_kb.py 同名开关和当前索引的独立 seed。


2026-10-28 用户指定8路重排：`RERANK_CONCURRENCY`默认8、支持1..8；Java执行预算默认32（准入仍由开关控制），队列16/每用户3/等待15秒。`real_kb.py --rerank-concurrency 8 --java-active 32`不再限制GPU单副本。复现原限制请显式传`--rerank-concurrency 1 --java-active 8`；旧报告保留原配置与成绩。真实GPU8副本兼容性已检查，新的QPS收益尚未测量。见docs/optimizations/RERANK-8WAY-20261028-V1/。


2026-10-28 并发预算修复：工具池默认32工作线程+16等待，与Java32活跃预算配合。性能接口工具容量满返回429/tool_capacity_exhausted；Java仅保留这一已知错误代码，JMeter允许显式过载分类但仍保留失败标志/拒绝率、排除成功吞吐。其他429/503不会被自动豁免。real_kb.py用--tool-workers和--torch-threads显式记录工具和进程算子线程；GPU试验Torch默认8，CPU默认原rerank线程值；旧配置需显式--tool-workers 8 --torch-threads 24。见PIPELINE-CAPACITY-20261028-V1。


PIPELINE-CAPACITY-20261028-V1补充：`QUERY_EMBEDDING_CONCURRENCY=4`只约束问答query编码，工具线程仍32；记录embedding_wait/embedding_compute和tool.queue_wait_us。每个CUDA副本拥有独立计算stream并等待权重加载stream，GPU评分使用原生Tensor输出整批回传CPU，新旧分数和Top5已校验一致。Torch2失败试验已保留，当前GPU筛查显式Torch8、tokenizer内部并行关闭；短时QPS结论见该版本results.md。


GPU-EMBED-QUEUE-20261028-V1：在线问题可用同一BGE模型FP32在cuda:0编码；独立高优先级CUDA stream、有界微批队列32/最大batch16/合批3ms，各请求Future独立返回向量、deadline与取消剔除过期任务，worker不合并权限上下文。队列满为429/embedding_capacity_exhausted，仍计失败/拒绝，不是成功QPS。显式参数--embedding-device cuda:0 --embedding-batching on，CPU回退用cpu/off。8个并行预热请求是新协议。当前本地组件env已选择经过验证的CUDA Python，scripts/dev.py通过AGENT_PYTHON_EXECUTABLE运行Agent并校验实际CUDA内核；示例保持可移植默认值。该轮性能结果见版本results.md，向量数值校验不是答案质量或容量验收。
