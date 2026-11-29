# V3：MySQL冷读取、预热与持续测量结果

## 1. 结论

已完成更合理的配对验证：单机单Java、30独立身份、相同30RPS、独立预热60秒后持续测量180秒，三轮交错。32400/32400正式请求与10800/10800预热请求成功，所有语义/身份/响应门禁通过。Redis稳态全命中、窗口内容回源为0；当前实现仍没有测出延迟收益，默认继续关闭。

这排除了“本组缓存没有填好”作为解释，但不证明长期平台已完全稳定，也不代表Redis在其他查询/部署中无效。分钟分布显示双方第三分钟均抬升，需要进一步定位运行过程中的成本，不能只继续延长等待来预设正收益。

## 2. 与V2的差别和控制条件

V2是H2每组200次的短时诊断。本版改用MySQL8.0.43（128MiB InnoDB buffer pool）和隔离Redis7.4容器（128MiB/allkeys-lru/无持久化），每组新库与namespace。同一JAR、手写英文seed、消息窗口24，1/12/100/1000轮历史桶。SQL与Redis都经过相同速率预热，服务进程在预热与正式阶段之间不重启。执行顺序SQL/Redis、Redis/SQL、SQL/Redis。无模型或模拟器调用，历史sync，保留当前Java身份/会话/权限规则。

30名员工并非30并发执行请求；开放到达是平均30RPS。夹具没有企业源依赖，不能测出真实知识库source检查的完整成本。未添加SQL延迟、未绕开授权，也未改缓存实现或默认值。不要跨V2/H2和V3/MySQL计算提升百分比。

## 3. 三轮正式结果

| 轮次 | 配置 | context P50/P95/P99 ms | 客户端 P95/P99 ms | 窗口 SQL 增量 |
| --- | --- | --- | --- | --- | --- |
| 1 | MySQL | 16.134 / 36.603 / 61.557 | 41 / 76 | 5401 |
| 1 | Redis | 20.022 / 46.038 / 74.033 | 51 / 84 | 0 |
| 2 | MySQL | 16.568 / 36.927 / 52.818 | 42 / 66 | 5401 |
| 2 | Redis | 20.095 / 45.120 / 62.328 | 50 / 72 | 0 |
| 3 | MySQL | 16.435 / 35.332 / 48.872 | 40 / 62 | 5401 |
| 3 | Redis | 19.180 / 44.606 / 71.125 | 49 / 87 | 0 |

每行5400/5400成功。每个Redis组delta为hit=5401、miss=0、origin_load=0、context_sql_load=0、pipeline_read=5401，所有bypass增量为0。SQL组context_sql_load=5401；多出的一次是结束指标探针。这里仅统计窗口查询，其他身份/版本/探针MAX(seq)等SQL仍执行，不能宣称总数据库访问为0。每次回复校验固定上下文摘要。

三轮均未满足预设context P95至少改善20%、E2E P95回退不超过5%的候选门槛。不平均P95，也不把排空等待计入请求延迟。暖缓存减少回源是已验证事实，提速是未获得支持的目标。

## 4. 时间分片与稳定性限制

每组按正式load/clock切成三个60秒窗口，原始计数/分位数见证据minute-distributions.json。SQL第三分钟context P95为41.385/41.806/38.656ms，Redis为55.814/51.717/52.621ms；它们均高于各自前两分钟。因此不把固定预热60秒自动解释为整个运行平台已完全稳定。各分钟的Redis配对P95也高于SQL，结果不是仅由合并后一个分位数产生。

测试没有独占整台电脑或停止其他项目服务，也没有CPU/GC/网络逐段剖析。额外Redis往返、JSON构造/转换/完整性校验，以及JMeter线程/GC成本都是后续需测量的候选因素；当前不作因果归因。延长预热不能代替这些观测。原始JTL、预热和分钟分布都保留，后续资源剖析/不同速率/写入混合负载须新建版本。

## 5. 完整性、配置与复现

6个新隔离库各保留15608条种子历史，跑完数量相同、journal事件为0，见read-only-proof.json；未生成/保存模拟答案。正式轨道为scripts/performance/jmeter/run.py --track context-read --model arrival --rate 30 --warmup 0，预热duration60，正式duration180；默认drain65秒另列，HTML报告生成也不计入样本。全部12个运行manifest/JTL与源码快照留存。

运行器scripts/performance/chat_context_steady.py参数：--jar SAME_JAR --redis-port 16410 --employees 30 --rounds 3 --rate 30 --prewarm-seconds 60 --steady-seconds 180 --mysql-client MYSQL_EXE --mysql-admin-file PRIVATE_CNF --mysql-private PRIVATE_JSON --jmeter-home VERIFIED_5_6_3 --output NEW_DIR。私有文件位于ignored路径，测试新库以javaqa_chat_v3_开头，代码不drop数据库或重用已有输出。

源码作用域java-chat-context-v2（API契约保持V2，实验协议是V3），SHA-256：deba5d62902de231b273cdc5d3e77b23e3ea6187226a1c4767d7ee262ff29b28。JAR SHA-256：e1f970bdbed050a14ce67dee9b1148ebfe4ea476c526a1e54dda9a4eea7867d1。冻结源码构建package/skipTests成功；本版改动仅评测工具，工具回归35/35通过；没有把V2完整后端回归分数改写成本版新成绩。各运行同源码/JAR；新工具也进入指纹。实际工作区其他改动没有覆盖。

## 6. 回滚与证据

缓存默认关闭、历史sync未变；临时Java由运行器finally停止，本版独立Redis测试后停止，MySQL新库、原数据与归档保留。未操作其他项目服务，没有推送/合并。

本版本继承V2、使用新ID CHAT-CONTEXT-CACHE-20261029-V3登记。baseline.json只选择6组正式测量，6组预热成功样本单独保留，不能将其混入正式延迟。档案和SHA登记见docs/testing/performance/history/同名JSON，跨机须复制artifacts/performance/archives并校验。不修改V2结果。它仍是受控上下文读路径实验，不是实际知识库容量、答案质量、长期稳定性或MQ可靠性验收。
