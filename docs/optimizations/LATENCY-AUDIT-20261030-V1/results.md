# 历史 P95 回退诊断，2026-10-30

结论：确认在线检索退化，尚未证明 MQ 是直接原因。没有修改业务代码或执行新的负载测试。

## 1. 可核对的变化

下表均为成功请求 P95，单位 ms；从历史 summary 和原始 JTL 复核。阶段嵌套且分位点不是同一请求，不能逐列相加。

| 指标 | V4 | V5 候选 | V5 最终 |
| --- | ---: | ---: | ---: |
| 成功数/720 | 682 | 608 | 534 |
| 端到端 | 6441 | 9131 | 12092 |
| Python compute | 2672.271 | 见历史 summary | 8007.873 |
| Embedding 批次计算计数器 | 698.592 | 1693.290 | 2739.244 |
| 重排 predict span | 1083.585 | 2403.456 | 3450.895 |
| BM25 span | 1092.217 | 2144.279 | 2848.804 |
| Milvus span（包括 Java 数据访问） | 619.355 | 682.875 | 669.269 |
| Java 准入等待 | 0 | 0 | 0 |

精确重算值见归档 audit.json，以该文件为准。V4/V5 最终模拟生成 roundtrip P95 分别 3971.268/3971.606ms，最终 release_access P95=8.540ms。主要增长发生在 Python 检索内部，不能归因于最终权限检查或 Java 准入队列。

旧 EMBED-PARALLEL 8/12/16QPS 的 P95=376/469/1159ms，终点是 generation_payload_ready，30员工、每档30秒，无模拟生成；V4/V5 是10员工、4RPS、180秒且有3–4秒模拟生成，模型线程/批参数也有变化。不能将这组旧值直接作为 MQ 前后因果基线。V4 本身已使用 MQ，而 V4 到 V5 最终仍增长 5651ms。

## 2. 在线链路与确定的代码问题

PerformanceOrchestrator 的路径是准入、Python retrieval RPC、生成模拟器、最终检查；没有等待 MQ 任务完成。V4/V5 的 SQL 核对均记录 async_jobs=0，未注入后台任务；这排除了该轮有实际附件/构建任务计算竞争，不排除空闲 MQ 消费和轮询开销。

toolset/backend_data/lexical.py 的缓存键为 user+授权文档集合+构建版本，缓存容量固定8，miss 后读取 Java 数据、分词并重建 BM25。同键并发 miss 也没有构建合并。受控假数据/假 BM25 重放真实 index() 方法：8用户依次访问两轮，16调用/8重建/8命中；10用户两轮，20调用/20重建/0命中。该文件与 V5 最终 source-under-test.zip 字节一致，SHA256=e7e0628a99be0af095da0f003ceaf1152f8de049c1ce4b5bb7f46bfd8e248576。

这是可复现的缓存容量缺陷，尚无历史 hit/miss 计数证明其当时贡献多少。Java 数据 RPC 每次新建 requests.Session，也存在重复建连与数据装载成本；未单独测量。不得把所有模型墙钟增长解释成缓存抖动或纯 GPU 计算回退。

## 3. 因果边界和下一步

历史经历 C 盘耗尽、Docker 恢复、索引存储迁移；V4/V5 不是同环境随机配对。已有 GPU/CPU 采样不支持宣称整机饱和或热降频根因。本版确认位置及缓存缺陷，没有确定全部回退的唯一原因。

下一版首先保留同一实现，补齐缓存与数据 RPC 指标，并在当前健康存储下交错测试 MQ off/on、空后台；之后单独修正 BM25 缓存，保持授权隔离和构建一致性，验证撤权、构建切换、并发重建与内存边界。不放宽 per-user3，不把429算成功，不调用真实生成，不改写旧分数。

证据：D:/javaqa-runtime/LATENCY-AUDIT-20261030-V1/audit.json；历史原始输入为 artifacts/performance/ASYNC-DOCUMENT-20261029-V4/online-preflight/results.jtl、V5/online-preflight/results.jtl、V5/http1-recovered/online-preflight/results.jtl。audit 保存输入 SHA256、逐阶段分布和受控重放结果。没有新容量验收、没有新完整回归或速度改善成绩。
