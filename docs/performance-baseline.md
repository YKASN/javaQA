# 基础性能观测：真实检索 + 独立模型延迟模拟器

> 2026-10-28 JAVA-BUSINESS-MIGRATION-V2：此前约定的业务职责已迁至 Java：目录/统计直接查询 active+site/space 元数据；Fast 由 Java 在同一 lease/deadline 内调用 Python prepare→answer；性能缓存 list/select/fresh-get/put 与独立模拟器调用由 Java 管理。Python 保留无状态检索/上下文/模型/解析/Thinking 算法及计算边界实时 Java 授权。Python 缓存业务桥接删除，旧性能 ask/证据 check/目录列表及内部缓存回调返回410。缓存 epoch、模拟器和 preparation-only 配置归 backend。计时契约 java-business-v2，不与旧成绩混比。本轮未编译/测试/部署，UNVERIFIED。 [本轮完整结果](optimizations/JAVA-BUSINESS-MIGRATION-20261028-V2/results.md)。更早相反描述保留为历史。

2026-10-25。默认测试模式为 Fast；请求、响应和评测产物记录 `weight_mode=fast`。目标：在不消耗生成模型 API 的情况下，观测 Java 业务接入、权限检查、实际 TopK 检索及一次远程生成等待的性能。答案文本不参与合理性评分。

每项优化和每版测试必须持久化，统一入口为 [优化与评测历史](testing/performance/HISTORY.md)。版本台账及不可覆盖的证据归档要求见 [记录规范](testing/performance/evaluation-recording.md)；失败、中断和历史限制同样保留。

首轮真实知识库 Fast 基线已执行，见 [中文报告](testing/performance/formal-fast-20261025-zh.md)、[冻结计划](testing/performance/formal-fast-20261025-plan.md) 与 [到达率复测补充](testing/performance/formal-fast-20261025-arrival-addendum.md)。使用 85 份文档、771 个分块、实时原生权限；闭环并发 1/4/8 各三轮共 144 条，另有有效到达率复测 15 条，全部业务成功。最初到达率运行的 15 条因 setup 预热导致调度赶发而排除，原始数据仍保留。后续优化应匹配这些真实运行的语料/问题/模式/环境/计划，不使用 controlled-fixture smoke 作为容量对照。

后续 [内部观测报告](testing/performance/internal-observation-20261025-zh.md) 将检索/权限拆为请求隔离的数值 span，复用相同工作负载在并发 1/8 各采样一轮共 36 条，定位原生权限 HTTP 调用量及 reranker 推理锁排队。已恢复的内部传输失败也被记录。该轮是诊断，不作为性能提升或重复稳定性验收；详见 [计划](testing/performance/internal-observation-20261025-plan.md)、[重试说明](testing/performance/internal-observation-20261025-retry-note.md) 和 JMeter `observations.py` 分析入口。

基于该诊断的 [优化方案](performance-optimization-plan-20261025.md) 已按用户最新决定改为本地空间级授权。`confluence_space_local` 已实现，新的 [三轮 Fast 基线](testing/performance/space-local-20261025-zh.md) 共 144/144 成功，原生权限 HTTP 为 0，在途本地撤权阻止释放；后续再评测 reranker 参数。本文原生权限基线保留为旧策略记录，授权语义不同的两组数据不能强行当作同语义优化对照。

```mermaid
flowchart LR
    L["压测脚本<br/>真实 session / CSRF"] --> J["Java /api/performance/ask<br/>身份与聊天归属"]
    J --> P["Python<br/>真实 hybrid 检索 TopK / 权限和版本"]
    P --> S["独立 Simulator<br/>异步随机等待 3～4 秒"]
    S --> P
    P --> J
    J --> L
```

## 测量边界

本次实现一个独立、默认关闭的基线接口，不改正式聊天的答案质量门禁。Java 不相信浏览器提供的用户或证据，依据实际登录会话获取用户、检查已有聊天归属、创建会话绑定的短期探针句柄，再调用 Python。多个探针可并行，不占用正式聊天的 busy 状态，不写模拟 assistant 消息。

Python 使用现有 `search_documents` ToolExecutor 的 direct retrieval 路径及 AccessGuard，执行实际 hybrid 检索与权限过滤，选择最多请求数量的可用证据发送给独立模拟服务。在发送前和等待后重新检查当前权限、版本与执行句柄。模拟服务不运行模型，不关心文本正确性；只接收并计算 TopK 摘要、异步等待，再返回标记为 simulated 的任意文本。Python 校验 request ID、TopK 数量和摘要，证明接收的是这次检索的输入。

性能模式下真实生成模型 HTTP 传输会明确拒绝，误点普通聊天也不会消耗生成模型 API。模型错误不会自动降级为模拟答案。已有检索、embedding、reranker、Milvus 和 Java 当前本地空间授权按实际配置运行，问答路径不再发起原生权限 HTTP；使用本地 embedding 可以避免远程 embedding 费用。

该基线不包含 Thinking 多轮工具规划、MiniCheck、真实答案评分、回答消息持久化、Memory 压缩或逐 token SSE，不据此宣称这些完整链路的容量。普通 Java/Spring 会话与已有聊天读取、跨服务权限回调仍是真实执行的。

## 启动与运行

正式评测优先使用 [JMeter CLI/JMX](../scripts/performance/jmeter/README.md)；以下 Python load 命令用于简易自检。

先按项目运行手册配置好 `backend/.env`、`agent/.env`、本项目隔离的知识库/索引与显式本地空间授权。两个服务的内部密钥必须匹配。当地开发账号必须显式启用 loopback `ALLOW_DEV_LOGIN=true` 和 `SESSION_COOKIE_SECURE=false`。`dev-user` 仍需显式空间授权及当前来源映射；性能模式不授予权限，初始化见空间授权运行手册。

在根目录启动：

```powershell
.\scripts\start.ps1 -Performance
```

Unix 对应 `./scripts/start.sh --performance`。启动器增加独立模拟服务（默认 8011），仅向 Java/Python 子进程注入 `PERFORMANCE_TEST_ENABLED=true`，向 Python/模拟器注入临时随机共享密钥，不打印密钥、不覆盖已有 `.env`。默认生成延迟为每次独立 `Uniform(3,4)` 秒；使用 `infrastructure/model_simulator/.env.example` 可设置受控延迟、输出长度及容量。三个业务服务及模拟器都在回环网络运行。

准备 UTF-8 问题文件，每行一个能在当前已授权知识库命中的实际问题，测试默认英语。文件留在 ignored 的本地产物目录，例如 `artifacts/performance-queries.txt`。输入问题集的 SHA-256 与问题数写入报告，原文不复制到报告。

在另一个终端运行（根目录；使用已安装依赖的 Python）：

```powershell
.\.venv\Scripts\python.exe scripts/performance/load.py --dev-login --queries artifacts/performance-queries.txt --concurrency 10 --requests 100 --warmup 2 --top-k 5
```

依次测试并发 1、5、10、20、50，保持问题集、索引、缓存、模拟器配置、机器资源和其他进程负载不变；每档至少三轮，保留所有原始结果，不只选择最快一轮。100 个样本用于初步探测，不足以稳定刻画极端尾延迟；确定场景后再增大样本并持续观察。

脚本先建立一个真实登录 session 与一个仅含 setup 用户消息的聊天，随后每个 Worker 使用独立 HTTP 连接池，共享同一用户/聊天和认证上下文。登录、setup 与 warmup 不计入正式测量。它是固定并发、完成后补下一个请求的闭环负载，不是固定到达率或多员工负载；未来多用户压测应提供独立用户授权数据，不能把当前请求数说成员工人数。

已有登录会话可以通过 `--cookies-file` 指定 ignored JSON 文件（包含 JAVAQA_SESSION 和 csrf-token），并以 `--chat-id` 复用自己拥有的聊天。不要把 cookie 放到命令参数或提交到 Git。脚本不删除已有数据，setup 聊天会保留；可在测试后通过正常 UI 删除。

## 观测指标及解释

每次运行输出到 `artifacts/performance/<UTC-run-id>/`，包含 `samples.csv` 与 `summary.json`；两者不包含问题正文、证据原文、模型密钥或 session cookie。原始样本保留 request ID、TopK 数量/摘要、结果类别和耗时。

| 字段 | 测量边界 |
| --- | --- |
| client_e2e_ms | 客户端 HTTP 发出到解析响应结束，包括 Java 安全过滤、网络与排队 |
| java_controller_ms | Java 控制器入口到完成返回前，包括归属/执行句柄及 Python RPC；不含前置过滤和响应序列化 |
| java_python_rpc_ms | Java 等待 Python HTTP 完整响应，包含网络及 Python 排队 |
| retrieval_with_access_ms | Python 路由开始到真实检索与发送前权限检查完成 |
| generation_roundtrip_ms | Python 调用独立模拟服务的完整往返，包括网络、解析、模拟服务等待 |
| delay_target_ms / delay_actual_ms | 本次抽样目标等待 / 模拟服务实际等待时长；调度可能让实际等待超过目标 |
| release_access_ms | 返回后当前身份、来源版本及权限复核 |
| agent_total_ms | Python 性能路由总耗时，不含进入同步路由前的线程池排队 |
| non_simulated_ms | 每个样本 client_e2e_ms 减去该样本 delay_actual_ms，观察非模拟等待的开销 |

报告给出所有请求的端到端 P50/P95/P99，以及成功请求的各阶段分位数；HTTP/传输/契约错误单独统计。空 TopK 返回 `no_context`，不调用模拟器，不计为成功生成，单独计算比例。压测有错误或空上下文时返回非零退出码，避免把失败快返回误判为性能提升。

吞吐分别报告所有已完成请求与成功请求每秒数量；样本延迟使用 nearest-rank 分位数。各阶段有包含关系，不要相加。非模拟开销先逐请求做差，再求分位数；不要计算 `P95(E2E)-3500ms` 或两个 P95 相减。负载生成器也应记录 CPU/连接限制，单机测试需区分压测器、模拟器及业务进程之间的资源争用。

例如闭环并发 10、平均人为等待 3.5 秒时，忽略其他开销的理想吞吐约为 10/3.5≈2.86 次/秒。这是等待型场景，不是 Java CRUD 的 QPS 上限。重点比较同配置下的非模拟开销、排队增长、成功吞吐与错误率。

模拟服务提供受同一 bearer 密钥保护的 `/metrics`：active、peak、completed、rejected、aborted 计数及延迟 histogram。默认最多 1000 个同时受理请求，超额立即 429，不增加隐藏等待队列。当前单个异步 Worker，四个请求等待可重叠；它不模拟 token 生成速度、GPU 计算、供应商配额或所有外部故障。

## 可复现验证与当前结果

```powershell
mvn -f backend/pom.xml package
.\.venv\Scripts\python.exe scripts/performance/smoke.py
```

此冒烟测试使用临时端口、随机密钥和临时 H2，启动三个真实 HTTP 进程（Java、Python、独立模拟器），运行同一压测脚本。只有检索与 native read 是明确标注的受控 fixture；本地授权、会话、CSRF、执行句柄回调、HTTP TopK 传输、摘要核对及 3～4 秒等待实际执行。它不是实际 Milvus/Confluence 验收。

2026-10-25 本机首次冒烟：4 个并发请求全部完成，总测量时长 4.055 秒；实际模拟等待 P50 为 3438.320 毫秒。同配置第二轮冒烟 4 个并发全部完成，总测量时长 4.115 秒，实际模拟等待 P50 为 3657.289 毫秒。这两个小样本只验证链路与并发等待，没有建立容量结论。模拟器独立测试覆盖真实默认延迟、并行、鉴权、载荷/容量约束、取消后计数回收；接入测试覆盖错误来源、空 TopK、检索失败、撤权及阻止真实模型调用。

正式基线需在已配置的实际知识库上执行上述 load 命令，另记代码提交、硬件、数据量、native 权限模式、embedding/reranker、索引与缓存状态、模拟服务参数及重复运行结果。沿用历史问答质量分数不能代替本次性能结果。

后续正式评测引擎的候选、负载模型和回归门禁要求，见[压测工具选型调研](performance-tool-selection.md)。已按用户选择接入 [JMeter 正式评测入口](../scripts/performance/jmeter/README.md)。本文 Python 脚本命令保留作链路自检，正式评测使用 JMeter，监控栈尚未接入。
# Reranker 参数与来源校验复用（2026-10-25）

`RERANK_SOURCE_SNAPSHOT_DEDUP=true` 默认只复用一次候选校验内部的文档投影/哈希；逐条校验片段，后续依赖检查和取得模型锁后的最终复核仍重新执行，不缓存权限结论。设为 `false` 可恢复对照读取路径。此开关不影响 Reader、Memory 或生成/释放时的独立门禁。

`RERANK_CPU_THREADS` 保持可移植默认4；`RERANK_BATCH_SIZE` 默认8，合法范围分别为1–32、1–100。修改模型线程配置需重启 Python 服务，让缓存模型重新初始化。线程设置也会影响同进程的其他 Torch 模型；不同硬件应重新压测，不把更多线程当成普遍更优。非法参数显式失败，不伪装为成功的排序降级。

性能轨迹新增 `reranker.lock_held`（包含最终来源检查及推理）、实际/配置 CPU 线程、batch 大小、同次校验快照复用次数。实际线程计数来自执行推理的上下文，不以环境变量替代测量。`lock_held` 与其子阶段有包含关系，不能直接相加。

版本化执行方案和学习说明见 [RERANK-20261025-EXEC](optimizations/RERANK-20261025-EXEC/plan.md)，每版实测见 [历史台账](testing/performance/HISTORY.md)。本段是配置和观测说明，不替代正式性能结果或答案质量验收。

