# Java 业务迁移完整实施计划

日期：2026-10-28；承接 JAVA-EVIDENCE-AUTH-20261028-V1。用户本轮要求完成此前约定的全部业务迁移。模型、检索、解析及 Thinking 的模型工具推理循环仍是 Python 计算职责。

## 1. 基线和目标

修改前保存工作区源码 ZIP 与 SHA-256。当前 Java 已管理证据授权；目录还经 Python 扫描正文，Fast 全流程由 Python 发起，性能流程的缓存选择/写入和模拟器调用仍在 Python。目标为 Java 拥有目录、缓存生命周期、Fast 阶段选择和性能模拟编排；Python 暴露无状态计算阶段。

无本轮延迟/QPS 基线，不把旧成绩迁移为新链路接受结果。本轮继续既有免测约束，源码交付标记 UNVERIFIED；不启动真实生成/外部评分/压测。

## 2. 步骤

1. Java 目录增加可选展示元数据并采用显式 active/site/space 查询；同步发布附带元数据，不读企业正文回填，也不自动授权。旧记录允许元数据为空。
2. Java Fast 编排在一个准入 lease 和同一 deadline 内调用 Python prepare 与 answer 两阶段；阶段间检查 execution 和证据。终止/失败不进入生成，Java 发布与持久化沿用原校验。Thinking/auto 继续委托完整计算循环，Java 持有业务生命周期。
3. Java 性能流程负责 list→模拟语义选择→fresh get→Python 计算准备→模拟生成→当前授权→cache put。Python 不再管理 Redis 生命周期或调用模拟器。准备模式无生成调用且禁用缓存。
4. 同步启动器、配置、协议与回归源码，移除 Python 缓存业务桥接及已废弃授权中转入口，保存结果和归档。

## 3. 约束与验收

- 普通身份/session/CSRF/execution、当前 site/space 过滤、附件强检查保留；不缓存停用身份。
- Java32/队列16/每用户3/等待15秒与 Python8路/GPU/工具资源预算不变；一次业务请求只占一个准入许可。
- 不新增 Python 进程内跨请求 prepared 状态；Java 持有本次计算结果并传回，Python 使用前重新授权。
- 无模型额外调用、无隐式旧链路回退；缓存只在默认关闭的性能模式使用，模拟答案不持久化。
- 后续新增证据版本运行 backend/mvn test、agent/python -m pytest，以及 Pipeline/Persistence 受影响回归。新 JMeter 链路需重新基线，旧 observation/timing 不混算提升。

## 4. 回滚与运维

不删除旧表/索引/数据。目录字段为新增可空字段，可保留。回滚这一轮代码须 Java/Python 同步恢复，保留阶段一授权和当前版本政策；不 reset 用户工作。运行服务本轮不重启。Python 与 Java 使用相同 epoch/模拟器服务配置的职责迁至 Java，示例和启动器必须同步。
