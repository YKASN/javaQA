# 完整业务职责迁移结果

日期：2026-10-28。状态：**源码迁移完成；UNVERIFIED：未编译、未运行测试、未部署、无新性能成绩**。

## 1. 当前职责

| Java 业务后端 | Python 计算服务 |
| --- | --- |
| 身份、会话、CSRF、Chat 状态、execution、持久化 | 计算使用前向 Java 咨询当前身份/执行/空间权限 |
| SpaceAccess、证据业务授权、Reader、Memory 复用 | 证据依赖收集、上下文裁剪、提示词与答案引用绑定 |
| 文档目录元数据、空间过滤统计 | 按 ID 读取请求的正文、文档解析、切块和索引构建 |
| Fast prepare→授权→answer→发布，统一 lease/deadline | Fast 无状态 prepare 和 answer 计算阶段 |
| 问题缓存 list/select/fresh-get/put、epoch 和 TTL | 接受 Java 提供的缓存片段并验证计算输入，不管理缓存 |
| 独立模拟器选择/生成、性能业务流程 | 实际检索、Embedding、重排、GPU/线程资源预算 |
| Thinking/auto 外围准入、执行、发布、持久化 | Thinking/auto 模型与工具的有界推理循环 |

“全部迁移”指此前约定的业务职责全部收回 Java，并非把模型算法重写成 Java。没有新增集群、RocketMQ、数值重排分数缓存或其他产品功能。

## 2. 实际改动

1. 目录增加 title/source_url/space_label/doc_type/last_updated 可空字段，保留旧表。Java 查询始终限定 active + site/space；管理员无源绕过。旧目录标题缺失时用 doc_id 作为显示标签，其他元数据可空。发布器附带现有展示元数据，不新增正文扫描或自动授权。
2. Java AnswerOrchestrator 在一个准入名额与共享绝对 deadline 内推进 Fast 的 /api/internal/fast/prepare 和 /fast/answer。准备终止不生成；阶段间重新检查 execution 和 Java 证据授权；最终发布仍走 ChatService 的引用绑定、当前授权与持久化检查。
3. Python FastPipeline 共用原算法实现，支持 prepare-only 与 supplied prepared evidence；不新增跨请求 prepared 状态。新端点保留双服务凭证、可信用户和 execution handle；模型使用前仍向 Java 检查。附件上下文、ContextVars 和 finally 清理继续保留。
4. Java QuestionCacheService 管理缓存契约和生命周期，复用已有 Redis TTL/空间授权。选择后 fresh get；畸形缓存优先判 miss，若计算阶段拒绝缓存输入则在相同 deadline 内重新执行当前授权的真实检索，记录 cache_invalidated。没有旧服务回退或额外模型生成调用。
5. Java PerformanceOrchestrator 管理一次完整性能请求，Java SimulatorClient 只允许显式 loopback 性能模式调用独立模拟器；校验 request_id/TopK 数量及 Python 标准化摘要/延迟字段。生成后再授权；模拟答案不写入 Chat/Memory，也不复制到性能返回值。准备模式禁用缓存且不调用模拟器。
6. Python 性能端点只返回证据/数值观察或序列化生成载荷摘要。Python 的缓存业务桥接文件删除；旧 Python /performance/ask、/evidence/check、目录列表，以及内部 question-cache 回调以 410 明确退役。按文档 ID 读取正文仍是计算能力。
7. JMeter 计时改为 timing_contract=java-business-v2：python_compute_ms 是 Python 计算，java_python_rpc_ms/java_remote_call_ms 是计算 RPC，Java 全流程另计。不借 agent_total_ms 表示新含义。JTL 导出契约，分析拒绝混合契约；计划/manifest 契约更新，旧 baseline 不能直接比较。生成的 JMX 已更新，但没有执行 JMeter。

## 3. 验证与限制

本轮仅进行了源码阅读、引用搜索、修改前快照、源文件编辑和 JMX 文件生成。**没有执行 javac/mvn/pytest、组件构建、服务启动、浏览器测试、真实生成、外部评分或负载测试。** 新增/更新的 Java 阶段编排、模拟器限制、缓存 fresh-get、目录、Python 无状态阶段和 JMeter 混合计时用例均为未运行源码，不能当作 passing 证据。

Java32、队列16、每用户3、等待15秒，以及 Python8路重排/GPU资源配置未改变。Java 的每请求一个业务名额和 Python 的资源名额分别保留。没有更改用户已有组件环境、运行数据库、语料、模型或当前服务。

两阶段 Fast 会额外传输 prepared evidence/images，并再次格式化上下文；大型附件可能增大内存与序列化成本。没有测量是否更快。Thinking/auto 仍由 Python 完成算法循环；不把“业务集中”描述成 Python 零流程代码或零 Java 回调。当前运行服务尚未切换，不能称为已上线。

## 4. 配置与发布

Java/Python 必须同步部署。backend/.env 持有 QUESTION_TOPK_CACHE_ENABLED、QUESTION_CACHE_EPOCH、PERFORMANCE_SIMULATOR_URL、SIMULATOR_TOKEN、PERFORMANCE_PREPARATION_ONLY；可移植默认缓存/性能开关关闭。开发启动器把独立模拟器 token/地址传给 Java；正式 real_kb 启动使用共享隔离配置，现有参数名保持。

无需破坏性数据迁移；Java 启动时添加可空目录列，H2 是当前已选实现，PostgreSQL 仍需按原运维约束另行适配验证。老目录不自动回填正文，正常同步时更新展示元数据。回滚时 Java/Python 同步恢复本轮源码，保留新增列和历史数据。

## 5. 工具失败、保存与后续验收

两次静态文档/清理补丁因上下文或同文件 hunk 顺序被拒绝，均未落盘；读取实际上下文并重排后成功。若干探索路径/Windows 通配符没有匹配，随后使用 rg -g 和实际文件路径；这些不是编译或测试失败。

修改前源码和旧 Python 缓存/性能测试已保存；修改后保存白名单源码 ZIP、源码 SHA-256 和实际 dirty 工作区标识。计划、学习说明、本结果以新 ID 追加到 HISTORY 和不可覆盖 archives。没有覆盖阶段一或旧性能证据，没有提交/推送。跨机器迁移必须复制 ignored archives 并校验台账 SHA-256。

后续运行验证须另建证据版本：backend/mvn test；agent/python -m pytest；受影响 Pipeline 用例及 JMeter 解析/计划回归。随后在真实授权数据、Fast、独立 3–4s 模拟器和相同预算下建立 java-business-v2 的 JMeter 基线。正确性、答案质量、浏览器、稳定性和吞吐分别验收，旧分数不能充当本版证据。
