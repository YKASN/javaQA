# Java业务边界收敛：实现与验证结果

## 1. 已完成

| Java业务后端 | Python计算服务 |
| --- | --- |
| 身份、会话、空间和附件授权；历史/Memory复用；最终发布 | Embedding、混合检索、重排、GPU模型池和微批队列 |
| Question/Top5缓存生命周期、选择后fresh-get与权限复查 | 提示词、裁剪、生成、引用绑定和答案结构校验 |
| 目录元数据、准入、deadline、取消、业务持久化 | 文档解析、切块、索引构建 |

保留已有EvidenceAuthorization、MemoryService、QuestionCacheService、PerformanceOrchestrator和Java目录实现；本版完成契约收敛和回归。

Fast/Thinking/auto统一在一个Java准入名额和绝对截止时间内，调用一次完整Python retrieval/stream计算。不再提供Fast prepare/answer端点，不在传输层重复申请准入。取消或截止可阻止后续事件消费和最终发布。

Java筛选历史/快照后发送内部java-verified-v1标记与完整来源依赖；Python验证actor/chat/execution和完整性，收集依赖，不逐条重新选择可复用历史。候选进入计算和模型使用边界仍向Java批量确认当前权限，标记不能越过撤权检查。Java最终发布再次授权。

企业Reader返回保存的引用片段及其原始metadata，内容更新不触发hash/version拒绝，不补读企业正文。附件仍校验当前所有者、范围、过期、状态及版本/hash。显式注入native/approved_snapshot的历史测试策略保留独立强校验，不进入默认企业路径。

## 2. 验证

- `cd backend; mvn test`：59项通过，0失败/错误。覆盖单次完整调用、一个准入名额、截止/取消、Java证据批量授权、Memory、旧版企业Reader、附件和缓存。
- `cd agent; ../.venv/Scripts/python.exe -m pytest -q`：467通过，1跳过。跳过项为需要独立Redis环境的既有集成测试。模型均受控，未调用真实生成API。
- GPU队列/调度、embedding门禁、reranker并行、启动运行时定向回归：29项通过。此项不证明实际GPU吞吐。
- 初次全量Python回归：455通过、19失败、1跳过，日志保留。修复显式历史策略校验缺口；将过时的正文补读/匹配测试改为验证默认企业无正文读取、返回metadata保留且撤权仍拒绝。检索缓存fixture现在直接提供chunk metadata，避免把读取当前文档当作正确行为。

## 3. 限制与证据

本轮未做JMeter容量测试、真实生成、答案质量评分、浏览器验收或服务热切换。没有QPS提升结论。测试以新代码为准，旧JAVA-BUSINESS-MIGRATION-V2的UNVERIFIED记录与当时两阶段方案保留，不改写其历史。

之前GPU第四轮12QPS试验发生source_changed_during_run，273/360成功、87个已知429，仅记录现场，不构成容量验收。GPU前三轮也未达到12QPS目标。新Java-business-v2计时契约需要后续独立基线，不套用旧CPU/GPU成绩。

实现方案见plan.md，学习与面试说明见learning.md。原始测试日志、源码摘要/快照和命令归档至本版不可变评测记录；未包含环境、凭证、数据库、模型权重或知识库导出。未提交、推送或合并。
