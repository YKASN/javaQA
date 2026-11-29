# 三项功能的统一运行契约

日期：2026-10-30。本文件整理当前代码；本轮实测与限制见 [results.md](results.md)。历史版本仍按原条件解释。

## 1. 实际日常配置

日常入口 Vue 5173 → 单个 Java 8080 → 在线 Agent 8000。MySQL 为原 javaqa/13306；Milvus 权威数据位于 D 盘 javaqa-async-v5-storage。普通组件 .env 未修改。

| 能力 | 本轮核对的普通有效配置 | 含义 |
| --- | --- | --- |
| Java 准入 | MODEL_ADMISSION_ENABLED=true；32 active、16 queued、per-user 3、wait 15s | 当前已启用的在线请求预算 |
| 生成模型网关 | MODEL_GUARD_ENABLED=false；Python MODEL_GATEWAY_ENABLED=false | Redis 请求窗口/Token/RPM 账本与 Resilience4j 供应商保护代码存在，日常未开启 |
| 文档与附件异步 | KB_ASYNC_INDEX_ENABLED=false、ATTACHMENT_ASYNC_PARSE_ENABLED=false、DOCUMENT_MQ_ENABLED=false | 两条队列代码存在，普通路径未切到异步；不能声称日常大文件处理已隔离 |
| Redis 幂等提示 | DOCUMENT_IDEMPOTENCY_REDIS_ENABLED=false | MySQL 条件更新仍是最终防重依据 |
| 上下文/详情/目录/负值缓存 | CHAT_CONTEXT_CACHE_ENABLED、CHAT_DETAIL_CACHE_ENABLED、KNOWLEDGE_METADATA_CACHE_ENABLED、CHAT_NEGATIVE_CACHE_ENABLED 均 false | 普通上下文走有界 SQL |
| Redisson / Bloom | CHAT_REDISSON_ENABLED=false、CHAT_BLOOM_MODE=off | Bloom 仅支持 off/shadow，没有硬拦截能力 |
| 历史保存 | CHAT_HISTORY_MODE=sync、CHAT_HISTORY_ROCKET_ENABLED=false | 普通历史同步落库；async/shadow 要做显式排空迁移 |
| 问题/Top5 缓存 | QUESTION_TOPK_CACHE_ENABLED=false | 与会话上下文缓存独立；普通 Chat 未启用 TopK 缓存 |

未填充项依据 application.yml 默认值解析。D 盘 before.json 保留组件配置摘要与显式值。data-pipeline/.env 不存在、后台计算 18085 未运行，不能只开 Java 异步开关就宣称可用。

## 2. 公共资源如何隔离

| 资源 | 当前契约 | 不能混用的原因 |
| --- | --- | --- |
| 普通 Redis | REDIS_HOST/REDIS_PORT；默认 127.0.0.1:16379；会话 javaqa:chat:v2、文档 javaqa:document-jobs:v3 等前缀 | 内容可丢失/过期，失败回数据库；文档 Redis hit 仍须确认 MySQL |
| 配额 Redis | MODEL_QUOTA_REDIS_*；默认 16380；独立持久卷，AOF、noeviction、epoch、恢复保护 | 不可作为淘汰缓存；超时 UNKNOWN 保留占额，故障拒绝新支出 |
| 旧异步实验 Redis | 原有 javaqa-async-document-v3-redis 映射 26379 | 不是普通默认 16379，更不是配额 16380；不能因容器存在就声称 Java 已连接 |
| RocketMQ Proxy | 两类传输默认均 127.0.0.1:28081，可独立显式覆盖 | 同 Broker 可以复用，Topic/group/消费者与持久表隔离 |
| 文档 Topic/group | javaqa_kb_index_v3 / javaqa_attachment_parse_v3；javaqa_async_v3_kb / _attachment | 两类计算各有消费通道，不能互认消息 schema |
| 历史 Topic/group | javaqa_chat_history_v2 / javaqa_chat_history_v2 | 历史投影不能进入文档计算队列 |
| 线程与进程 | 文档 consumer/delivery/heartbeat、chatMaintenanceScheduler、model-provider/control、在线 Agent 与独立后台 compute | 分池/分进程限制堆积，仍共享本机 CPU/内存/磁盘，不能据此声称零性能干扰 |

本轮订阅恢复只处理 receive 传输失败：淘汰旧订阅、2s 退避、有界异步关闭。历史最多两个退休客户端；空轮询不重建，投影事务失败不 ACK、不重建健康订阅。没有新增供应商 POST 自动重放。

## 3. 数据一致性和授权边界

| 变化 | 负责的版本/规则 | 对其他功能的影响 |
| --- | --- | --- |
| 文档索引发布 | job/resource_seq、lease/fence；Java 写并校验 build，MySQL 条件事务切 active pointer | 同事务更新 corpus revision 与 catalog_version，使共享 BM25 和目录缓存感知变化；保留旧完整 build |
| 员工空间变化 | Java 空间集合，事务提交后 permissionsChanged | 不重建全局 BM25；查询/metadata/邻块先按当前范围过滤，再 TopK；缓存不提供权限 |
| 历史追加/截断 | chat revision、content_version、detail_version，afterCommit 更新窗口 | 不改语料或空间权限；旧缓存 key 不能遮住新消息 |
| 历史异步投影 | MySQL journal+outbox 先耐久提交，事件 offset、唯一键、inbox 幂等和有界读修复 | MQ 传递通知而非唯一数据副本；“异步落库”并非先写 Redis 等待 MQ 才有耐久性 |
| 本轮历史复用 | java-history-text-v1，只带当前拥有会话的 user/assistant 文本 | 不加载旧摘要、来源或附件元数据；当前身份/会话归属/执行状态仍校验 |
| 新检索/显式附件读取/发布 | Java 当前身份与 site+space；附件 owner、scope/chat、expiry、version/hash/AAD | 企业正文版本容忍；不能把纯文本历史变成新回答证据 |
| 模型调用 | 在线准入覆盖一次完整 Python 计算；网关覆盖每次供应商 HTTP attempt | 本地 Embedding/重排并不扣生成供应商 Token；二者并发预算独立 |

Redis 幂等是加速提示，防重复发布的依据是 MySQL 状态/唯一约束/条件更新与向量 build 隔离。允许消息重投，不能宣传为 MQ exactly-once 或绝不执行重复计算。

模型拒绝/降级采用明确错误：429 为速率/并发/额度拒绝，503 为依赖/恢复/熔断，504 为截止；均不能记作成功吞吐。SSE 建连后通过错误帧报告。生成失败不能用旧答案或模拟文本冒充成功。网关当前缓冲完整响应，不能声称实现了供应商首 token 实时转发。

## 4. 启用、停止与恢复顺序

1. **普通运行**：沿用组件 .env；scripts/stop.ps1 验证 supervisor 后停止当前应用树，scripts/start.ps1 从源码启动。编译、日志、temp 使用 D:/javaqa-runtime/javaQA-daily。基础设施单独管理。
2. **启用文档异步前**：按 [异步运行手册](../ASYNC-DOCUMENT-20261029-V3/runbook.md)配置同一原生 MQ 的专用 Topic/group；填写独立 data-pipeline/.env 与 Java 匹配 token、模型路径/维度，用 scripts/async_compute_service.py 启动独立 18085 CPU 计算服务，再开对应 workflow 与 DOCUMENT_MQ_ENABLED。不要挤进在线 Agent 8000，也不要复制供应商生成 key 给 compute。
3. **启用模型保护前**：按 [网关运行手册](../MODEL-GUARD-20261029-IMPL1/runbook.md)配置独立持久配额 Redis、Java provider/key、模型白名单、真实账号额度、输出计量和供应商执行期限；Java/Python 网关 token 匹配，准入保持开启。启动器会强制 Python 网关、清掉供应商 key。不能从本地 timeout 猜供应商最大执行期限。
4. **启用会话缓存前**：先验证普通 Redis 与所选超时配置；从独立开关开始。N 轮需显式 CHAT_CONTEXT_WINDOW_MODE=rounds；默认是最近 24 条消息，不能称默认最近 24 轮。Bloom 只作影子观测。历史 sync→async 不得直接全库切开关，须按 [历史运行手册](../CHAT-CONTEXT-CACHE-20261029-V2/runbook.md)审计和排空迁移。
5. **停止接收后排空**：文档关接收开关不应同时关掉仍有 pending 的 MQ/compute；历史保留 journal/outbox/inbox；配额保留 UNKNOWN 与完整 AOF。任何恢复都不能清键“退款”、删除 build 或切回 C 盘索引备份。

三类开关全部开启的混合工作负载尚未验收。先建立相同源码、真实 MySQL/语料/模型的基线，再做隔离功能和故障检查，最后用 JMeter、独立员工、3–4s 模拟生成比较在线 goodput/成功 P95 与后台完成延迟。全过程保留身份/空间检查，不持久化模拟答案。

## 5. 就绪检查的实际含义

Java /ready 当前只检查 MySQL 用户表；Agent /ready 的 retrieval_ready 表示初始化，不是实时 Milvus 探活。本轮已观察到两者 200 而向量依赖不可达，所以必须另查 Milvus healthz 和 Java SDK 的授权向量查询。不能把三个 HTTP 200 写成整条检索链路可用。
