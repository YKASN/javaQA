# V3技术栈与职责

状态：规划选择。现有组件沿用已验证版本，新依赖在对应子版本落地前锁定SDK、镜像tag/digest与配置；本文件不宣称已接入Redis/MQ。

| 技术 | 用来解决的具体问题 | 本轮边界 |
| --- | --- | --- |
| Java21、Spring Boot3.5.16 | 身份与业务编排、总在途/每员工/阶段预算、截止与取消、结果校验 | 一个API实例，沿用当前BOM，不为优化升级全套框架 |
| 虚拟线程、JDK HttpClient | 并发等待Python和模拟器I/O | 虚拟线程不会增加CPU重排算力；外面仍要有限额 |
| ReentrantLock/Condition、Semaphore、AutoCloseable | 有界等待、阶段隔离、幂等释放 | 公平Semaphore不等于按员工公平；不能持锁或JDBC连接等网络 |
| ConcurrentHashMap、CompletableFuture | 单JVM相同重排key的有界回填合并 | 仅在能证明owner/follower不会互相饿死后开启；不做共享会话 |
| Spring Data Redis、Lettuce、单机Redis | 保存带完整输入/模型指纹的重排分数、TTL与容量管理 | 依赖版本跟随Boot BOM；无正向授权缓存、无答案缓存；初期不需要分布式锁/Lua |
| Spring JDBC、Hikari、现有H2 | 保留业务状态、后续attempt/任务/Outbox事务与条件更新 | 当前SQL很快，不以迁移PostgreSQL作为提速前置；只新增迁移不DROP旧表 |
| RocketMQ、Java客户端、单机Docker依赖 | 可靠附件异步任务、确认、重投、有限重试与死信 | SDK/服务版本兼容后锁定；消费者在同一Java内有界运行，不扩成多实例部署 |
| Python、现有embedding/Milvus/BM25/CrossEncoder | 真实候选检索、重排计算、来源版本校验 | 维持现有数据/模型及推理锁，不通过多开模型进程掩盖CPU成本 |
| 独立3–4秒生成模拟器 | 模拟慢外部依赖，收到真实TopK，返回摘要与耗时 | 每次成功都实际等待；禁用真实生成HTTP，不持久化输出 |
| Apache JMeter5.6.3、现有数值观测 | 独立员工、开放到达、热点/重试、分阶段和故障对照 | 正式入口继续scripts/performance/jmeter/run.py，Python只做连接与准备 |

## 建议模块边界（均待实施）

- `AdmissionCoordinator`：总在途、每员工、跨阶段累计等位预算，给出明确拒绝码。
- `RetrievalGateway`：内部候选/重排协议、输入与来源快照，不接受浏览器授权上下文。
- `GenerationGateway`：性能环境只接模拟器；URL/密钥服务端配置，校验request_id与TopK摘要。
- `AttemptTracker`：attempt状态、UNKNOWN与确认回收，不能把HTTP超时当物理停止。
- `RankScoreCache`：完整key/数值schema、TTL、大小限制、命中/未命中/故障及受控回填。
- `AttachmentJobService / OutboxPublisher / ParseConsumer`：任务事务、发布确认、幂等、fencing与结果提交。

这些是职责建议，落地时可以用少量清晰类实现，不预先搭建通用调度平台。Spring Session、负载均衡、服务发现、分布式额度不是本轮必要依赖。

## 为什么现在不加Lua分布式锁

只有一个Java协调者，先用进程内有界合并和Redis普通读写即可。若后续确实需要多命令原子操作，再用RedisScript并以token比较删除/续约；脚本原子执行也不能保证远端CPU已经停止，不可把锁TTL当计算生命周期。

官方依据（2026-10-26读取，采用原理与边界，不照搬最新主版本API）：[JDK21虚拟线程](https://docs.oracle.com/en/java/javase/21/core/virtual-threads.html)说明其适用于大量I/O等待而非加速CPU计算；[Spring Data Redis脚本支持](https://docs.spring.io/spring-data/redis/reference/redis/scripting.html)提供RedisTemplate/RedisScript与脚本缓存机制；[RocketMQ消费重试](https://rocketmq.apache.org/docs/featureBehavior/10consumerretrypolicy/)强调业务故障重试与消费限速应分开，并应控制重试次数。实际接入代码仍按当前Boot BOM及选定SDK验证。
