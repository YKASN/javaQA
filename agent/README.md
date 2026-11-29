# Python computation service

2026-10-30 当前Java历史契约java-history-text-v1：仅问答文本，不继承历史来源依赖、附件或摘要；内部执行/actor/chat绑定仍检查，新检索与实际文件读取仍授权。旧java-verified-v1仅保留兼容调用，当前Java聊天不再发送它。见[新规则结果](../docs/optimizations/CHAT-HISTORY-TEXT-20261030-V1/results.md)。

2026-10-29 模型网关：Java启用模型保护时在计算RPC携带受信的`X-Model-Gateway-Required: true`；Python保留提示词/算法，每次模型HTTP必须经Java网关，传递actor、execution和deadline。本地开关不能关闭Java强制要求；失败不退回直连。文本模型支持范围、2MiB有界响应中转、配额与持久化配置见[手册](../docs/optimizations/MODEL-GUARD-20261029-IMPL1/runbook.md)。性能profile仍禁止真实生成。

2026-10-29：持久层已迁到 Java + MyBatis/MySQL/Java Milvus SDK。运行时仅使用 `backend_data` RPC 和 `runtime_support` 计算契约；`RESEARCH_DOCUMENTS_DIR`/`BM25_INDEX_PATH` 是显式旧数据迁移输入，普通问答不从这些文件加载。BM25 从 Java 返回的当前授权 chunk 在内存构建，数据库 revision 只用于读模型失效，不是正文新鲜度或权限凭证。详见 [迁移记录](../docs/optimizations/JAVA-PERSISTENCE-20261029-V1/results.md)。

> GPU查询并行配置：QUERY_EMBEDDING_WORKERS=4（1..8）独立模型副本/stream，共享有界queue；GPU_STAGE_SCHEDULING_ENABLED=false默认允许向量与重排重叠。real_kb.py用--embedding-workers和--gpu-stage-scheduling记录配置，旧互斥单worker对照需显式1/on。新容量以EMBED-PARALLEL-20261028-V1实测记录为准。

> 2026-10-28 当前职责契约 JAVA-BOUNDARY-V3：Java统一历史/Memory复用、最终授权、缓存生命周期、目录与请求编排。Fast/Thinking/auto均只调用一次完整Python `/api/internal/chat/retrieval/stream`，不再提供Fast prepare/answer阶段接口。Java选择的内部Memory携带`authorization=java-verified-v1`及完整来源依赖；Python验证内部身份/execution并在模型使用前向Java批量确认当前权限，不重复逐条筛选历史。企业引用保留原始片段和metadata，允许内容版本变化；附件仍校验当前owner/范围/过期/version/hash。下方较早V1/V2说明为历史，以本段为准。见[实现与验证记录](../docs/optimizations/JAVA-BOUNDARY-20261028-V3/results.md)。

> 2026-10-28 JAVA-BUSINESS-MIGRATION-V2：此前约定的业务职责已迁至 Java：目录/统计直接查询 active+site/space 元数据；Fast 由 Java 在同一 lease/deadline 内调用 Python prepare→answer；性能缓存 list/select/fresh-get/put 与独立模拟器调用由 Java 管理。Python 保留无状态检索/上下文/模型/解析/Thinking 算法及计算边界实时 Java 授权。Python 缓存业务桥接删除，旧性能 ask/证据 check/目录列表及内部缓存回调返回410。缓存 epoch、模拟器和 preparation-only 配置归 backend。计时契约 java-business-v2，不与旧成绩混比。本轮未编译/测试/部署，UNVERIFIED。 [本轮完整结果](../docs/optimizations/JAVA-BUSINESS-MIGRATION-20261028-V2/results.md)。更早相反描述保留为历史。

2026-10-28 第一阶段职责迁移：Java 自己的 Chat/Memory/发布/Reader 授权不再经过 Python `/api/internal/evidence/check`。该接口暂保留兼容用途；Python `AccessGuard` 仍收集证据并在检索、模型使用和返回边界咨询 Java 实时权限。默认企业 `/api/access/documents/{id}/source` 忽略旧 expected_hash/version，显式历史 provider 保持强检查。Reader 的保存片段由 Java 返回，不重读企业正文。本轮 UNVERIFIED，见 [结果](../docs/optimizations/JAVA-EVIDENCE-AUTH-20261028-V1/results.md)。

> 2026-10-28 当前运行契约：用户角色→空间权限由 Java 内存维护，授权事务提交或受保护 permissions-changed 信号刷新；文档更新独立。企业召回内容允许新旧混合，不在模型/返回/Reader/Memory 边界重读正文校验 hash/version；附件及显式历史策略保持原检查。身份、execution、空间过滤仍保留。具体实现、维护和测试见 docs/optimizations/PIPELINE-20261028-V2/。本文更早的相反描述作为旧设计记录，以本段为准。

This internal FastAPI service performs retrieval, grounded model inference, current local-space source checks, stateless file parsing/previews and pure Memory compaction planning. Java in `backend/` owns login/sessions/CSRF, all application records and encrypted chat attachments. Python requests live Java authority through `BACKEND_BASE_URL` / `BACKEND_INTERNAL_TOKEN` and never reads a Web business database.

Java decides employee/supervisor access by numeric space ID. Python uses metadata-only `/internal/python/access/search-scope` before retrieval, then validates actual candidates against current Java source authority. Preparation no longer reads every source JSON. Spaces compile to doc IDs for the current index schema; title/date refinements use BM25 title metadata. The simulated question cache uses Java-authorized space-ID entries, without Python role rules. See [implementation status](../docs/optimizations/JAVA-SPACE-SCOPE-20261027-V1/results.md); this change has not been tested or compiled per user instruction.

Start `python agent/serve.py` from root with exported environment or use `scripts/start.ps1` / `scripts/start.sh`. Configure `agent/.env.example` with matching Java service credentials, explicit local user/site/space grants, model and isolated retrieval paths. All API calls require bearer plus Agent internal token. `/private-files`, configuration writes and distributed business workers are removed. Bind to loopback/private networking; browsers call Java only.

Run `python -m pytest` here. See the root [README](../README.md), [integration contract](../docs/access-evidence/access-evidence-integration.md) and [runbook](../docs/access-evidence/access-evidence-runbook.md). Historical Agent quality reports remain unchanged and are not Java migration acceptance.


GPU-EMBED-QUEUE-20261028-V1：在线问题可用同一BGE模型FP32在cuda:0编码；独立高优先级CUDA stream、有界微批队列32/最大batch16/合批3ms，各请求Future独立返回向量、deadline与取消剔除过期任务，worker不合并权限上下文。队列满为429/embedding_capacity_exhausted，仍计失败/拒绝，不是成功QPS。显式参数--embedding-device cuda:0 --embedding-batching on，CPU回退用cpu/off。8个并行预热请求是新协议。当前本地组件env已选择经过验证的CUDA Python，scripts/dev.py通过AGENT_PYTHON_EXECUTABLE运行Agent并校验实际CUDA内核；示例保持可移植默认值。该轮性能结果见版本results.md，向量数值校验不是答案质量或容量验收。
