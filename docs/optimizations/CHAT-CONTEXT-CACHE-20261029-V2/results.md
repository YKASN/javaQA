# 会话缓存与异步历史 V2 实施结果（2026-10-29）

## 1. 结论与默认行为

核心链路已落地：有界上下文SQL、版本化Redis List/Pipeline、提交后增量窗口、详情/知识目录元数据缓存、短空值缓存、Redisson双检、TTL清理，以及durable journal/outbox与RocketMQ幂等历史投影。Java继续拥有持久化与业务授权，Python计算契约没有因本版改变。

默认使用最近24条的有界SQL和同步历史写入，所有新缓存与MQ开关关闭。N轮是显式策略。Bloom只开放off/shadow；普通Chat TopK缓存未在此接通。该版本没有自动部署、修改已有backend/.env或执行既有业务库模式切换。

固定源码完整后端构建通过，包含真实Redis、MySQL、RocketMQ；后续评测命中门禁定向回归通过。受控JMeter对照未达到V1预设的窗口P95改善目标，因此保留默认关闭。实现、正确性回归、受控读路径测量和生产容量分别陈述。

## 2. 实现落点

| 模块 | 实际实现 |
| --- | --- |
| ChatContextReader / ChatWindowUpdater | SQL最近24条或显式N轮；DB版本隔离；提交后更新；迁移版本0仅在seq=1时可从空窗口开始 |
| ChatCaches | Pipeline读取List/meta，摘要/大小/过期校验，Lua完整发布与令牌检查，本机有界合并/8个回源许可，可选2秒Redisson锁双检 |
| ChatReadService / KnowledgeDirectory | 命中前后实时Java身份/可见性，目录按当前active/site/space过滤；仅不存在chat的短负缓存，不缓存403和故障 |
| ChatBloomShadow | 分批预热与旁路统计，覆盖/驱逐安全条件未证实前不据负判断拒绝请求 |
| ChatHistory | 事务内分配seq、journal/outbox与版本；sync/shadow/async；顺序offset、inbox/checkpoint、payload hash、tombstone |
| RocketChatHistoryTransport / ChatHistoryDelivery | FIFO通知、提交后ACK；超时与有限重试、领取期限/token、dead；有界补偿和接纳边界 |
| API接线 | 上下文、详情、反馈/投票、Reader、分支按需要补投影；纯身份/execution检查不投影 |
| 迁移 | additive schema-chat、MySQL V3与V6；不改旧迁移，不drop历史表 |
| 运行与评测 | backend配置开关；独立维护线程；正式JMeter新增context-read；同JAR开关对照与实际命中门禁 |

与V1规划的具体差别：List元素采用原始服务端消息行，Java裁剪后Lua发布完整窗口；默认保留messages24，rounds单独选择。异步读采用有界补投影后沿用原查询，没有实现双源overlay。代价是读己之写仍可能承担落库延迟。未知来源和当前身份/空间/附件检查保持现有规则，企业证据仍遵循版本容忍策略。

## 3. 正确性与集成验证

| 证据 | 结果 | 解释 |
| --- | --- | --- |
| frozen-fixed-maven-package.log | 198项，154执行通过、44跳过；package成功 | 包含Redis7、历史协议9、H2特性29、MySQL特性29、真实MQ1及其他既有回归；跳过的是未启用的其他配额/持久化/异步任务环境 |
| hit-gated-maven-package.log | 45/45通过，0跳过；package成功 | 增加performance探针命中数响应与断言后的相关回归；未冒充再次运行全部198项 |
| hit-gated-jmeter-tool-tests.log | 35/35通过 | JMeter解析、独立身份、到达/门禁工具回归 |
| legacy-window-before-fix.log | 预期1失败，修复后通过 | 证明旧chat版本0被误当空窗口的真实反例 |
| current-workspace-compile.log | package成功，skipTests | 当前共享工作区可编译；不把它当固定源码完整回归 |

覆盖的关键边界包括24条/轮次oracle、版本迟到回填、100并发同key单构建、部分Redis数据丢失/摘要损坏/宕机/超大绕过、hard TTL与命名空间清理、事务回滚、MQ重复/乱序/幂等、删除不复活、截断后的单调seq、过期worker、重试/dead和未发outbox积压。HTTP继承既有身份、CSRF、跨员工、当前来源与附件证据回归；缓存开启后仍执行。

真实MQ先发送重复/乱序事件，再发布outbox并消费，检查2条业务消息与2条inbox，不能把这个基本往返当作长时间kill/restart恢复认证。真实MySQL使用新隔离库utf8mb4_bin，未清空原javaqa/javaqa_verify。详细测试类与源码都保存在ZIP，原始Surefire报告另封装归档。

## 4. 固定源码与可比性

评测JAR SHA-256：`1d42c409505281877ebf05aa737b51491af615c97c58fe9565c7bc562ff6fc3d`。

源码作用域`java-chat-context-v2`，SHA-256：`fdc21ba5b3362bdb849bafae9efb6a557be9044fac0bbf41417efc4639aeaeba`。对应`frozen-hit-gated-source.zip`及`hit-gated-build-state.json`；构建前后源码一致，全部选定运行的manifest再次核对同一摘要。归档源码包含测试和评测程序，不含环境、数据库、权重或源导出。

共享工作区还有其他任务修改异步文档与配额模块，差异记在workspace-source-differences.json，没有覆盖他人的改动。完整回归绑定frozen-fixed快照；后续45项和JMeter绑定新增命中门禁快照。两者差异仅本版performance探针、对应断言和夹具命中校验。当前工作区的单独编译不扩大测试结论。

## 5. JMeter受控对照

在Windows/24逻辑CPU、Java21.0.11、JMeter5.6.3、单Java进程进行。每组新H2数据库与独立缓存namespace；10名独立员工/session/CSRF/私有chat，每人20次，共200正式请求。历史轮数按1/12/100/1000分桶，同一手写英文seed与JAR。Fast、messages24、sync，关闭模型计算与模拟器。Redis7.4.11为隔离容器、64MB、allkeys-lru、无持久化。

执行入口是冻结快照的scripts/performance/chat_context_fixture.py，参数`--jar <上述JAR> --redis-port 16409 --employees 10 --loops 20 --rounds 3 --jmeter-home <已校验5.6.3> --output <全新目录>`。它逐组调用正式jmeter/run.py的context-read。第3轮因编译干扰，另以同一命令的`--rounds 1`和新输出补跑；方向仍为SQL→Redis。每次预检验证摘要、缓存开关和真实hit增加；样本后再验证hit数足够且无bypass。

| 轮次 | 配置 | context P95/P99 ms | 客户端E2E P95/P99 ms | 成功/请求 |
| --- | --- | --- | --- | --- |
| 1 | 有界SQL | 24.451 / 44.441 | 74 / 76 | 200/200 |
| 1 | Redis | 39.623 / 89.964 | 69 / 153 | 200/200 |
| 2 | 有界SQL | 27.511 / 38.038 | 74 / 109 | 200/200 |
| 2 | Redis | 36.547 / 52.062 | 78 / 94 | 200/200 |
| 3 | 有界SQL | 23.627 / 46.774 | 58 / 88 | 200/200 |
| 3 | Redis | 34.154 / 42.629 | 83 / 116 | 200/200 |

三轮均未达到context P95降低20%的预设门槛；E2E也没有稳定满足回退不超过5%的要求。每个Redis组最终hit=211、context_sql_load=10（预检首次建窗）、无bypass；10位员工逐次摘要匹配。网络往返、JSON与完整性校验可能抵消本机H2有界SQL成本，这是解释假设，未作CPU剖析归因。不能据此断言所有MySQL/网络拓扑都不适合缓存。


这些是预检后200次请求的短时读取诊断，没有30秒独立预热、10分钟稳态、持续写入或真实MySQL历史负载，不能作为容量/QPS结论。计时是同一次请求的窗口组装和客户端E2E，分位数不跨请求相加，也不平均三轮P95。SQL行数/字节减少没有单独完整计量，不声称已满足V1的80%字段传输量门槛。

## 6. 失败、排除与修复记录

| 尝试 | 实际问题与处理 |
| --- | --- |
| 初始baseline-mvn | 当时迁移中的附件失败和3个权限重置错误；保留，不与最终源码比较提升 |
| compile/history/cache早期尝试 | 并行依赖修改、SQL别名/空聚合、PowerShell未引号-D参数错误；逐次修复并保留日志 |
| Rocket镜像下载 | 两次EOF，改为官方发行包并验证Apache SHA-512 |
| Rocket实测1/2 | C盘96%触发磁盘保护；新隔离store放D盘，未放松Broker保护 |
| Rocket实测3 | consumer长轮询过短40018；独立consumer5秒请求/等待配置后往返通过 |
| MySQL实测1/2 | 旧build残留重复Flyway版本；错误新库collation与历史V1表不兼容；干净build+新bin库后通过，不改历史迁移 |
| final-maven-package-1 | 共享HTTP夹具@AfterAll提前关闭，继承测试503；改为根测试生命周期关闭后全套通过 |
| 迁移版本0回归 | 新增反例先失败；改为seq=1才可从空历史增量开始 |
| paired-context-1 | 当时工作区源码/JAR指纹不匹配，整批1200样本排除；不修改既有RUN记录 |
| paired-context-frozen | 恢复后发现隔离Redis不运行，旧夹具无法证明命中；整批1200样本排除 |
| Docker恢复与门禁 | 按用户要求重启Docker Desktop，新建隔离Redis并PING；加入实际hit和无bypass校验 |
| hit-gated第3轮 | 本次当前工作区编译与Redis正式样本重叠，整对400排除；在新目录单独补跑，不覆盖原结果 |

全部样本的正确性门禁与是否可用于比较分别记录；排除不等于删日志或把失败改成成功。原始失败、预期负例、恢复批次、源码快照与manifest均归档。

## 7. 未验证范围与回滚

V1完整矩阵仍包含未执行的30员工长期稳态/突发/热用户、真实知识库/MySQL容量、随机穿透统计、MQ60秒断连/进程kill/ACK窗口恢复、真实TTL长测和完整资源曲线。Bloom强过滤、普通Chat TopK缓存、在线全库历史模式迁移未开放。进程内metrics也不代表已部署Prometheus。

因此当前状态是核心实现与所述回归通过、受控缓存收益门槛未通过；不能写成已实现稳定提速或企业容量验收。后续这些验证须新建证据版本，不能覆写本版。

缓存关闭即回有界SQL；旧namespace自然TTL清理。async回滚先停新接纳、追平journal/checkpoint并核对引用，再通过有审计迁移切sync；不能直接改模式或回旧二进制。保留新增表、事件与tombstone，不FLUSHALL、不删除历史档案。完整参数见[运行手册](runbook.md)，解释见[学习说明](learning.md)。

## 8. 证据归档

本版保存在artifacts/performance/CHAT-CONTEXT-CACHE-20261029-V2，选定及排除清单见baseline.json，汇总见execution-summary.json。历史台账ID为CHAT-CONTEXT-CACHE-20261029-V2，关联V1规划，归档SHA-256登记在docs/testing/performance/history/对应JSON。原始证据留在ignored的archives，跨机须复制并校验。

已扫描已知私有凭据，未命中归档内容；数据库、私有环境和Cookie清单不纳入。Docker引擎按用户要求重启并保持运行；只清理本版测试助手，不启动或停止其他项目容器。未提交、推送或合并。
