# V4 验收结果：环境恢复通过，在线入场门槛失败

## 1. 结论

2026-10-29，按用户要求启动本项目的四个 Docker 依赖容器：Milvus、etcd、MinIO 和异步任务 Redis。最终均运行，Redis PING=PONG、Milvus health HTTP=200。MySQL 13306 与 RocketMQ Nameserver/Broker/Proxy 继续使用 V3 验证过的原生部署；没有宣称它们已经容器化。未启动其他 checkout 的旧容器，未重置或删除数据。

重启后的真实文档/附件链路、Broker 重启和有效数据库连接故障恢复通过。但 **4 RPS 在线入场预检失败**，所以没有升级到混合负载、配对三轮或30分钟持续容量验收。普通配置的异步接受开关仍默认关闭，没有提交、合并或推送。

## 2. 环境、源码与数据

固定 Java JAR 沿用 V3：SHA-256 `46b41782c2a4e229c6fac962edd4366b709711bfa4c84b5326c75d71a47bbde2`。JAR 保存在 V3 不可覆盖证据归档的 runtime-final.jar 中；本版引用该归档，不用共享工作区中新打包的不同代码替代。

性能服务运行于独立完整代码树，Java 源匹配 V3 JAR，Python 运行契约采用 V3 源码并保存完整依赖代码及本轮工具。498 个文件清单摘要为 `01eacf0444e075207d360f21d72f1df93024d3c05e5c0a190a2c477d7b15a5ee`；JMeter 实际 source_identity 摘要为 `bd6bf73b39e1f5cc269d6b68223e166eab4915cc9e8b893b1fda05eec9f171a1`。两者范围/摘要算法不同，不视为源码漂移；run summary 没有 source_changed_during_run。实际源码 ZIP、清单、JMX/Groovy、工具补充快照和最终修正故障脚本摘要均归档。

旧 real_kb 启动器还需要 H2 离线文件及文档 JSON 前置，因此本版新增 scripts/performance/async_mysql_acceptance.py。它通过原生 MySQL CLI 将原 javaqa 的文档/chunk/catalog 复制到新 schema，Java SDK 只读导出原向量，再由 Java SDK 写入新集合并读回校验；Python 不使用 SQL/Milvus 驱动。旧数据库和原集合未改写。

| 项目 | 本轮实际值 |
| --- | --- |
| 数据副本 | javaqa_async_v4_perf；85 文档、771 lexical chunks、771 Evidence 向量 |
| 向量一致性 | 复制前后 FP32 摘要相同：45bc98a151a584a519e5ba8c5d963a10879f907f1636e283e6baee220c1702f4 |
| 新集合 | javaqa_async_v4_perf_evidence / javaqa_async_v4_perf_sections；Sections 空基线，原 MySQL 结构保留 |
| 身份 | 10 名隔离合成员工、各自 Session/CSRF/私有 Chat；签名 SSO，显式授权真实开发 RAG=1867781 |
| 正式问题 | 既有20条英文问题，固定摘要，重复使用；不是120条低重复协议 |
| 在线预算 | Fast；Java32/queue16/per-user3/wait15s，rerank8、CUDA FP16，query embedding4、CUDA，tool32/pending16 |
| 缓存 | question/Top5、Chat caches关闭；history sync，Bloom off；不恢复数值 reranker score cache |
| 后台 | 两个异步接受开关启用；后台 CPU2、batch8、6GiB；入场测试没有后台任务注入 |
| 生成 | 独立3–4秒模拟器；真实生成0、外部评分0、assistant持久化0 |

完整配置/模型摘要见 configuration.json，语料复制见 corpus-copy.json；凭据、原始正文/附件、模型、运行数据库不进入归档。

## 3. 重启和故障恢复

### 3.1 功能重跑

real-system-1.json：实际开发文档经过两次切块/Embedding/索引发布，各尝试1次，重复提交返回同一个任务；旧构建仍可检索，新请求选择新构建，可见 chunk ID 无重复。真实附件解析成功。小附件接受31ms/完成2062ms；两次构建完成13671/9593ms。这些是功能样本，不是P95或容量成绩。

### 3.2 有效故障样本

infrastructure-3.json 与 corrected-fault-audit.json：

| 情况 | 结果和解释 |
| --- | --- |
| Broker 关闭后接受 | MySQL 中任务为QUEUED；Broker按原存储重启后成功，尝试1次，原件一致 |
| Broker 启动命令到完成 | 约63.94秒；命令到重新领取约63.18秒 |
| MySQL 连接故障 | 用本轮回环代理关闭专属连接；先用Broker屏障保持任务QUEUED，确认端口不可达后再恢复；恢复后约7.5秒成功 |
| 数据库时序核验 | 任务接受时间 < 断连 < 确认不可达 < 代理恢复 < attempt.started_at < 完成；以MySQL实际时间戳再次断言 |
| 故障后的积压 | 两类 pending_count=0、pending_bytes=0 |

没有停止共用 MySQL 进程，不能把代理断连说成 mysqld 重启、事务崩溃或磁盘恢复验收。Broker 的 startup 日志只有秒精度，不能据此精确判定“服务健康后60秒重新推进”；本版不宣布该60秒目标通过。命令到完成64秒也不能当作满足60秒目标。

### 3.3 保留的失败和排除

- infrastructure-1 的数据库布尔结果不纳入通过：权威 attempt.finished_at 早于代理停止，说明任务断连前就已完成。原JSON/日志保留，excluded-samples.json和SQL时间审计解释排除原因。
- infrastructure-2 增加排队屏障后，Windows taskkill返回和端口实际关闭之间的短暂时间导致即时断言失败，清理又尝试停止已退出进程。保留失败日志；修正为等待端口确认不可达、允许“进程已不存在”的安全清理，并保证异常时恢复Broker。
- 第二次中断时已接受的输入未丢失；恢复本项目Broker后由outbox继续完成，after-interrupted-fault-status.json确认额度归零。没有删任务或改成SUCCEEDED来修补结果。
- 最终第三次补测使用修正后的脚本，另外保存精确源码和摘要。第一次脚本未单独冻结，不补造其原始源码指纹；原始时序与报告保留。三次记录均不覆盖。

## 4. 正式 JMeter 入场预检

正式入口为冻结树中的 scripts/performance/jmeter/run.py，JMeter 5.6.3，无真实生成调用。新 MySQL 工具执行复制、普通签名登录、3次外部真实预热，再调用该入口。参数：10个独立身份、arrival、4 RPS、180秒、drain65秒、warmup0、Fast、max-p95-ms15000，拒绝豁免关闭。实际720次正式请求，等于4.0次/计划秒；每员工72次，原始时间线和JTL另存。

| 指标 | 实际结果 |
| --- | --- |
| 成功 | 682/720，94.722% |
| 429 | 36，全部 model_user_limit，5.0%；保留为失败 |
| 503 | 2，python_service_unavailable，0.278% |
| 全部请求失败率 | 38/720，5.278% |
| 成功端到端 P95 / P99 | 6441 / 7463 ms |
| 全部请求 P95 | 6439 ms；包含快速拒绝，不能代替成功样本 |
| 正式门禁 | failed_or_empty_context_probes；runner退出1 |
| 源码/负载有效性 | 未出现源码漂移、无效模拟器或身份/时钟门禁失败 |

尽管成功P95小于15秒，原计划同时要求正常负载零拒绝、零非预期错误，故入场失败。没有使用allow-admission-rejections把本轮改成通过，也没有把速率降到其他值后继续沿用4 RPS结论。

Java遥测（包含3次预热）：admission active_peak=30、per_user_inflight_peak=3、queued_peak=0；36次拒绝计数与JTL一致。Python RPC共687次，成功685次，io_eof_or_reset=2，timeout/connect/other均0，最终active=0、deadline timers=0。独立模拟器完成685次、拒绝0；和682次正式成功+3次预热相符。普通用户消息10条、assistant消息0条、后台job0条，证明未持久化模拟答案且没有继续注入更重后台任务。

这表明本版负载碰到每用户并发额度，并发生两次连接EOF/reset；不证明整机CPU、GPU或Java32总预算饱和。连接复用/服务端keepalive是后续诊断方向，尚未定位为已证实根因。不能在本版直接放宽per-user3或修改传输参数后复用该成绩。

## 5. 未执行与后续门槛

按预案停止升级，未执行三轮180秒配对、30分钟稳态/突发/热点完整矩阵、JMeter后台提交/轮询吞吐轨道、50MiB/OCR全格式容量、答案质量或人工浏览器验收。不存在可计算的混合负载增幅，也没有本版QPS提升结论。

下一版先分别诊断每用户额度下的真实到达重叠和EOF/reset；如修改参数、工作负载身份数或传输实现，另建计划及可比online-only基线，保留本次失败后再进入混合负载。V3功能通过不被改写成容量通过，V4失败也不回写历史分数。

## 6. 复现、保留和运行状态

原始目录为 artifacts/performance/ASYNC-DOCUMENT-20261029-V4/。docker-health.json、docker-final-health.json保存容器状态；online-preflight/保存JTL、JMX来源源码ZIP、manifest、summary和dashboard；configuration.json、corpus-copy.json、java-final.json、资源采样与模拟器计数保存环境和诊断。

主要命令：

```text
docker start javaqa-baseline-20261025-etcd-1 javaqa-baseline-20261025-minio-1 javaqa-baseline-20261025-standalone-1 javaqa-async-document-v3-redis
powershell -File scripts/migrations/start-local-mysql.ps1
python scripts/testing/async_document_acceptance.py --base-url <私有Java> --document-file <ignored真实输入> --output <新输出>
python scripts/testing/async_infrastructure_acceptance.py --runtime .cache/async-document-v3 --output <新输出>
python scripts/performance/async_mysql_acceptance.py --runtime <新schema/集合的私有配置目录> --source <冻结代码目录> --jar <V3固定JAR> --output <新输出>
```

MySQL schema、集合和输出目录必须全新；configuration.json私有运行文件含凭据，不得复制进证据。不要对已填充副本重复运行初始化工具或通过清空旧数据来复现。源码和JAR恢复需要同时参考V3受保护归档；迁机除业务数据/密钥外必须复制两个版本的archives并核对SHA-256。

四个Docker容器、原生MySQL/RocketMQ保持运行。性能专用Agent/模拟器/Java/计算进程已在最终active=0后停止，释放GPU；故障验收的私有Java28089与计算服务28085恢复健康后保留。普通应用环境未改为性能模式或自动启用异步。
