# 坏JSON恢复修复结果

2026-10-27。主矩阵已先冻结归档为 RERANK-REDIS-20261027-V1-FINAL（1080/1080，源码178cabe578dbdeaa0b458a522ea530c865878009084d166c040cc846fc35bc67）。本版只改RankScoreCache错误分支及两个回归文件，source-difference.json逐文件确认；没有修改健康缓存、Python池、TTL或测试负载。主矩阵收益不改写成新JAR实测。

新增用例先在旧逻辑运行：`RankScoreCacheTest#corruptJsonAllowsImmediateRefill`失败1次，原因是期待回填stored=true，实际false。保留expected-negative.log，不把负例算正向通过。

修复后，Java全套39项通过、0跳过，含真实Redis坏JSON→miss→立即合法回填→再次命中的完整恢复链。损坏值记invalid，不再打开连接断路；真实Redis连接/命令故障仍短路2秒。身份/来源失效仍拒绝。

新JAR追加独立功能回归：真实85文档/771向量、30员工、Fast、两路重排、Torch4线程、开启Redis、0.75 RPS×120秒，90/90完成，未知失败0，78命中/12未命中、Redis错误0。成功P95 5.369秒只用于记录这次功能运行，不作为主矩阵候选的新收益，也不替代三轮前后对照。

postcheck确认assistant/Memory/busy均0，原文档/BM25/模型hash未变、向量771，自己的Java/Python/模拟器均已停止。既有3个数据容器与本项目独立Redis继续运行。新JAR SHA-256：8ea83aba3716772e012dad863633948aa998d604a37be0c7f248a57a71387547。

默认采用结论沿用主版本：没有候选达到冻结的20%尾延迟门槛，示例保持串行与关闭缓存；已实现的并行/缓存可按runbook显式启用。本修复是恢复正确性改进，不是新的容量成绩。主版本的模型数值等价/Agent/Toolset回归仍是各自原源码下的证据；Python未变，当前Java回归单独记录39项。

本版归档另保留Redis Compose源码与SHA、同一容器的不可变启动命令/128MiB内存限制（主矩阵资源采样中容器ID相同），不包含私有环境、DB、权重或真实源文档。迁移须复制archives并验证台账SHA。
