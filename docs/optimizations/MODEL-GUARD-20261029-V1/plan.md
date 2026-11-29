# 模型调用限流、配额、隔离与 Redis 持久化实施计划

日期：2026-10-29。状态：**PLANNED / UNIMPLEMENTED / UNVERIFIED**。

本轮按“先规划”交付设计。Redis 持久化按用户追加要求纳入同一实施版本；本轮没有修改运行代码、启动服务、调用真实生成模型、编译或压测。实施与验证另增证据 ID，不将本文视为已完成功能。

## 1. 目标、范围与完成条件

解决模型变慢、请求突增、供应商配额耗尽时，等待任务、线程、连接和重试持续累积的问题。目标是资源有上限、拒绝可解释、超时能清理、故障后能恢复。限流不承诺提高模型推理速度。

固定单机、单 Java API。保留 Java 业务权威与一次完整 Python 计算 RPC；Python 保留提示词、检索、模型算法和流解析。保持身份/session/CSRF、site+space 过滤、Java 权限缓存失效机制、附件检查及最终发布授权。企业片段允许旧版本，不恢复正文 freshness 扫描。保留独立问题/Top5 缓存，不恢复数值重排缓存。

完成必须同时包含：多级滑动窗口；逐次实际模型调用 RPM/Token 预扣和结算；有界执行与连接隔离；deadline/取消；Resilience4j 熔断及可识别降级；Redis 持久化、备份、故障恢复；正式 JMeter 新基线及安全/正确性证据。RocketMQ、多实例和流式容量测试不在本版。

## 2. 当前源码核对与待补缺口

以下是静态阅读事实，不是本轮运行验证。

| 位置 | 当前行为 | 本版需补充 |
| --- | --- | --- |
| `backend/.../ModelAdmission.java` | 本机锁/Condition、FIFO、active32/queue16/每用户3/wait15s；每用户包含执行与等位；普通配置默认 disabled | 保留并显式开启实验配置；增加请求速率与供应商配额层 |
| `backend/.../AnswerOrchestrator.java` | 一次 lease 包住完整 Python RPC；deadline180s | 可取消句柄与资源释放证据，保留一个总 deadline |
| `backend/.../PythonClient.java` | 同步 JDK HTTP、connect5s；流截止关闭 InputStream | 独立执行/连接预算、定时任务撤销、取消后的实际排空验证 |
| `agent/agent/llm/llm_client.py` | Python 发出生成 HTTP，存在重试、候选模型与流/非流路径；另有 `_request_json` | 每次尝试均经过同一 Java 配额与故障边界，不能只给整次问答扣一次 |
| `agent/agent/llm/transport.py` | 模型前权限检查；性能模式禁止真实模型 | 保留检查，将模型出站改接内部网关，传递受信 execution 上下文 |
| `backend/pom.xml`、`application.yml` | Boot3.5.16、Java21、虚拟线程、Redis starter；尚无 Resilience4j 依赖 | 实施前核对并锁定兼容版本；显式执行器，不依赖 commonPool |
| `deploy/compose/redis.yml` | 缓存 Redis：64MB、allkeys-lru、无 AOF/RDB、无持久化卷 | 不能当配额账本；新增独立持久化实例与恢复流程 |

历史 EMBED-PARALLEL 的 16QPS/30s 是生成包体准备链路短测，不能当本版完整 3–4s 模拟生成、Token 配额或故障恢复容量。当前工作区已有大量未提交改动；实施前必须记录实际源码快照，不能只记 HEAD。

## 3. 责任边界与推荐链路

新增 Java 内部模型出站网关，是本计划的架构变更建议，尚未实现。它只代理已配置供应商的模型 HTTP，不拆 Fast prepare/answer，不把提示词算法搬回 Java。

```text
用户 -> 身份/CSRF -> Java 请求滑窗 -> 现有 ModelAdmission(32/16/3)
     -> 一次 Python 完整计算 RPC（检索、提示词、Thinking 等）
        -> 每次实际模型尝试 -> Java 内部 ModelGateway
           -> execution 校验 -> breaker 快速检查 -> 非阻塞资源许可
           -> Java Token/RPM 原子预扣 -> dispatch -> 独立供应商 HTTP
           -> usage/失败分类 -> 幂等结算 -> Python 继续计算
     -> Java 最终权限检查与发布
```

内部网关只接受专用内部凭证、actor/chat/execution 绑定、受限请求体与允许的 model alias；上游 URL/凭证/额度组由 Java 配置决定。禁止透传任意 URL、重定向和用户传入的 Authorization；模型密钥只留 Java。覆盖 chat、stream、候选模型、重试、视觉/结构化输出及 Memory 压缩等实际模型路径；不受 execution 绑定的设置连通性检查应有单独受限操作上下文，不能借普通网关绕过权限。

网关**不能再次获取整次问答 ModelAdmission**。外层等待 Python、Python 回调 Java 的依赖关系要求：模型出站、内部授权/取消、解析、普通浏览各自隔离；不得共享被外层等待耗尽的同一固定线程池。Python 的请求 ContextVars 通过显式上下文复制传播，Java task 使用不可变上下文并在 finally 清理。

若实施阶段不引入网关，替代方案必须证明每个 Python 实际出站尝试都有 Java 预扣/结算，以及等价的底层连接取消；仅在 `AnswerOrchestrator` 包注解不满足要求。

## 4. 多级限流与配额口径

### 4.1 先分清三个预算

| 预算 | 计数对象 | 初版策略 |
| --- | --- | --- |
| 接口滑动窗口 | 认证后的问答提交次数 | 全局、员工、接口；短窗1s+长窗60s；命中后429 |
| 并发/队列 | 当前实际占用资源的任务 | 保留32执行、16等位、每用户3；供应商侧再有非等待许可 |
| 模型 RPM/Token | 每个实际 HTTP attempt | account/quota-group + model + actor；RPM60s与加权Token预算同一次Lua裁决 |

department 只在存在稳定配置且确有业务配额需求时启用，不从问题、浏览器头或任意来源 space 推断。多文档空间问题不据此决定计费部门。多级限流约束上限，不自动保证公平份额；保留现有每用户并发限制，另用热点员工场景检验其他员工是否饥饿。

供应商若多模型共享同一账号额度，必须先映射到同一个 quota-group。API key 轮换不能自动得到新额度。账号/模型真实配额未知时不填虚构生产值；正式开启前必须显式配置，并记录生效配置版本。实验可用小额度制造确定性拒绝。所有值由后端管理。

### 4.2 请求滑窗 Lua

ZSet score=Redis 服务端毫秒时间，member=服务器生成的唯一 request ID；不能只用时间戳作 member。窗口定义 `(now-window, now]`，清理 `<=now-window`，同一毫秒多请求保持独立。

每次脚本先校验参数/键类型，再清理本次各维度过期项，再检查全部额度；全部通过才向全部窗口写入。上层失败不能先扣用户、再扣全局而产生半成功。接口层已受理后即计入请求频率，不因后续模型失败返还；模型配额是独立口径。

返回 allow/拒绝维度/下一次可评估时间/配置版本。Retry-After 向上取整，不承诺该时间一定获准；时间回拨或账本不一致进入保护状态。认证前的连接攻击由服务器入口限制处理，不能给匿名请求创建无限用户键。

### 4.3 Token 是权重，不是 ZCARD

预扣 `R = 经模型适配器计算的输入预算 + 最大输出预算 + 明确的协议余量`。输入包括 system/history/tools/图片等，输出上限由 Java 校验并原样约束发送参数。各供应商的 reasoning、图像、缓存 Token 和输出参数含义逐一映射。

Python 最终提示词生成后，Java 网关以实际出站 payload 计算或校验预算。初版只开放有可靠 tokenizer/上界算法的 model alias；简单字符数除以4只能作观测估算，不能宣称硬额度保证。未知模型/未知多模态成本禁止按0扣费。准确计数模块是计算工具，额度裁决仍由 Java 持有。

RPM 每 attempt 扣1；Token 按权重扣 R。一次用户问答可能有多个 Thinking 步骤、Memory 模型调用、重试或切换模型，各次单独扣。返回 usage 只作为受信供应商响应的数据，不能由客户端提交。

### 4.4 原子账本与时间模型

Key 前缀拟为 `javaqa:modelquota:v1:{local-ledger}:...`，参数化 namespace；用户 ID 使用稳定摘要，键中不放密钥或正文。仅单机 Redis；统一 hash tag 只是避免日后跨槽脚本误用，不表示实现集群。

| 数据 | 结构与用途 |
| --- | --- |
| RPM dispatched | ZSet，记录已提交出站的 attempt 与 dispatch 时间，保留60s |
| pending | Hash + 截止索引，记录准备/发送中预留；准备中的RPM也占用1 |
| Token settled | ZSet按结算时间索引 + Hash权重 + running total；结算后完整保留60s |
| reservation | attempt ID、payload digest、actor/execution、quota-group、R、状态、时间、配置版本 |
| dedup tombstone | 终态与摘要，保留超过最大重试/迟到结算周期；不能只删reservation |

明确本地保守口径：`RPM负载=60s内已dispatch数+未dispatch预留数`；`Token负载=60s内已结算usage+所有未决预留R+未决UNKNOWN占额`。Token 在完成后才进入60s消耗窗，比供应商按开始时间计数更保守；不冒称精确复刻供应商算法。存在分钟子窗口/不同TPM规则时还需更严供应商适配与余量。

`reserve.lua` 同时检查所有模型维度的RPM与Token，通过才写预留。`dispatch.lua` 在真正准备发送前复核execution/短预留期限，并把准备中的RPM移入dispatch ZSet；预留计数迁移而不二次扣费。脚本失败/响应不明时以同attempt ID查状态，不能另开attempt盲发。应用和Redis时钟区别记录。

`settle.lua`、`cancel-before-dispatch.lua`、`mark-unknown.lua` 通过状态比较完成全部维度幂等更新。已进入发送阶段发生的网络错误不能证明零消耗：不返还RPM，Token保留R。usage大于预估时记真实超额/债务、告警并阻止继续支出；事后补扣不等于曾满足硬上限。

每次到期只按有界批次清理并同步权重，不能直接 `ZREMRANGEBYSCORE` 后遗失Token权重。清理超过单次预算时返回维护忙/稍后重试，或由专用有界维护任务继续；禁止全量扫描/无限循环阻塞Redis。计数可离线对账，不在每次请求求整个ZSet总和。

Lua保证不被其他命令穿插，但运行时错误没有自动业务回滚。预检类型/参数、预分配容量余量、处理OOM与脚本错误后的部分写入；检测不一致即停发并对账，不能“报错后当未扣”。Redis脚本原子性及阻塞特性见[官方说明](https://redis.io/docs/latest/develop/programmability/eval-intro/)。

## 5. 预扣、结算、取消与重试状态机

```text
NEW -> RESERVED -> DISPATCHED -> SETTLED
                \-> CANCELLED_BEFORE_SEND
                         DISPATCHED -> UNKNOWN -> RECONCILED
```

| 场景 | RPM | Token | 资源处理 |
| --- | --- | --- | --- |
| 未发送即被资源/熔断拒绝 | 不扣；已预留则幂等撤回 | 幂等全返 | 释放本地许可 |
| 成功且usage可信 | 保留已dispatch计数 | R转实际usage，差额释放 | 实际HTTP结束后释放 |
| 已发送但超时、断连、无usage、异常终止 | 保留 | UNKNOWN保留R，后续对账 | 主动关闭HTTP；真实结束前占用许可 |
| 重复reserve或settle | 同ID同payload返回已有状态 | 不重复扣/退 | 不重复出站 |
| 同ID不同payload或身份 | 拒绝409 | 不修改 | 安全事件 |
| 迟到usage/取消与成功竞争 | 状态比较决定唯一结算 | 不重复返还、不产生负数 | 不恢复已取消答案发布 |

reservation的TTL用于保留记录，不是“超时全返”。未决预留不因60s滑窗自然到期而消失。UNKNOWN在有可信上游最大执行期限时，至少保留至该期限再加窗口；没有可信终止边界时保守阻止相应支出直到对账，不能仅凭本地Future结束推断供应商停止计费。

重试策略单一归口：Java网关不自动Retry，Python现有重试保留但需改为受deadline、每execution尝试数与错误分类约束。初版建议最多2次实际发送；无剩余预算/本地429/配额拒绝/熔断/已开始答案输出均不得自动重试。允许的瞬态重试用带抖动退避并计入总deadline；HTTP库自身隐藏重试关闭。候选模型切换同样是新attempt，不能绕过共享账号预算。

## 6. 线程池、并发与连接隔离

保留外层队列16作为唯一问答等待队列。供应商出站采用专用有界执行器，初始最大32 worker、`SynchronousQueue`（零待执行队列）、拒绝立即返回；Resilience4j SemaphoreBulkhead `maxConcurrentCalls=32/maxWaitDuration=0` 作为明确依赖许可。各model分额总和不超全局32。此为待评测初值，不宣称32为最优。

不使用 commonPool、无界任务队列、CallerRunsPolicy，也不在ThreadPoolBulkhead再加一层等待。虚拟线程减少线程成本，但不等于连接/配额无限。Resilience4j的两类Bulkhead适用区别见[官方文档](https://resilience4j.readme.io/docs/bulkhead)。

Java->Python与Java->供应商使用独立客户端和许可域；供应商选用可显式限制连接总数/每route连接/租借等待的连接管理器，初始总连接预算32；最终依赖版本和API在实施阶段核验。HTTP/2请求流并发、socket数、空闲连接分别计量，不能把并发permit冒称socket上限。

内部授权、quota结算与取消走独立的小型控制通道，不等待供应商32个worker；任务数量及body大小同样有界。供应商响应读取与向Python写出都受deadline和缓冲上限约束，防止慢消费者拖住worker。worker真实退出、响应体关闭后，finally才释放许可；用户端Future已超时只触发取消，不能提前释放仍占用的资源。

## 7. deadline、慢调用与熔断降级

只有一个execution总deadline，已有180s作为兼容上限。本版新增 `min(总剩余时间, 阶段上限)`：连接、连接租借、首响应、读取空闲、整个attempt分别配置。Fast首轮实验建议总attempt15s、connect2s、读取空闲5s、慢阈值6s；3–4s健康模拟不应被判慢。Thinking单独配置，不套Fast时限；所有值是实验起点。

TimeLimiter控制调用方等待，必须同时持有可取消HTTP句柄、关闭response/stream、传递Python取消及deadline、撤销到期定时任务，观测cancel_requested到transport_closed/worker_exited的间隔。单纯 `CompletableFuture.cancel(true)` 不保证停止计算，见[JDK21文档](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletableFuture.html)。TimeLimiter的取消配置见[官方说明](https://resilience4j.readme.io/docs/timeout)。

CircuitBreaker按供应商quota-group/model建立低基数实例，不按员工建立。建议实验配置：最近50次、最少20次、失败率50%、慢调用率50%、慢阈值6s、open30s、half-open最多2探针；低流量恢复和探针超时另设上限。

慢调用统计是**完成或超时后**影响后续放行，不会到6s自动切断；硬切断由attempt时限和HTTP取消负责。CircuitBreaker本身不限制并发，见[官方说明](https://resilience4j.readme.io/docs/circuitbreaker)。half-open实际发送前才获取探针许可；随后如配额拒绝必须释放未用许可，不记录成成功/失败。

| 事件 | 对外语义 | 熔断归类 |
| --- | --- | --- |
| 接口/员工/RPM/Token额度或本机队列满 | 429 + 稳定code + 可用时Retry-After | 本地拒绝不计供应商失败 |
| Redis不可用/恢复保护/持久化异常 | 503 quota_unavailable或quota_recovering | 独立quota依赖，不污染模型breaker |
| breaker open | 503 model_circuit_open | 拒绝，不触发真实模型调用 |
| 供应商网络错误/5xx/attempt超时 | 503或504，稳定内部code | 真实依赖失败；只记一次 |
| 供应商429 | 429 provider_rate_limited，受限透传Retry-After | 独立冷却/限额信号；V1不当普通5xx计数 |
| 身份过期/撤权/用户取消/参数错误 | 保留401/403/409/422 | 忽略，不计成功也不计依赖失败 |

Chat已建立响应流后以现有结构化错误帧报告，不能声称此时HTTP状态可改成429。JMeter JSON性能路由真实返回429/503并保持失败，独立统计拒绝，goodput只算完整成功。只做受控流正确性回归，不新增流式容量评测。

降级初版为清楚提示稍后重试、保留正常历史浏览/Reader；问题缓存命中仍要Java当前授权，Top5缓存不能当生成答案。备用模型切换需显式名单、相同权限和自己的额度，默认关闭；不能静默返回无依据答案或把失败当200成功，不能持久化模拟答案。

## 8. Redis 持久化：同版必做

### 8.1 部署与数据隔离

在同一机器新增配额Redis进程/Compose服务，独立project名、端口（候选16380，先检查占用）、命名卷和凭证。现有16379问题缓存仍独立；仅换Redis逻辑DB无法隔离淘汰策略。拟增 `deploy/compose/model-quota-redis.yml` 和配置示例，Java用独立 `MODEL_QUOTA_REDIS_*`；通用缓存仍用 `REDIS_HOST/REDIS_PORT`。

配额Redis初始评测配置：`appendonly yes`、`appendfsync everysec`、`aof-use-rdb-preamble yes`、RDB `save 900 1`/`300 10`/`60 10000`、`maxmemory-policy noeviction`、`stop-writes-on-bgsave-error yes`。数据目录挂到本项目独立命名卷。持久化策略与内存预算需真实磁盘/重写测量，不直接照搬64MB；为fork/COW、AOF缓冲和磁盘空间预留余量。

Java健康检查不仅PING，还检查加载状态、AOF写入/重写状态、RDB状态、磁盘余量和账本一致性。noeviction内存满时停止新预扣并告警；不能自动删键续命。脚本对OOM/落盘错误的不确定状态按保护处理。

### 8.2 耐久性、重启保护与恢复

AOF everysec不是零丢失承诺，可能损失最近约一秒写入；Lua原子性也不等于磁盘已落盘。RDB负责额外快照与恢复选项；AOF为主恢复路径。Redis持久化取舍见[官方文档](https://redis.io/docs/latest/operate/oss_and_stack/management/persistence/)。

本版必须检测Redis run_id变化、Java冷启动、未知账本epoch、恢复旧备份及掉盘等情形，先关闭新模型dispatch。两条恢复路线：

1. 受控干净停机：先停发、排空或标UNKNOWN、确认落盘和备份后再停；启动仍核对账本与残留attempt，不默认清零。
2. 崩溃/不可信恢复：UNKNOWN一律保守。至少覆盖最大可信上游执行期限+60s窗口的保护期；若以180s为经过验证的上游上限，候选保护期240s。180s本地deadline不自动等于远端执行上限；无可信远端界限则保持关闭直到对账/人工确认。不能把空Redis当新额度直接开放。

V1只定义滚动RPM/Token，不宣称日/月费用账本耐久性。若之后要求严格零丢失财务额度，需另评估fsync always、受支持版本的持久化确认或持久数据库账本，并重新测量延迟。everysec+恢复保护不能写成严格持久事务。

### 8.3 备份、恢复演练与验收

交付本地备份/恢复脚本和runbook，不擅自创建定时自动化。备份含固定配置摘要、版本、SHA-256、时间、epoch和恢复步骤；不含密钥/源正文。备份文件含员工配额元数据，保持本机私有、ignored；同机卷不等于异地备份。

优先备份已完成RDB快照。若备份多段AOF，必须取得同一一致性时点的manifest及其所有引用文件，采用停发排空后的安全流程，不能只复制一个旧appendonly.aof或在rewrite时任意拷贝目录。损坏修复先保留副本，验证工具只针对副本；不自动截断唯一证据。

在全新项目卷/端口恢复验证：正常重启、kill -9等价崩溃、AOF rewrite期间中断、模拟磁盘满/写失败、内存满、损坏/截断、旧备份恢复。不得删旧卷或操作原Q&A检出。检查恢复前后reservation/终态幂等、保护期、无重复退款/盲目重发及故障期间历史浏览可用。

## 9. 实施顺序与代码落点

| 阶段 | 交付 | 进入下一阶段的门槛 |
| --- | --- | --- |
| P0 基线/契约 | 当前源码与配置指纹；quota语义、错误码、attempt与usage协议；零真实生成开关 | 当前同负载基线归档，全部预算可见 |
| P1 持久化底座 | 独立Redis配置/卷、noeviction、备份恢复脚本、恢复保护 | 独立卷恢复及写失败测试通过；不影响旧缓存 |
| P2 原子限流账本 | `ModelRateLimitService`、`ModelQuotaService`、Lua、reservation状态机 | 多维原子性、重复/迟到结算、UNKNOWN与重启不变量通过 |
| P3 逐次出站边界 | 内部`ModelGatewayController/Client`；Python统一transport接入 | 所有实际模型attempt覆盖，无直连/隐藏重试/权限旁路 |
| P4 资源与韧性 | 受限执行器/连接/取消注册；Resilience4j bulkhead/timeLimiter/breaker | 黑洞、慢读、慢消费者、嵌套RPC满载无死锁，资源有界 |
| P5 回归与JMeter | 正式3–4s模拟生成+故障矩阵、A/B、恢复演练、结果/学习更新 | 全部门槛及证据齐全，失败保留 |

按现有组件职责细化类名，不为设计强行新增层级。Resilience4j通过程序式组合明确执行顺序，避免多个AOP注解默认顺序带来漏扣、双扣或错误计数。拓展JMeter错误分类/manifest时必须保留JTL原始失败，不可把新429全部白名单成通过。

## 10. 新基线、实验与验收标准

### 10.1 协议冻结

正式入口 `scripts/performance/jmeter/run.py`，独立开发/性能数据库，真实既有文档/索引/embedding/reranker、正常显式员工授权、独立session/CSRF/chat。Fast；rerank8/Java32/queue16/per-user3/wait15s、embedding4、工具32+16及实际Torch值全部显式记录，不顺手调模型预算。

独立loopback 3–4s模拟生成作为健康模型，**关闭preparation-only**，真实生成HTTP和外部评分API保持禁用；网关性能模式只允许签名的loopback模拟provider。为新边界扩展受控usage/RPM、超时和5xx协议，不借机开启真实模型。正常负载仍保留真实检索；故障注入只替换模型响应。配额Redis必须启用，问题内容缓存默认关闭，单列开缓存实验。

基线A记录现有资源/超时行为；持久化与网关都接入但新策略只观测的B记录引入成本；完整保护C与B配对比较，A到C只作为整套变化。顺序与种子记录，至少3轮交错A/B或B/C，不能平均三轮P95。所有性能进程隔离，不热改正常服务。

### 10.2 工作负载与故障矩阵

| 场景 | 建议运行 | 重点 |
| --- | --- | --- |
| 正常多员工 | 30/100独立员工；从2RPS、4RPS起，稳定10min，最高通过档再30min | goodput、P95/P99、线程/连接/内存稳定 |
| 开放到达突发 | 基线60s -> 3倍30s -> 基线180s | 有界拒绝、无长尾堆积、恢复 |
| 热点员工 | 一个员工占50%到达，其余均匀 | 每用户限制、其他员工成功率/等待分布 |
| 小RPM/Token预算 | 精确可计算的本地额度与usage序列 | 滚动边界、多级拒绝、无负值/双退、共享账号 |
| 慢/失败模型 | 10–30s延迟、无首字节、间歇慢读、5xx、429、无usage、连接重置 | 硬截止、熔断/冷却、UNKNOWN、重试受控 |
| Redis故障 | 断连、重启、旧备份、OOM、落盘失败、rewrite与负载重叠 | 停发、持久恢复、保护期、控制通道可用 |

负载2/4RPS是探测起点，不是承诺可达容量。3.5s平均模拟生成与32执行位的简化计算为 `32/3.5≈9.1次/s`，尚未扣检索和其他阶段，只能解释并发占用，不能替代实测或套历史16QPS。

### 10.3 预先冻结的门槛

- 正确性硬门槛：固定时间与额度下无超售；全部维度all-or-none；计数非负；每attempt最多一次dispatch与一次终态结算；重复请求、取消竞态、迟到usage与重启不双退。UNKNOWN不自动当零消费。
- 安全硬门槛：身份/CSRF/space/附件/撤权/最终发布均不退化；内部伪造actor、execution、model、URL、usage不能获准；真实生成/外部评分计数0；模拟答案持久化0。
- 资源硬门槛：outer active<=32/queue<=16/per-user<=3；供应商实际worker<=32、待执行queue=0、连接/响应缓冲不超声明预算；超时后仍活着的任务继续计入，不能只看用户Future数。
- 健康负载：成功率>=99.5%、未知错误0、成功请求P95<=8s/P99<=15s、准入等待P95<=2s；相同负载保护增量P95<=10%且goodput下降<=5%。这是拟验收目标，基线若不满足必须先说明原因、另增修订版，不事后改门槛掩盖失败。
- 过载与故障：拒绝保留失败；全部请求都有完成/拒绝/超时终态；不要求故障场景成功率99.5%。Redis断连后停止新dispatch；模型open期间实际发送数0，half-open<=2。恢复健康后一个open周期+一次探针时限内恢复，健康队列30s内排空；Redis恢复另受明确保护期约束。
- 清理：受控黑洞的取消到本地transport关闭/worker退出目标<=2s；若客户端不能达到，禁止“已切断资源”结论，保持许可占用并修复。30min稳定实验后资源回到预热后稳态区间，无持续增长趋势。
- 持久化：正常重启/独立卷恢复验证成功，故障后不因缺键或旧数据立即重置额度；AOF/RDB错误明确拒绝与告警，备份SHA与恢复内容一致。崩溃不宣称零丢失，记录实际丢失窗口和恢复阻断行为。

定向回归使用英文用例；实际实现后从 `backend/` 运行 `mvn test`，从 `agent/` 运行 `python -m pytest`。如改前端错误显示，再从 `frontend/` 执行规定的test/vue-tsc/build。本轮纯文档不运行这些命令。

## 11. 观测、回滚与证据

每attempt记录execution摘要、attempt ID、model alias、quota-group、配置版本、预算/usage、reserve/dispatch/settle状态、重试原因、各阶段耗时；不记录prompt、密钥或源正文。指标维度保持低基数；员工公平性在私有报告中聚合，不把actor作为无限metrics标签。

同时记录请求全量与成功延迟、拒绝率/goodput；outer队列、provider实际active、连接租借/HTTP耗时、超时后存活数、cancel延迟、breaker状态、UNKNOWN占额、Redis脚本耗时/内存/AOF重写/fsync延迟/磁盘余量。嵌套span不相加，各轮P95不平均。

新增后端feature flags：接口限流、配额、gateway、resilience分别可观测/开启，但生产配额启用后Redis故障不能自动fail-open。回滚先停新模型请求、取消排空、保留UNKNOWN和备份，再按Java/Python内部契约成对回退；不删除持久化卷/配额键、不FLUSHDB、不清历史归档。旧缓存功能独立。

每阶段执行前新建唯一输出目录；源码/配置/模型/数据/工作负载指纹和命令、失败/负例/重试全部归档。按 `scripts/performance/evaluation_history.py` 新ID登记至 `docs/testing/performance/history/`，索引 `HISTORY.md`，不可覆盖ZIP保存在 `artifacts/performance/archives/`。本次仅登记planning-only、0请求；未来实施回归、持久恢复和每轮压测另登记。配额Redis运行卷、AOF/RDB、凭证、源导出、权重不得提交。

## 12. 开始实施前须明确的配置

真实provider/account/model映射、供应商RPM/TPM与Token计费规则、可支持tokenizer/多模态上界、Fast与Thinking时限、磁盘/内存预算和备份保存位置。这些未提供时可先完成本地受控模型闭环；不能用猜测值开启真实模型收费通路。本轮不需用户补齐即可完成规划。
