# 模型保护 V2：复测、定位与按证据优化

2026-10-29。用户指令：运行测试，并根据结果优化。前版为MODEL-GUARD-20261029-IMPL1；其成绩、失败和归档保持原样。本版开始时尚无新通过或性能改善结论。

## 1. 问题与基线

前版出现过Redis间歇503，缺底层cause；一次H2顺序ON/OFF短测也未达到8s/10%目标。当前源码已包含MySQL/MyBatis/Java Milvus、ASYNC-DOCUMENT-V5运输修复及其他缓存改动，不能照搬旧环境分数。普通开关、Java32/queue16/per-user3和权限边界保持原配置。

先冻结当前完整源码；显式启用独立Redis测试，指定既有Python解释器，重复相关Java回归并保存每次日志/报告。运行Agent回归、独立持久化演练；不调用真实生成或评分API。C盘约4GB余量，本版独立构建与临时目录放D:/javaqa-runtime/MODEL-GUARD-20261029-V2，不删除旧证据或原始数据。

## 2. 实施顺序与判断标准

1. 保存源指纹、相关测试、磁盘/运行服务清单。先跑原实现，区分运行缺陷、夹具缺陷和环境故障。
2. 针对复现失败保存cause与最小反例；无证据不提高超时、不加自动POST/Lua重放、不弱化保护。
3. 修复连接/恢复/取消或资源管理中的已证实问题，增加能在修改前失败的回归。不向Python恢复数据库/Redis/Milvus驱动。
4. 对独立Redis+受控HTTP执行并发、断连、迟到结算和熔断恢复；可用局部时延/命令数实验解释成本，明确不等于整机容量。
5. 冻结修改后源码，完整Java与Agent回归，Redis持久化重新演练。必要的JMeter只使用模拟生成及当前真实检索，不复用旧H2基线，数据/模型/权限/预算均记录。
6. 新增results.md与学习说明，逐次保留失败、重试、中断、配置和原始输出，统一登记台账和ZIP。

正确性要求：原子不超售、UNKNOWN不退款、幂等不双退、Redis不健康停止新dispatch、实际worker/连接/等待有界、取消后排空、半开可恢复、权限/会话/execution检查保留。相关回归需实际执行，条件跳过不算通过。性能目标继承8s P95和10%保护开销；仅局部测量或短样本不能宣布整条链路达标。

## 3. 回滚与限制

仅修改由失败/测量支持的代码。回退前停止新dispatch、取消并排空；保留UNKNOWN、卷、AOF/RDB和备份，不清账退款。不改现有活跃D盘存储栈，不启动旧C盘备份容器。默认不开真实provider保护，不热部署普通服务，不推送/合并。

实际结果另记；无法复现的历史失败必须明确保留未定位状态，不能以重跑绿灯解释为已修复。

## 4. 本版复现入口

在backend目录执行`mvn test -Djavaqa.build.directory=<独立D盘构建目录>`；显式设置`JAVAQA_REDIS_TESTS=true`及`JAVAQA_TEST_PYTHON=<项目Python绝对路径>`。默认测试fsync为everysec，与部署一致；使用`JAVAQA_QUOTA_TEST_FSYNC=always`单独运行同一ModelGuardRedisTest做强同步诊断。命令时限没有放宽，失败时输出有限诊断。

本版新增反例`slowQuotaSettlementDoesNotOpenAHealthyProviderCircuit`在修正前会失败；对应正向对照为`genuinelySlowProviderResponsesStillOpenTheCircuit`。Redis不确定结果回归为`redisCommandTimeoutIsObservableAndDoesNotRefundUnknown`。完整Agent仍从agent目录执行`python -m pytest`；工具回归命令及全部原始输出见本版artifacts的commands.json。
