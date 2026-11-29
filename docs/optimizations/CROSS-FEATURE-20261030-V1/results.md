# 三项功能统一核验与部署结果

日期：2026-10-30。对应 [计划](plan.md)、[统一运行契约](runbook.md)和[学习说明](learning.md)。三个来源会话分别为“规划文档异步解析与索引”“规划模型调用限流与隔离”“规划会话管理与缓存优化”；核对其近期交付、当前代码、普通配置及真实系统，不按会话各自的旧 JAR 拼接。

## 1. 本轮结论

三项实现处于同一工作区，持久化和授权职责没有发现相互绕过：Java/MyBatis/MySQL 管业务、文档和任务，Java SDK 管 Milvus；Python 只计算及调用 Java；普通缓存可丢失，模型配额账本独立持久化。历史使用最新 java-history-text-v1 纯文本规则。

本轮修复历史 MQ 默认端口和失败订阅恢复两处不一致，补充文档发布对 BM25/目录缓存的交叉回归，统一当前文档入口并重新部署。经用户明确确认，恢复了原有 D 盘索引依赖；当前服务、身份/CSRF、授权 BM25 与向量连通性检查通过。

**这不代表三个功能在日常环境已经全部开启，也不是全开混合负载、吞吐或长期稳定性验收。** 日常只开启 Java 本地准入；文档/附件异步、模型配额网关、会话缓存/Bloom 与 MQ 历史投影仍关闭。一次隔离 Redis 网关请求失败在重跑中未复现，根因未确认。

## 2. 查到的问题与处理

| 核对项 | 发现与处理 | 当前边界 |
| --- | --- | --- |
| MQ 端点 | application.yml 和文档 MQ 已是 28081，ChatHistorySettings record 与 backend/.env.example 还是 18081；统一为 28081 | 允许两种传输各自显式覆盖，不改已填充 .env |
| 订阅恢复 | 文档 V5 已有失败重建，历史消费者会保留失效 reader；历史增加 receive 失败淘汰、2s 退避、有界异步关闭（1线程/1排队、最多2退休客户端） | 正常空轮询不重建；数据库投影失败不 ACK、不误重建；本轮未做真实 Broker 重启验收 |
| 发布与缓存 | 新回归检查 staged build 不改变 corpus revision；发布后 corpus revision 与 catalog_version 均推进，空间集合和聊天事件数不变 | 这里原有逻辑正确，本轮增加验证，没有另造缓存失效机制；向量计算使用替身 |
| 历史规则与文档 | 根 README 仍突出旧来源依赖/摘要规则，文档导航还将异步标成“仅规划”，且缺模型保护入口 | 添加有明确优先级的当前契约和统一导航；保留日期历史，不改旧成绩 |
| Redis 职责 | 缓存/文档幂等与配额不是同一类状态；旧异步 Redis 实际端口26379，也不是普通默认16379或配额16380 | 手册列明实例、namespace、失败放行/拒绝差异，避免误配 |
| 真实依赖 | Milvus/etcd/MinIO 与项目异步 Redis 初始均停止；Milvus exit137，OOMKilled=false，停止原因未确认 | 初次启动被自动审批拒绝；用户明确允许后重核 D 盘挂载，启动同一4容器并验证，没有覆盖数据 |
| 就绪语义 | 依赖停机时 Java/Agent /ready 仍200；真实 Java 向量查询失败 | 手册要求另测依赖和授权向量查询；没有把 /ready 误当全链路验收，也未擅自改变健康端点契约 |

## 3. 本轮实际测试

所有 Maven 输出和 Python 临时目录在 `D:/javaqa-runtime/CROSS-FEATURE-20261030-V1/`；沒有覆盖日常编译目录执行测试。原始日志、Surefire XML 和源码快照保留。

| 阶段 / 证据 | 实际结果 | 说明 |
| --- | --- | --- |
| 首次相关 Java，java-related.log | 43项，42通过/1错误 | 新交叉测试直接读 Spring 事务代理的 data.mapper 字段，得到 null；改为注入 PersistenceMapper。属于测试夹具错误，非线上发布错误 |
| 完整默认 Java，java-full.log | 254项：132通过、122条件跳过，失败/错误0 | 含新增订阅与发布回归；没有将外部 MySQL/MQ/可选 Redis 跳过当通过 |
| Python/启动器，python-related.log | 17通过 | 从 agent 执行 python -m pytest；纯历史6、网关8、启动器3；没有修改 Python 运行代码 |
| 首次真实隔离配额 Redis，java-model-redis.log | 30项：29通过、1失败 | Python→真实 Java HTTP 的 Chat/SSE 用例在第一次 Chat 收到 quota_unavailable；每秒AOF、持久化数值正常，不能据此确定底层根因 |
| 失败单项诊断，java-wire-diagnostic.log | 1通过 | 给测试补充实际 Spring 网关账本的受限数值诊断，无重试/时限/生产策略修改；重跑未复现，未触发诊断输出 |
| 最终真实隔离配额 Redis，java-model-redis-final.log | 30通过，0跳过 | 真实本地 Redis/AOF 与受控 HTTP，含预扣/结算/UNKNOWN、超时/取消、熔断和跨语言网关；不证明真实供应商或长期稳定 |
| 独立普通缓存 Redis，java-cache-redis.log | 9通过，0跳过 | Pipeline/List/TTL、100并发单次构建、陈旧写拒绝、负缓存用户隔离、Redis故障回退及namespace清理；测试容器已移除 |
| 前端 | 无代码改动，未重跑单元/类型/构建 | V2的79测试/类型/构建记录属于V2；本轮重新执行真实前端代理与模块 HTTP 检查，没有视觉验收 |

不相加成一个“171项全系统全部通过”数字：完整默认测试与额外隔离测试是不同条件，失败单项复测也是另一轮。也不将旧 V5 上下文性能成绩用于当前纯文本历史规则。

典型命令（均从对应组件运行）：

```powershell
# backend/
mvn -Djavaqa.build.directory=D:/javaqa-runtime/CROSS-FEATURE-20261030-V1/backend-full test
# 独立进程环境提供 JAVAQA_REDIS_TESTS=true 和 JAVAQA_TEST_PYTHON 后：
mvn -Djavaqa.build.directory=D:/javaqa-runtime/CROSS-FEATURE-20261030-V1/backend-redis-final -Dtest=ModelGuardRedisTest test
# 普通缓存测试由本轮 D 盘 run-cache-tests.py 创建独立临时 Redis、传入 chat.redis.port，finally只移除自己的容器ID。
# agent/，TEMP/TMP/cache_dir/basetemp 均指定本轮D盘目录：
python -m pytest tests/unit/test_plain_history.py tests/unit/test_model_gateway_transport.py ../scripts/performance/tests/test_dev_runtime.py
```

## 4. 实际部署和只读数据验证

通过 scripts/stop.ps1 验证并停止原 supervisor，随后 scripts/dev.py 从普通组件配置启动当前工作区，没有第二个 Java API或独立应用 JAR。当前 launch 为 `launch-20261030-140422-628729`，实际 supervisor 为28092，不使用外层 launcher PID14844作为停止目标。可变指针 `D:/javaqa-runtime/javaQA-daily/runtime-state.json` 已更新；本轮部署收据为D盘 `deployment-state.json`，V2收据未改。

| 项目 | 本轮恢复后结果 |
| --- | --- |
| Vue5173 / Java8080 / Agent8000 | 三者 HTTP200、两后端 ready |
| 身份与CSRF | 未登录读Chat401、缺CSRF登录403、正常开发登录后10个Chat可读 |
| 内部共享读取 | 浏览器Session不能替代内部凭证，403 |
| 普通性能profile | 端点404，未启用 |
| MySQL授权语料 | 85份文档、771词法块；BM25 Top5均在当前scope；同进程共享复用；空scope拒绝且不重建 |
| Java SDK向量连接 | 在授权doc_ids过滤下零向量查询返回5条，仅为连接/过滤路径检查 |
| 当前索引依赖 | 原 javaqa-async-v5-storage 的三个容器及 javaqa-async-document-v3-redis 均 running；bind mount保持D盘 |
| 业务数据与迁移 | 前后85文档/771块/10聊天/10消息一致，Flyway仍为8；无新增迁移 |
| 普通组件配置 | backend/agent/frontend .env与V2私有备份逐份SHA一致 |
| 真实生成 / 外部评分 / 模拟业务消息 | 均0；测试受控provider只作用于隔离夹具 |

初始 `data-check.json` 明确记录 java_milvus_available=false，恢复后 `recovered/data-check.json` 为true；两次都保留，没有覆盖失败。独立BM25诊断进程不能代表在线Agent热度；零向量结果不能代表语义检索质量。

最终工作区快照739文件，SHA-256：`024bafde7882e10df8eb54cdccb97ada5c946d643eb26981c34b86c904a31f0f`。运行代码与启动前快照一致，启动后只有AGENTS.md追加本轮说明；最终源码包/清单另存D盘。记录收尾时一次数据库计数文本比较因Windows重复换行触发断言；保留原文件，按非空行标准化后逐项一致，没有修改数据库来通过比较。

## 5. 当前可用的准确功能表述

1. **文档与附件异步**：实现可选的 RocketMQ 双工作流和独立有界后台计算；Java/MySQL任务/outbox、唯一约束与lease/fence防止重复或过期发布，Redis仅提供幂等提示。默认未开启，尚不能说日常大文件处理已不阻塞在线问答或混合负载零影响。
2. **模型限流与高并发保护**：当前开启Java在线准入；另实现默认关闭的Redis ZSet/Lua请求窗口与Token/RPM预扣、独立持久账本、有界HTTP worker/连接及Resilience4j保护。UNKNOWN保留占额；降级是明确错误，不是伪造成功答案。没有新的高并发可用容量结论。
3. **会话管理与缓存**：实现有界纯文本历史、可选Redis List/Pipeline/Lua窗口、提交后更新、空值缓存和Redisson双检/TTL清理，Bloom仅off/shadow；可选MQ历史投影先提交MySQL journal/outbox。普通配置仍SQL窗口/history sync；不能把“已实现”说成“当前默认全部启用”。

## 6. 证据与剩余工作

当前统一契约解决了配置、数据权威、失效版本、历史规则及运行说明的一致性问题。尚未做三功能全开混合流量、真实MQ故障重启、真实MySQL写竞争、真实模型质量或30分钟稳定性验收；本轮无JMeter成绩与性能收益声明。模型网关首轮quota_unavailable的根因仍待定位，后续验证另开版本，不能以两次重跑通过宣布其已修复。

原始D盘证据目录保存全部成功/失败日志、前后数据计数、组件配置摘要、隔离容器收据、源码与部署状态。`artifacts/performance/CROSS-FEATURE-20261030-V1/`只保存小型可归档证据与最终源码包，不复制数据库、模型、正文或已填充环境。计划/学习/结果/手册一起登记到 [本轮台账](../../testing/performance/history/CROSS-FEATURE-20261030-V1.json)。

其他会话同期按用户授权清理了旧ZIP、部分旧目录和14个停止的测试容器，见 [归档保留变更](../../testing/performance/archive-retention-events/20261030-user-purge.md)及 [后续批次](../../testing/performance/archive-retention-events/20261030-approved-remainder-purge.md)。本轮不把旧归档当作仍然存在；当前V2私有备份、活跃存储及本轮新证据按各自规则保留。新归档仍需迁移/备份并核对SHA，不自动提交、推送或合并。
