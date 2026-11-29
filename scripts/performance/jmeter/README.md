# JMeter 性能评测入口

2026-11-02 新增显式 `run.py --track real-chat`：调用正常 Java Chat 接口和真实本地 Llama，要求 `PERFORMANCE_TEST_ENABLED=false`，不使用模拟器。完整接收 SSE 仅用于判定问答完成，不开展逐 token 容量测试。成功须有非空回答、引用、完整来源信息、finish/[DONE] 且无错误帧或无上下文状态；实际答案和身份只保存私有目录。独立员工、问题与全新输出目录由命令显式指定。见 docs/optimizations/LOCAL-LLAMA-JMETER-20261102-V1/plan.md；旧模拟成绩不作为此轨道基线。

2026-10-30 历史规则已切换qa-text-v1。当前chat_context_steady.py仅接受--comparison cache；V5 implementation对照需冻结旧源码，不能用新代码复现。新规则需重新对比SQL/Redis，本版只做功能回归，无性能结论。

> GPU查询并行配置：QUERY_EMBEDDING_WORKERS=4（1..8）独立模型副本/stream，共享有界queue；GPU_STAGE_SCHEDULING_ENABLED=false默认允许向量与重排重叠。real_kb.py用--embedding-workers和--gpu-stage-scheduling记录配置，旧互斥单worker对照需显式1/on。新容量以EMBED-PARALLEL-20261028-V1实测记录为准。

> 2026-10-28 JAVA-BUSINESS-MIGRATION-V2：此前约定的业务职责已迁至 Java：目录/统计直接查询 active+site/space 元数据；Fast 由 Java 在同一 lease/deadline 内调用 Python prepare→answer；性能缓存 list/select/fresh-get/put 与独立模拟器调用由 Java 管理。Python 保留无状态检索/上下文/模型/解析/Thinking 算法及计算边界实时 Java 授权。Python 缓存业务桥接删除，旧性能 ask/证据 check/目录列表及内部缓存回调返回410。缓存 epoch、模拟器和 preparation-only 配置归 backend。计时契约 java-business-v2，不与旧成绩混比。本轮未编译/测试/部署，UNVERIFIED。 [本轮完整结果](../../../docs/optimizations/JAVA-BUSINESS-MIGRATION-20261028-V2/results.md)。更早相反描述保留为历史。

用户已选择 Apache JMeter 作为 javaQA 的正式压测引擎。固定版本 5.6.3，无第三方插件，使用 Java 21 验证；JMX 可在 GUI 查看/调试，正式执行使用下面的 CLI 包装器。它负责配置、脱敏、报告与结果门禁，不替代 JMeter 产生负载。

默认固定 `weight_mode=fast`。CLI、请求、响应校验、manifest 与 summary 均记录 Fast；首版不接受 Thinking，以避免跨模式比较。该路径只测 Fast 的真实检索与一次模拟生成等待，不包含正式答案质量校验/持久化。

## 会话上下文读路径（2026-10-29）

V5：`chat_context_steady.py --comparison implementation`以同JAR、双方缓存开启对比legacy与优化路径，预检与每阶段响应验证实际开关。`--redis-timeout-ms`默认100；显式250实验必须双方相同且记录manifest，不能替代生产100ms验收。保留所有失败组和预热，仅选六组稳态；[V5结果/限制](../../../docs/optimizations/CHAT-CONTEXT-CACHE-20261029-V5/results.md)。

`--track context-read`调用`/api/performance/context`，保留真实session、CSRF、owner、execution和Java上下文授权，校验Fast、内容摘要与不持久化契约；只测组装，不调用Python、模型或独立模拟器。阶段字段是`context_load_ms`，不能将其解释为检索/完整回答延迟。独立身份可提供`expected_context_sha256`验证同一历史的语义一致。

在独立Redis上运行受控长短历史的三轮开关对照：

```powershell
.\.venv\Scripts\python.exe scripts/performance/chat_context_fixture.py --jar backend/target/backend-0.1.0-SNAPSHOT.jar --redis-port 16409 --employees 10 --loops 20 --rounds 3 --output artifacts/performance/UNIQUE-CONTEXT
```

每组独立H2，员工历史按1/12/100/1000轮分桶；同一JAR交错SQL/Redis、Redis/SQL、SQL/Redis。运行器先PING，再确认预检命中计数增加，正式样本后确认足够命中且没有降级；只把开关设true不足以证明使用了缓存。`--jmeter-home`可复用已校验的5.6.3安装。夹具是手写英文历史，不能代替MySQL真实数据稳态、知识库检索容量或MQ恢复验收。

此轨道源码指纹范围明确标为`java-chat-context-v2`：Java源、POM、JMeter及相关夹具/记录工具和Redis配置；Python检索代码不参与该请求。其他retrieval轨道保持完整源码范围。若共享工作区持续修改，应先创建独立源码快照、从该快照构建，并在同一快照运行工具，归档源码/JAR摘要；运行期间源码变化必须失败，不能对不同源码成绩计算提升。实测与限制见[会话缓存V2](../../../docs/optimizations/CHAT-CONTEXT-CACHE-20261029-V2/results.md)。

## 企业多员工与突发流量方向（2026-10-26）

2026-10-29 补充：`scripts/performance/chat_context_steady.py`提供隔离MySQL的冷读取→独立预热→稳态上下文对照。默认30员工、30RPS、预热60秒、稳态180秒、三轮交错，同进程保持热状态；实际命中、无bypass及稳态context SQL增量必须过门禁。需要`--jar`、`--redis-port`、`--jmeter-home`、`--mysql-client`、`--mysql-admin-file`、`--mysql-private`和全新`--output`。私有文件只放ignored路径；新库以javaqa_chat_v3_开头保留，绝不清空业务库。冷/预热不混入稳态；MySQL缓冲池也预热。不调用模型，不代表真实知识库容量。协议与结果见[会话缓存V3](../../../docs/optimizations/CHAT-CONTEXT-CACHE-20261029-V3/plan.md)。

当前默认单机、单 Java。性能只用模拟生成，不调用真实大模型，也不测流式输出。新增 `real_kb.py --workload enterprise --employees 30 --admission on --sql-observation on` 执行[三轮企业场景协议](../../../docs/optimizations/ENTERPRISE-SINGLE-20261026-V2/plan.md)。必须同时指定新的 `--private-runtime` 和 `--output`，以及已有真实数据的 `--existing-runtime`；目录不可复用。

开放到达可用 `--employee-pattern hotspot` 把约50%请求分配给slot0、其余轮转其他独立员工，默认 `balanced`。热点只支持独立身份与 arrival/burst，不支持共享账号或 closed。分配模式进入 workload/可比性指纹；员工实际分配和成功/合法拒绝/未知失败分别核对。新曲线为 `enterprise-single-surge-v2.json`，不要与旧10员工曲线直接比较提升。恢复阶段的拒绝仍是失败，不能因高峰允许429而豁免。

### Java准入的真实A/B与过载实验

[已测结果](../../../docs/optimizations/JAVA-ADMISSION-20261026-V1/results.md)及[学习/面试解释](../../../docs/optimizations/JAVA-ADMISSION-20261026-V1/learning-results.md)。源码冻结后，用同一JAR交错关闭/开启单实例准入，必须保留正常负载与过载结果的区别：

```powershell
.\.venv\Scripts\python.exe scripts/performance/admission_compare.py --existing-runtime .cache/reranker-20261025 --private-runtime .cache/UNIQUE-ADMISSION --output artifacts/performance/UNIQUE-ADMISSION
```

`real_kb.py`可显式选择`--admission off|on`、`--workload normal|overload`。比较器的退出0代表执行计划完成，控制组过载可作为失败诊断继续；逐组结论读取cohorts.json和各summary，不凭控制台末行认定全部请求成功。当前默认参数8执行/16等位/每用户3/15秒，都是单Java实例范围；普通应用的本机开关来自backend/.env，而独立实验由命令显式控制。

`run.py --allow-admission-rejections`仅用于独立身份的retrieval arrival/burst试验：只将`model_capacity_full`、`model_user_limit`、`model_queue_timeout`的真实429识别为已知拒绝；仍保留JTL失败标志、原始error_rate和拒绝率，另列成功/拒绝/全部延迟及unexpected_failure_rate。未知429/503、空TopK或全拒绝仍失败。正常评测不可打开此开关以抹平错误。JMeter原始dashboard将429显示为失败，这是原始证据，不应改成成功。

新增每请求`java_admission_wait_ms`与`java_remote_call_ms`，前者不能与Python锁等待等P95直接相加。runtime数字快照记录精确峰值预算以及Hikari/JVM/RPC计数；采样观测不等于SQL逐语句追踪，也不是Micrometer/Prometheus部署。正式Chat的SSE错误帧语义和容量需另外验收，不能拿JSON探针代替。

现有开发数据的正式基线应使用真实 Agent/索引/模型，见[真实数据三轮结果](../../../docs/optimizations/ENTERPRISE-REAL-20261026-V1/results.md)与[实测面试稿](../../../docs/optimizations/ENTERPRISE-REAL-20261026-V1/learning-results.md)。用户已授权测试员工读取现有非敏感开发数据，可在独立测试库配置同范围授权，不再受原 dev-user 初始化范围限制。下述合成 fixture 只验证工具，不能代替现有系统压测。

本机已有私有运行配置时，先启动本项目原 Milvus/etcd/MinIO，再在根目录运行（两个输出目录必须全新）：

```powershell
.\.venv\Scripts\python.exe scripts/performance/real_kb.py --existing-runtime .cache/reranker-20261025 --private-runtime .cache/UNIQUE-REAL-RUNTIME --output artifacts/performance/UNIQUE-REAL-BASELINE --rounds 3
```

该运行器验证既有85文档/771向量指纹，离线复制已停止测试库，建立10名独立测试员工及显式开发数据授权，运行真实检索并只模拟生成；不接受合成服务冒充真实 Agent。它需要本机私有配置、数据、模型和已构建的 Java JAR，不能仅克隆 Git 就声称完整复现。原私有服务组必须先停止，业务日志、凭据及输入不归档。

后续以 Java / Spring Boot、Redis、RocketMQ 为技术主线，按[实施与评测计划](../../../docs/optimizations/ENTERPRISE-20261026-V1/plan.md)和[学习与面试说明](../../../docs/optimizations/ENTERPRISE-20261026-V1/learning.md)执行。先实现新的负载协议并取得基线，再优化服务。

原 `--dev-login` / `--cookies-file` 计划仍共享用户、会话和聊天，`--users` 是压测线程数，不能解释成独立员工数。新增 `--identities-file` 使用独立员工/会话/CSRF/私有聊天；`--model burst --stages-file` 支持分阶段开放到达，`--track chat-read` 单独测 Java 私有聊天读取。异步任务完成对账、Redis/MQ 故障恢复尚未实现。新负载使用隔离合成身份/数据及显式夹具授权，不能把 dev-user 的真实 RAG 空间授权扩展给新账号。

新评测分别记录在线会话、实际到达率、在途 HTTP/SSE、计算并发、排队深度/最老任务年龄、完成吞吐、拒绝率及恢复时间。提交成功与答案完成分别计时；超载拒绝不能隐藏在成功请求 P95 中。保留原始注入时间线，并修复或规避下述 arrival 预热时序问题。当前旧报告及历史成绩保持原适用范围。

### E0 独立员工设施基线

实施前方案与边界见 [E0 计划](../../../docs/optimizations/ENTERPRISE-E0-20261026-V1/plan.md)，实测与限制见 [结果](../../../docs/optimizations/ENTERPRISE-E0-20261026-V1/results.md)，思路见 [学习说明](../../../docs/optimizations/ENTERPRISE-E0-20261026-V1/learning.md)及[已实现流程与面试稿](../../../docs/optimizations/ENTERPRISE-E0-20261026-V1/implementation-walkthrough.md)。在项目根目录依次构建、运行（不能一边重打包一边使用同一个 JAR）：

```powershell
mvn -f backend/pom.xml package
.\.venv\Scripts\python.exe scripts/performance/enterprise_fixture.py --rounds 3 --output artifacts/performance/UNIQUE-ENTERPRISE-E0
```

运行器启动自己的 Java/H2、Python 合成检索及独立 3–4s 模拟器，通过现有签名 SSO 建立十名员工和两组隔离合成空间授权，验证跨员工/CSRF/无权/等待中取消与注销，再执行 JMeter。它不修改当前服务、真实知识库或已有授权。默认每轮含 chat-read 闭环、检索模拟闭环和 burst；所有输出目录必须唯一。`--security-only` 可只复现安全契约，不是性能结果。

独立身份清单是私有 JSON 数组，每项包含 `user_id`、`session`、`csrf`、`chat_id`，可选 `expected_top_k_sha256` 用于固定问题的合成证据隔离校验。清单不能提交、归档或粘贴进日志。runner 先校验身份和私有聊天，`--users` 必须等于清单员工数。闭环按线程固定员工，开放到达轮询分配，不承诺同一员工的请求不重叠。

```powershell
.\.venv\Scripts\python.exe scripts/performance/jmeter/run.py --identities-file PRIVATE-IDENTITIES.json --queries PRIVATE-QUERIES.txt --users 10 --model burst --stages-file scripts/performance/jmeter/enterprise-burst-v1.json --warmup 0 --drain-seconds 15 --environment-id controlled-enterprise-two-spaces-v1 --output artifacts/performance/UNIQUE-BURST
```

阶段 JSON 仅允许唯一 `name`、有限 `rate`、整数 `seconds`，不能嵌入 JMeter 表达式。清单及生成 Cookie 仅保存在临时配置目录；归档只记录拓扑摘要、源码/阶段/计划指纹和数值明细。独立身份模式的预检与可选预热在 JMeter 启动前完成，JMX 中仅有轻量 `load/clock`，门禁核对其耗时与阶段实际发起数。旧 shared-user arrival 现在会拒绝非零 `--warmup`，避免已知赶发问题。

`summary.enterprise` 给出员工分布、阶段计数、每秒发起/完成/客户端在途、客户端峰值在途和注入结束后的尾部完成时间。Jain 指数只衡量请求分配；它不是服务调度公平性的证明。客户端在途不是服务端队列深度，尾部排空不是 MQ 消费延迟。设施数据不含实际 embedding/Milvus/reranker，不能冒充真实知识库容量；chat-read 的短样本吞吐也不能外推持续容量。

## 启动与固定并发

在项目根目录，先启动已配置好真实知识库/当前来源权限的性能模式：

```powershell
.\scripts\start.ps1 -Performance
```

另一个终端执行（UTF-8 问题文件每行一个实际可命中且当前账号有权读取的英语问题）：

```powershell
.\.venv\Scripts\python.exe scripts/performance/jmeter/run.py --dev-login --queries artifacts/performance-queries.txt --model closed --users 10 --loops 10 --warmup 2 --top-k 5 --environment-id local-kb-v1
```

首次运行自动从 Apache 官方下载固定版本到 ignored `.cache/tools/apache-jmeter-5.6.3`，校验官方 SHA-512；不改系统 PATH、不提交第三方二进制。也可先运行 `python scripts/performance/jmeter/install.py`，或使用 `--jmeter-home` 指向自行校验的同版本安装。这里验证的是 SHA-512，不宣称执行了 PGP 签名验证。

固定并发为 10 个线程各执行 10 次探针，共 100 个正式样本；默认 ramp 为 0，可通过 `--ramp-seconds` 更改。初始化登录、setup 聊天、warmup 和 logout 单独标记，不计入正式探针延迟。setup/warmup 失败仍是硬门禁。模拟答案不进入正式聊天/Memory；每次创建的 setup 聊天仅有用户消息，保留供用户按正常流程清理。

## 固定平均到达率

先在独立的 closed 运行中预热，再以 `--warmup 0` 启动 arrival 进程。2026-10-25 实测发现：本版本 Open Model 的调度时间包含 setUp 耗时，把慢预热放在同一进程的 setUp 会导致逾期请求集中赶发。默认 `--warmup 2` 尚未由 CLI 自动阻止，arrival 必须显式改为 0，并复核 JTL 的实际发起时间；仅凭 `gate_failures=[]` 或请求数除以注入时长不能证明负载有效。现场记录见 [复测补充计划](../../../docs/testing/performance/formal-fast-20261025-arrival-addendum.md)。

```powershell
.\.venv\Scripts\python.exe scripts/performance/jmeter/run.py --dev-login --queries artifacts/performance-queries.txt --model arrival --rate 5 --duration-seconds 120 --drain-seconds 65 --arrival-seed 42 --warmup 0 --environment-id local-kb-v1
```

使用内置 Open Model Thread Group，其在 5.6.3 被标记为 experimental，因而必须固定版本并保留生成计划。schedule 为 `rate(5/sec) random_arrivals(120 sec) rate(5/sec) pause(65 sec)`：目标是固定平均到达率的随机到达，不承诺每秒恰好 5 次。固定非零 seed 保持注入间隔可复现；模拟器每次仍独立随机等待 3～4 秒，其实际等待单独记录。

末尾 pause 允许已发起的请求排空；否则 Open Model 会在 schedule 结束时中断线程。实际负载高时监控 JMeter CPU/堆与系统连接数；当前进程固定 `-Xms256m -Xmx1g`，本机压测与业务服务资源会相互影响。脚本不宣称存在自动分布式注入或可靠的“丢弃迭代”计数。到达率报告给出名义速率、实际 probe 数量及 `starts_per_scheduled_second`；随机性、注入能力与排空都应结合原始时间戳核查。

`completed_rps`/`successful_rps` 分母是首个正式样本开始到最后一个完成的跨度，包含尾部正在处理的请求，不是名义注入率，也不包含 setup、warmup 和尾部纯空闲 pause。不要直接比较不同注入时长下的小样本吞吐。

## 身份和权限

setUp Thread Group 使用真实 Java HTTP session、CSRF 和开发登录，再创建自己拥有的 setup 聊天。测量线程共享这个实际用户、session 和聊天，是单用户基础负载，不冒充独立企业员工数量。浏览器不能指定 user_id 或模拟源权限；每次探针仍经过 Java 归属/执行句柄及 Python TopK/native 权限和版本检查。

开发登录需要服务明确启用 loopback `ALLOW_DEV_LOGIN=true` 和本地非 secure cookies。已有 SSO session 可通过 `--cookies-file` 提供 ignored JSON（JAVAQA_SESSION、csrf-token），不把 cookie 放命令参数或报告。JMX 不会退出调用方提供的已有 session；仅对本次 dev-login 创建的 session 执行 teardown logout。

性能模式禁止真实生成模型调用。这里只访问 `/api/performance/ask`，不支持正式 Chat SSE/答案质量验收。检索依赖和 native 权限仍按实际配置运行；Docker 守护进程运行不等于 Milvus 容器已就绪。

## 报告与门禁

每次写入 `artifacts/performance/jmeter/<UTC-run-id>/`：

- `results.jtl`：JMeter 原始 CSV，包含正式 probe 与明确区分的 setup/warmup/teardown。额外列记录各阶段耗时、request ID、TopK 数量/摘要和业务结果，不保存 query、证据正文、cookie 或请求/响应体。
- `html/index.html`：JMeter 原生 HTML Dashboard，仅包含 label=probe。百分位设置为 P50/P95/P99。
- `summary.json`：正式样本、成功吞吐、错误/空 TopK 比例、各阶段分位数与 gate_failures。JMeter elapsed 是 HTTP sampler 耗时，不包含 Groovy 响应解析，不与旧 Python 脚本的计时口径混用。分位数使用 nearest-rank；JMeter HTML 可能使用自身的聚合算法，正式前后门禁统一以 JSON 为准。
- `manifest.json`：源码摘要（包括未提交代码）、commit/dirty、数据集 SHA-256、问题数、JDK、压测器硬件、负载、模拟器健康配置、测试计划/脚本摘要、环境标识与门禁参数。
- `console.log`、`jmeter.log` 和 Dashboard 日志：运行诊断；常规配置关闭 request/response headers/body 保存。cookie/private properties 与派生问题 CSV 放临时 `.cache/jmeter/`，运行结束移除。

以下情况返回非零退出码：初始化/warmup 失败，无正式探针、固定并发样本数不完整、HTTP/业务失败、空 TopK、阶段字段缺失、JMeter 或 HTML 报告生成失败。不能只看 JMeter 进程退出码或 HTTP 200。

可选绝对门禁：`--max-p95-ms` 和 `--max-overhead-p95-ms`（毫秒）。不预设未经实测的延迟 SLO。非模拟开销先逐请求用 JMeter elapsed 减去实际模拟等待，再计算分位数；不拿两个 P95 相减。

## 优化前后对照

### 内部数值观测

显式 performance 路由新增 `observation.version=1`，JTL 的 `perf_observation_b64` 保存有界、请求隔离的数值轨迹；不保存 query、证据、文档 ID/URL、用户或凭据。包括原生权限批次/单次 HTTP、来源读取、embedding/Milvus/BM25、reranker 分词/锁等待/推理及 Java RPC 前后耗时。普通请求不采集。

使用以下分析入口（参数为实际运行目录）：

```powershell
.\.venv\Scripts\python.exe scripts/performance/jmeter/observations.py --runs artifacts/performance/internal-observation-20261025/closed-c1-resumed artifacts/performance/internal-observation-20261025/closed-c8-resumed --output artifacts/performance/internal-observation-20261025
```

输出 `analysis.json` 及逐请求派生 `observations.jsonl`，保留原始 JTL。父子树分析排除已计入父项的区间，不把并行 HTTP 工作量之和当作墙钟延迟；拒绝丢失 span、非有限计时、循环父节点、业务失败或无法闭合的计数。原生 HTTP 已恢复的失败 attempt 单独保留：attempts = 有状态码的响应 + 失败传输 attempt。只有外层权限边界和业务请求成功，才允许将其作为含重试的成功请求分析。

诊断报告见 [2026-10-25 内部观测](../../../docs/testing/performance/internal-observation-20261025-zh.md)。增加计时及响应体后，不能直接与未埋点旧运行宣称优化收益；相关源码、JMX/Groovy 摘要均需记录。

先固定机器、Java/数据库/索引、native 账号绑定、数据与冷热缓存状态，至少重复三轮采集真实知识库基线。`--environment-id` 标识的是人工核验的整个环境，不是脚本已自动探测了所有服务配置；压测器的机器信息不能代替服务端环境记录。

后续候选版本使用同一参数，并添加：

```text
--baseline artifacts/performance/jmeter/<baseline-run-id>/summary.json --allow-regression-percent 10
```

10% 只是可配置示例，并非已经为项目认可的 SLO。比较要求环境标识明确、旧运行通过门禁，JMeter/JDK/堆、机器、模拟器、负载、数据集及计划摘要匹配；否则拒绝比较。源码允许变化且两边都有摘要。对比端到端与非模拟开销的 P95，超出容忍度使运行失败。初次受控冒烟样本很小，不作为正式优化基线；没有真实知识库基线时不能宣称收益。

## 接入验证

```powershell
mvn -f backend/pom.xml package
python scripts/performance/smoke.py --engine jmeter
python scripts/performance/smoke.py --engine jmeter-arrival
python scripts/performance/smoke.py --engine jmeter --empty-context
```

这些命令启动临时 Java、Python、模拟器及真实 JMeter 进程，只有检索/native read 是明确受控 fixture；本地授权、session/CSRF、HTTP 和模拟等待实际执行。负例验证 HTTP 200 的空 TopK 仍被判失败，且模拟器调用数为 0。可用 `--report-output artifacts/performance/<unique-name>` 保留报告；目录必须不存在。

修改标准 JMX 生成器后运行 `python scripts/performance/jmeter/build_plan.py`，提交生成器、Groovy 与两份 JMX；测试会检查生成计划没有漂移。

官方依据：[下载与校验](https://jmeter.apache.org/download_jmeter.cgi)、[Open Model Thread Group](https://jmeter.apache.org/usermanual/component_reference.html#Open_Model_Thread_Group)、[HTML Dashboard](https://jmeter.apache.org/usermanual/generating-dashboard.html)。

## 当前接入验证记录（2026-10-25）

Java 集成测试 14 项通过；性能接口契约测试 5 项通过；JMeter 结果门禁 6 项与模拟器 7 项测试通过。Fast 固定并发受控联调 4 个探针全部成功，样本跨度 4.287 秒，HTML 报告与 JSON 门禁均生成并通过。这些数量和耗时只说明工具接入与并发等待可用，不是实际知识库性能基线。已验证固定平均到达率与空 TopK 失败路径；原始产物在本机 ignored 的 artifacts/performance/ 下，不承诺其他机器已有这些文件。


2026-10-28：默认关闭的 `PERFORMANCE_PREPARATION_ONLY=true` 只用于显式 loopback 性能配置。保留真实检索/重排和授权，用正式 Fast 提示词及客户端构造函数完成生成请求 JSON 序列化即返回；无生成HTTP或模拟等待，禁用问题缓存。标记 `generation_payload_ready`、`generation_called=false`，返回包体字节数/摘要，不返回内容。仅覆盖首轮文本，无附件/Memory，不代表完整Chat容量。JMeter必须加 `--preparation-only` 核对边界，与旧生成完成成绩分开记录。复现用 real_kb.py 同名开关和当前索引的独立 seed。


2026-10-28 用户指定8路重排：`RERANK_CONCURRENCY`默认8、支持1..8；Java执行预算默认32（准入仍由开关控制），队列16/每用户3/等待15秒。`real_kb.py --rerank-concurrency 8 --java-active 32`不再限制GPU单副本。复现原限制请显式传`--rerank-concurrency 1 --java-active 8`；旧报告保留原配置与成绩。真实GPU8副本兼容性已检查，新的QPS收益尚未测量。见docs/optimizations/RERANK-8WAY-20261028-V1/。


2026-10-28 并发预算修复：工具池默认32工作线程+16等待，与Java32活跃预算配合。性能接口工具容量满返回429/tool_capacity_exhausted；Java仅保留这一已知错误代码，JMeter允许显式过载分类但仍保留失败标志/拒绝率、排除成功吞吐。其他429/503不会被自动豁免。real_kb.py用--tool-workers和--torch-threads显式记录工具和进程算子线程；GPU试验Torch默认8，CPU默认原rerank线程值；旧配置需显式--tool-workers 8 --torch-threads 24。见PIPELINE-CAPACITY-20261028-V1。


PIPELINE-CAPACITY-20261028-V1补充：`QUERY_EMBEDDING_CONCURRENCY=4`只约束问答query编码，工具线程仍32；记录embedding_wait/embedding_compute和tool.queue_wait_us。每个CUDA副本拥有独立计算stream并等待权重加载stream，GPU评分使用原生Tensor输出整批回传CPU，新旧分数和Top5已校验一致。Torch2失败试验已保留，当前GPU筛查显式Torch8、tokenizer内部并行关闭；短时QPS结论见该版本results.md。


GPU-EMBED-QUEUE-20261028-V1：在线问题可用同一BGE模型FP32在cuda:0编码；独立高优先级CUDA stream、有界微批队列32/最大batch16/合批3ms，各请求Future独立返回向量、deadline与取消剔除过期任务，worker不合并权限上下文。队列满为429/embedding_capacity_exhausted，仍计失败/拒绝，不是成功QPS。显式参数--embedding-device cuda:0 --embedding-batching on，CPU回退用cpu/off。8个并行预热请求是新协议。当前本地组件env已选择经过验证的CUDA Python，scripts/dev.py通过AGENT_PYTHON_EXECUTABLE运行Agent并校验实际CUDA内核；示例保持可移植默认值。该轮性能结果见版本results.md，向量数值校验不是答案质量或容量验收。
