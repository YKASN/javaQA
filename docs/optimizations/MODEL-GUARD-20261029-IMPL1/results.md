# 模型保护与 Redis 持久化：实施结果

日期：2026-10-29。前置设计：[V1计划](../MODEL-GUARD-20261029-V1/plan.md)。实施步骤、讲解和操作分别见[plan.md](plan.md)、[learning.md](learning.md)、[runbook.md](runbook.md)。

## 1. 结论

已实现多级滑动窗口、逐次模型调用RPM/Token预扣与幂等结算、有界线程/连接隔离、底层HTTP取消、Resilience4j超时/熔断/半开恢复，以及独立Redis的持久化、备份、新卷恢复和UNKNOWN对账。普通服务配置默认关闭，没有热切换、合并或推送。

**功能实现与定向回归已有通过证据；整体性能和长期稳定性没有验收通过。** 原设计的8秒P95和保护开销目标没有全部满足；已有端到端短测使用隔离H2，不代表最新MySQL部署容量。不能把这些结果写成吞吐提升或高并发容量已验收。

最新持久化职责仍由Java/MyBatis/MySQL及Java Milvus承担。Python仅使用受认证Java RPC；本轮没有恢复Python SQL/Redis/Milvus持久化驱动、正文JSON或BM25 pickle在线存储。隔离测试的H2只作为夹具与历史实验环境。

## 2. 实际改动

| 位置 | 已实现行为 |
| --- | --- |
| `ModelIngressFilter`、`rate.lua` | 认证/CSRF之后的全局、员工和接口ZSet滑窗；Redis时间和唯一member |
| `ModelQuotaLedger`、`quota.lua` | 共享账号、模型、员工各级RPM/加权Token，一次Lua检查后预扣；attempt摘要绑定、发送次数上限、幂等终态与可信迟到usage |
| `ModelGateway` | 固定供应商目标/模型名单；专用最多32线程、SynchronousQueue零队列、Bulkhead和独立32连接池；原有外层32/16/每用户3预算保留 |
| `ExecutionRegistry`、`PythonClient` | 总deadline与提交后取消事件；关闭实际HTTP响应流；可撤销deadline定时任务；保护开启时Python流读取使用独立平台线程池32/零队列 |
| Resilience4j | TimeLimiter停止等待并取消底层HTTP；CircuitBreaker按模型/模式区分失败和慢调用，半开最多2探针；供应商429走共享短期冷却 |
| Python `transport.py` | 每个真实attempt经过Java；Java强制网关标志不能被本地开关关闭；独立session、禁环境代理、不回退直连、不泄露provider key |
| 配额Redis Compose与恢复脚本 | 独立loopback实例/密码/卷，AOF everysec+RDB、noeviction；健康检查、epoch及冷启动恢复保护；完整多段AOF备份和全新卷恢复 |
| 受保护对账入口 | 双内部凭证、原始attempt/fingerprint和可信账单usage；重复结算不双退，UNKNOWN不自动过期退款 |

输入预算仅支持明确声明适配的文本byte-BPE模型，按完整UTF-8负载、协议余量和最大输出保守预扣。图片/未知原生端点拒绝。响应缓冲最多2MiB；JSON/SSE格式可用，供应商首token不实时透传。受控SSE测试是正确性回归，没有增加流式容量测试。

取消Future本身不能释放资源。本实现关闭底层HTTP，worker在finally释放许可；取消时不打断Redis终态处理。已标记dispatch但未能确定远端消费的请求保留UNKNOWN。故障降级给出稳定429/503/504或流错误码，不编造备用答案。

## 3. 源码与回归证据

工作区同时发生其他功能迁移，不能只用HEAD判断版本。证据根目录为 `artifacts/performance/MODEL-GUARD-20261029-IMPL1/`。多次构建使用独立输出目录；冻结runtime不含凭证、数据库、语料正文、模型或Git配置。

- frozen4：源码SHA-256 `13d6f0654fa06ae05dfac25a51909f9a846432e9de7d0c58da011c2b7924fac2`，112项Java测试中101通过、11跳过；包含26项模型保护测试。对应下节端到端开关实验，不能挪作后续源码的性能分数。
- 后续定向回归 `guard-final-diagnosis1.log`：27项模型保护和3项Python RPC取消测试全部通过，包含熔断OPEN→HALF_OPEN→CLOSED恢复。真实Python子进程通过受保护Java HTTP完成JSON与SSE，模拟assistant消息持久化计数为0。
- Python `agent-final3.log`：从`agent/`执行`python -m pytest`，472通过、1跳过。属于受控提供者的自动化回归，没有真实答案评分。冻结runtime不复制Python tests；误在冻结目录运行pytest的“no tests ran”日志也保留，不能计作通过。
- `performance-tools2.log`：22项性能工具/模拟器回归通过。
- `persistence-drill2/result.json`：独立真实Redis演练7步通过，包括配置、正常重启、强杀/重写、OOM拒绝且不淘汰、RDB写失败停止写入、一致备份、全新卷恢复。保留私有卷和备份，实际数据不进证据ZIP。

最终frozen8：源码SHA-256 `65b352e7666fd279f80b53836d15bfc1fdbdf5024991c66019f274351ebcb626`，显式开启Redis测试并指定Python解释器。`frozen-backend-final8.log` 共201项，116通过、85条件跳过，0失败/错误；27项模型保护与3项RPC取消均实际执行。跳过的是其他模块的外部MySQL/Redis/RocketMQ及可选集成项，不能计为这些组件的本轮验收。`frozen-package-final8.log` 单独打包；源码归档、测试清单与JAR摘要另存 `final-current-validation.json`。下述历史失败不因最终重跑通过而删除。

模型保护测试使用真实隔离Redis与HTTP socket，验证24路原子预扣、全部维度不半扣、重复/迟到结算、UNKNOWN与TTL、epoch丢失、实际40调用者受32worker限制、无第二等待队列、硬超时退出、会话取消、配额/权限拒绝不污染熔断、429冷却和半开恢复。它们证明指定夹具的不变量，不证明真实供应商取消后一定停止收费。

## 4. 冻结端到端短测

正式负载由`real_kb.py`调用版本化`jmeter/run.py`执行。30名独立员工/session/CSRF/chat，Fast；真实85文档/771chunks，3–4秒独立生成模拟器。rerank8/FP16/batch20，embedding4/FP32/batch4/wait1ms/queue32，Java32/queue16/per-user3/wait15s，tool32+16，Torch intra-op1、rerank线程预算24；问题缓存关闭。模型输出不是可信证据，测试Chat的模拟assistant持久化为0。

本组是frozen4的一次顺序ON/OFF实验，每档120秒，隔离Java H2。不是当前MySQL容量基线，也没有达到设计的三轮交错、10分钟稳定与30分钟确认条件。

| 配额保护 | 到达率 | 成功/请求 | 成功P95 | P99 | JMeter既有15s门槛 |
| --- | --- | --- | --- | --- | --- |
| ON | 0.25 RPS | 30/30 | 6.484s | 6.557s | 通过 |
| ON | 0.5 RPS | 60/60 | 8.108s | 8.747s | 通过 |
| OFF | 0.25 RPS | 30/30 | 5.051s | 5.275s | 通过 |
| OFF | 0.5 RPS | 60/60 | 5.923s | 6.595s | 通过 |

**本版预设门槛仍是P95≤8s。ON的0.5 RPS不通过该门槛；观察到的开关差异也不满足P95增量≤10%的目标。** 不使用工具原有15s门槛把它改判通过。

每次仅一轮、顺序执行，不能从差值确定保护层导致多少开销。0.5 RPS下，ON/OFF平均Python compute分别2372.35/1372.43ms；生成往返减模拟器时长分别15.80/4.35ms。可观察到检索计算时长差异，但没有充分证据量化归因。嵌套span不相加，P95不跨轮平均。

ON两档及预热结束累计98次预扣、98次结算，UNKNOWN0、ledger_uncertain=false，供应商worker峰值8；最终active/queued/连接leased/pending均0。说明这两档结束时已排空，不等于高并发或长稳资源验收。后续取消/流读取隔离和熔断恢复修正没有复用这组分数；最新MySQL方向生效后，没有继续新建H2容量实验。

另有共享工作区2 RPS诊断：ON120请求中71成功、30已知429、19依赖失败，且检测到源码漂移，容量证据无效；OFF120请求中62成功、28已知429、30依赖失败，未达到健康门槛。这些日志完整保留且不计入选定容量结果。没有使用旧生成包体准备链路16QPS作为本版成绩。

## 5. 失败、修正与未解决项

| 过程 | 记录与处理 |
| --- | --- |
| 修改前回归 | 原有附件BLOB、外键清理和持久化迁移测试失败；保留起点日志，后续组件修正后重跑，不算本轮限流效果 |
| 首次编译/打包 | Maven共享仓库锁、运行JAR占用导致失败；后续使用独立构建目录与冻结源码 |
| Redis夹具重启 | 未等待服务就绪导致级联失败；改为固定映射端口并等待PING |
| 跨语言夹具 | 初次chat revision不符；改用Java权威revision。冻结目录没有venv时显式提供`JAVAQA_TEST_PYTHON` |
| 硬超时测试 | 先被idle超时触发；提高夹具idle以独立验证硬截止，普通默认不放宽 |
| Future取消竞态 | 中断worker可能打断Redis终态处理；改为取消实际HTTP且不向worker注入中断，finally归还许可 |
| 熔断恢复 | OPEN前置拒绝阻止半开；移除该拒绝，由tryAcquirePermission推进恢复，新增恢复回归 |
| Redis首次演练 | protected-mode缺少密码导致拒绝；增加必需独立密码及认证健康检查，失败演练保留 |
| JMeter启动错误 | 首轮输入runtime缺corpus清单，次轮问题数不足；更正入口与既有120问题集后保留新版本 |
| 源码漂移 | 共享工作区ON试验无效；后续改用独立冻结runtime，不覆盖旧日志 |
| 最终验证配置 | 首轮全量回归因环境开关跳过27项Redis测试；显式开启后因冻结目录无Python可执行文件失败；两次都不算完整通过 |
| Redis间歇失败 | frozen7显式Python轮出现1失败/7错误，503 quota_unavailable；定向复测30项通过。该轮未保留底层cause，已补充cause用于诊断，不能断言根因已解决或重复稳定性通过 |

真实供应商计费/远端取消、完整故障JMeter矩阵、100员工/热用户/突发、三轮交错开销、30分钟资源稳定和最新MySQL端到端基线仍没有本版验收。无新增前端交互，未进行本轮浏览器人工验收。实际生成和外部评分调用均为0。

## 6. 配置、回滚与证据迁移

按[runbook](runbook.md)配置组件级环境。生产目标/允许模型/可靠输出计价上界/配额/密码/经核实的远端最大执行期限未配置时保持关闭。Redis everysec可能丢最后约一秒写入；重启和断连保护不能替代零丢失承诺。

回滚先停发、取消并排空，再成对回退Java/Python。保留UNKNOWN、旧卷和备份，不能FLUSHDB当退款。测试服务只停止本轮明确创建的实例；已有缓存/Milvus/MySQL和其他任务服务保留。

统一台账：[MODEL-GUARD-20261029-IMPL1](../../testing/performance/history/MODEL-GUARD-20261029-IMPL1.json)；冻结ON/OFF实验分别另登记，JMeter每轮原始RUN记录保留。归档位于ignored的`artifacts/performance/archives/`，台账记录SHA-256。迁移工作区必须单独复制归档并验摘要；Redis私有卷/一致备份另外迁移，不随源码ZIP或Git保存。
