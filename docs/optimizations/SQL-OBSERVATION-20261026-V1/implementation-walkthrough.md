# 已实现的 SQL 观测：学习与面试流程

本文件描述实际代码与已通过的回归；性能数值以本版及企业 V2 的最终结果为准。

## 从一个具体疑问开始

“连接池采样没有等待，能说明数据库不慢吗？”不能。两秒一次的截图会漏掉短等待，因此在拿连接、执行语句和归还连接时分别计时。

1. Spring 创建原 DataSource 后，条件 BeanPostProcessor 在 SQL_OBSERVATION_ENABLED=true 时包一层 ObservedDataSource。开关关闭时仍是原来的 DataSource；没有增加 Redis、第二个 Java 或数据库迁移。
2. getConnection 前后测 acquisition。成功拿到连接才开始 hold，第一次 close 时结束 hold；获取失败不会捏造一个占用连接。代理仍把连接交给 Spring 的事务管理器，SQL 不需要逐条改写。
3. prepareStatement/prepareCall/createStatement 返回的对象再包一层。execute、executeUpdate、executeQuery、batch 和 large variants 都经过计时，setString 等参数绑定原样交给驱动。batch 统计一次 execute 调用，不等于其中 SQL 条数或影响行数；普通 Statement 的混合 batch 归为 other.other。
4. commit、rollback 另计，连接占用包括这些区间。真正的 SQLException 必须穿透代理，所以拆开 InvocationTargetException 并抛回原 cause，Spring JDBC 才能继续翻译唯一键冲突并正确回滚。Object 的 equals/hashCode 按代理身份处理；getConnection 返回同一个连接代理。
5. Hikari 仍是真正的池。观测端点通过 unwrap 获取池状态，避免因为包装后的类型变了而丢掉连接池指标。

## 指标怎么设计

固定7种SQL操作 ×（13个已知表类别 + other），再加4种连接/事务指标，总计102种潜在类别。只输出出现过的类别；不把 SQL、参数、异常正文、问题或员工ID放进标签。多表查询按固定顺序归类，是诊断分组，不是完整SQL解析器。

nanoTime 测耗时；LongAdder 做高频计数，AtomicInteger/AtomicLong 记录当前数量和峰值/最大值。固定微秒桶压缩分布，桶计数非累计；95%落在500微秒桶以内只能说上界不超过500微秒，不能报告“精确P95=500微秒”。并发快照可能轻微不一致，不用于入场放行。

总耗时是工作量。两个请求同时各执行10毫秒 SQL，总计20毫秒，墙钟可能只过10毫秒。hold包含execute；准备语句、遍历结果、JSON转换也有自身成本，本版execute不含这些部分。进程 max 包含启动时段，不能拿它直接当某轮窗口的最大值；正式分析使用前后差值和窗口桶。

## 验证了什么

4项新增实际H2/JDBC测试覆盖：预编译读写、提交/回滚、唯一键错误原样翻译、普通与预编译batch、生成键、large batch、重复close、连接归还、40个并发调用者、桶数量一致、获取连接失败与输出不含私密测试参数。现有20项控制器/安全/聊天集成测试在启用包装后继续通过，端点认证、隐藏开关与Hikari数值同时核对。

企业压测只使用 JSON 性能协议与模拟生成，不新增流式输出性能测试。它不会写入正常回答，因此不能拿这个路径的SQL成本断言聊天持久化、收藏、历史分页等业务都没有数据库瓶颈。

## 面试可以怎么说

“我先发现原来的两秒连接池采样不足以解释延迟，于是在JDBC边界拆开连接获取、占用、语句执行与事务提交的时间。用条件化DataSource和Statement代理接入，保留原事务和异常语义，用固定类别和直方图控制指标数量，并通过实际JDBC回滚及并发测试。之后在真实知识库的企业突发压测中查看这些时间，判断下一步该优化数据库、计算还是排队，而不是先加Redis。”

这里的成果是观测和定位能力；具体性能收益必须有新的可比实验，不能写成“接入监控后吞吐提升”。
