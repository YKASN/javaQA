# 模型保护 V2：测试与优化结果

2026-10-29。对应[计划](plan.md)和[学习说明](learning.md)。前版MODEL-GUARD-20261029-IMPL1证据不修改。

## 1. 结论

已修正一个有失败反例支持的误熔断：供应商HTTP健康时，本地Redis结算延迟不再计为供应商慢调用。真实慢HTTP仍触发熔断。另增加Redis异常计数/类型和失败时的数值诊断，不改生产时限、额度、默认开关、权限或重试策略。

最终冻结源码完整Java回归224项：135通过、89条件跳过，0失败/错误；其中模型保护30项实际执行。相关定向48项通过，Agent472通过/1跳过，性能工具43项通过，Redis持久化演练7步通过，打包成功。本版属于功能纠错与诊断优化，**没有新的端到端JMeter容量、延迟收益或30分钟稳定性结论**。

## 2. 修正前后的对照

| 实验 | 修改前 | 修改后 | 能支持的结论 |
| --- | --- | --- | --- |
| 健康HTTP + 本地结算延迟650ms，慢阈值500ms | 新测试失败，慢调用计数2，供应商会被误熔断 | 慢调用计数0、CLOSED | 本地结算不应污染供应商慢窗口 |
| HTTP本身延迟650ms，同阈值 | 新增正向对照 | 计数2、OPEN，第三次被拒绝，实际HTTP共2次 | 真实慢调用保护仍有效 |
| Redis暂停500ms、命令时限300ms | 新增故障回归 | 503与异常指标可观察；恢复后UNKNOWN100仍占额，新增预扣拒绝 | 不确定结果不退款、不盲目重放 |

`ModelGateway`在HTTP响应完整读完时记录`providerNanos`，结算完成后向CircuitBreaker报告该时长。计时包括本地HTTP运输与连接取得，不能冒充供应商内部纯生成时间。结算仍必经，实际worker/许可仍在finally释放；没有提前释放资源或跳过账本来缩短请求。

`ModelQuotaLedger.snapshot()`新增`redis_failures`与`last_error_type`，仅记录计数与异常类名；HTTP返回仍是稳定错误码。无正文、账户凭证或异常原文指标，无额外Redis往返。命令结果不确定时的fail-closed与恢复规则保持原样。

## 3. 间歇失败定位到哪一步

同一冻结原实现三轮相关回归均通过：每轮27项保护+3项RPC取消，共90项执行。不能据此认定旧失败消失。

后续`after-related1.log`出现1错误：`expiredCompletedDimensionsHaveTtlButNewPendingWorkPersistsThem`在`healthy()`初始化epoch的`SETNX`命令超过300ms，底层cause为`RedisCommandTimeoutException`。该轮使用旧夹具的AOF always。其余46项通过，包括新的误熔断修复及Redis暂停测试。

这次证据确认了命令与超时类型，**没有确认底层I/O、调度或网络的唯一根因，也不能把它直接认作历史那轮失败的同一根因**。未提高生产300ms命令时限或增加不确定命令重放。

主夹具默认改为与部署一致的everysec；可显式设置`JAVAQA_QUOTA_TEST_FSYNC=always`复现强同步环境。新TestWatcher在失败后输出受限数值指标：fsync模式、持久化状态、延迟fsync计数和账本异常类型；不记录凭证/正文。everysec的通过不等于always稳定性证明。独立持久化演练继续使用真实部署策略。

强同步复测`after-always1.log`的30项保护测试全部通过，本版归档同时保留；不覆盖前述一次超时，不以一次复测声明根因解决。

## 4. 验证明细与环境

最终源码SHA-256：`06429be8767ed9754886dd7fa9c6b4ce260ca1976474b4bd0cbe79775e00d1a4`。完整冻结目录`.cache/modelguard-v2-after2`含顶层parsers；构建/临时目录在`D:/javaqa-runtime/MODEL-GUARD-20261029-V2/`。当前工作区有其他缓存/授权迁移，仅以冻结源码和指定JAR验收本版。

| 证据文件（相对本版artifacts目录） | 结果 |
| --- | --- |
| `before-related1.log` | 首次测试编译失败：共享工作区EvidenceAuthorizationTest缺JsonNode import；未执行测试 |
| `baseline-related1/2/3.log` | 原有相关测试各30通过；冻结基线含当时已修正的import，冗余import后续清理，不是运行时修复 |
| `before-python-gateway.log` | 8通过 |
| `regression-before-local-slow.log` | 新反例1失败，预期0而实际2；保留负例 |
| `after-related1.log` | 47项中46通过、1 Redis命令超时错误；AOF always |
| `after-related2.log` | 48通过，含30项保护/3项取消/9项准入/6项JSON运输；AOF everysec |
| `after-full1.log` | 224项、135通过、89条件跳过，0失败/错误 |
| `after-always1.log` | 同一最终源码显式AOF always，30项保护测试通过 |
| `after-package1.log` | 打包成功，JAR摘要见`final-validation.json` |
| `agent-all1.log` | 从agent执行python -m pytest：472通过、1跳过；受控模型 |
| `performance-tools1.log` | 43通过；这是工具回归，不是实际JMeter负载 |
| `persistence-drill1/result.json` | 7步通过：配置、重启、强杀/重写、noeviction OOM、RDB写失败拒绝、一致备份、新卷恢复 |

完整Java跳过项为其他模块的可选外部MySQL/Redis/RocketMQ与集成条件，逐类列表见`final-validation.json`，不能当作这些模块的本版实际通过。Java业务集成夹具中的H2只用于自动化测试，没有恢复H2为线上持久层。Java/MyBatis/MySQL及Java Milvus职责、企业版本容忍与附件边界不变。

没有修改Python运行代码、前端或模型算法；未新增本轮前端/浏览器验收。真实生成和外部评分调用均0；跨语言模型测试使用受控HTTP，模拟assistant持久化为0。未使用旧C盘索引备份启动服务，活跃D盘Milvus/etcd/MinIO、MySQL及其他任务Redis保留。

## 5. 结果边界与后续

本次有足够证据确认误熔断修正；无法据此宣称结算速度、吞吐或整机可用容量提高。前版8s P95/10%保护成本门槛没有被本版重新测定或放宽，最新MySQL整链路需另做匹配的JMeter实验。历史间歇错误仍需结合新增指标继续定位，长期稳定性未验收。

普通保护与异步功能默认配置不变，本轮未热部署、合并或推送。回退按前版runbook先停发/排空、成对切换Java/Python，保留UNKNOWN与配额卷；本修正没有账本格式变更。

证据目录`artifacts/performance/MODEL-GUARD-20261029-V2/`保存五个阶段源码ZIP、实现差异、命令、用例与构建摘要、全部失败日志及演练结果。统一台账为[MODEL-GUARD-20261029-V2](../../testing/performance/history/MODEL-GUARD-20261029-V2.json)。证据ZIP保存在ignored的`artifacts/performance/archives/`，迁移时须复制并校验台账SHA-256；Redis私有卷/备份另外迁移，不能提交到Git或证据归档。
