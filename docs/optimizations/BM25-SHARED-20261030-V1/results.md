# BM25 共享索引修正结果，2026-10-30

## 实现结果

已移除八项 user/scope 维度的 BM25 缓存，改为一个进程共享的当前语料模型。用户、部门授权范围变化不重建；Java 持久化内容 revision 改变后才刷新。热路径不获取构建锁，冷构建在锁内合并；完成分页和分词编译后整体替换，失败不发布半成品、不静默使用旧值。请求可暂时持有此前完整对象。

Java/Spring Boot + MyBatis 提供每页最多500块的活动语料读接口，分页在 repeatable-read 事务中校验指定 revision，并返回实际构建 ID。此接口仅供持有内部 token 的受信计算服务装载，仍检查 enabled actor/header binding/execution；没有新增用户可下载全库的端点。原有文档与词法用户读接口保持授权过滤。无 schema 迁移、无原始数据清除、无 Python 持久化恢复。

Python 从同一全量模型计算分数，然后按当前 Java 文档范围与调用方更窄过滤筛选，再取 TopK；标题、邻块和章节所需文档块同样过滤。保留后续 Java 候选/模型/释放边界检查。请求旧构建与新共享模型竞争时，不混用该文档的两个构建，该次词法结果暂不包含它；向量旧快照与旧模型在途读者不被删除。BM25 统计变为全语料统计，因此不能要求和旧按用户子集语料计算的分数完全相等。

## 验证

| 验证 | 最终结果 |
| --- | --- |
| Python：shared lexical / publication snapshot / search tool / English analyzer | 36通过，另17子断言通过；4.62秒 |
| Java：PersistenceIntegrationTest | 9通过 |
| Java：AsyncJobsTest | 11通过 |
| Java：EvidenceAuthorizationTest | 6通过 |
| Java 编译与上述合计 | BUILD SUCCESS；26通过，失败/错误/跳过0 |

关键新用例：十用户两轮仅装载/构建一次；授权撤销不重建且查询/标题/邻块/计数为空；隐藏最高分不挤占可读 TopK；调用方过滤不能扩权；十并发冷请求只构建一次；新模型不修改旧读者；刷新失败保留原对象但向新请求报告失败；409重试整份快照；空库共享；内部 token/停用身份/失效 execution 拒绝；502块分页为500+2，跨页发布后旧revision被拒绝。

命令从 agent/ 执行 `python -m pytest ../toolset/tests/test_shared_lexical.py ../toolset/tests/test_publication_snapshot.py ../toolset/tests/test_search_tool.py ../toolset/tests/test_english_analyzer.py -q`，指定 D盘 basetemp/cache/log。从 backend/ 执行 `mvn -Djavaqa.build.directory=D:/javaqa-runtime/BM25-SHARED-20261030-V1/build -Dtest=PersistenceIntegrationTest,AsyncJobsTest,SpaceAccessTest,EvidenceAuthorizationTest test`；其中没有匹配到 SpaceAccessTest，未把它计作执行通过。完整参数和原始 XML/日志保存在证据中。

首次 Python 结果29通过、1失败、17子断言通过：四文档夹具中检索词出现在一半文档，BM25 IDF为0，不能断言隐藏文档分数最高。增加第五份无关文档修正夹具，随后36通过；最后补计数兼容性断言后再次36通过。失败日志保留。首次 Java（增加分页测试前）19通过，最终26通过，均保留，不合并算为45个独立回归。

## 当前边界

本版修正源码并完成相关回归，没有部署到保留的旧冻结运行进程，没有重跑真实 MySQL/Milvus/模型链路、全后端回归或 JMeter。因此没有新的延迟、吞吐、P95恢复或容量接受结论；12.092秒历史分数不改写。Java SQL在H2集成测试执行，不能称为本轮真实MySQL验收。部署需使用同一版Java和Python，不能仅切Python指向缺少新内部接口的旧Java。

编译、临时目录和原始日志在 D:/javaqa-runtime/BM25-SHARED-20261030-V1/。台账只收录小型日志、测试 XML 和本次相关源码快照；模型、数据库、密钥不入归档。未提交、合并或推送。方案与学习说明随本版一并保存。
