# 有界重排并行与 Redis 数值缓存

执行前冻结，2026-10-27。用户明确要求 reranker 允许并行、同时引入 Redis，调整 V3 顺序，先执行本版本，不把阶段准入/MQ作为前置。

已测基线 CAPACITY-20261027-V3A-V1：真实85文档/771向量、30独立员工、Fast、模拟生成3–4秒。0.5 RPS三轮450/450；0.75 RPS积压，成功P95 23.57秒。旧配置串行重排、Torch8线程，本版不据不同线程/负载直接算提升。

实现：单Python内最多4个独立CrossEncoder/tokenizer实例的有界池，候选2实例，进程级Torch线程固定4。缺省仍串行，池等位后重新检查来源。Java通过Spring Data Redis/Lettuce管理缓存，Python仅发送SHA-256 key和数值分数，内部服务token+当前execution+enabled actor校验。读取缓存不缓存授权，来源在缓存前、命中后以及发送/发布边界重新检查。候选/输入/顺序/来源版本hash/模型与tokenizer文件hash/预处理512截断/batch/线程/设备均绑定key。

缓存候选TTL300±30秒，独立loopback Redis、64MiB allkeys-lru、单值≤100个有限分数、JSON字符串，不使用Java对象反序列化。Java命令/连接超时100/200ms；错误短路2秒，Redis失效按miss回到有界池，服务权限失败直接拒绝。无singleflight，无分布式锁，无答案/正文/正向权限缓存。缓存两侧默认关闭，通过显式开关启用。

实验：同一新JAR/源码、真实数据、30员工、Fast、4 Torch线程，四组 serial-off / parallel-off / serial-cache / parallel-cache，每组3轮0.75 RPS×120秒，45秒收尾。按轮次轮换/反转执行组序，服务每组每轮独立启动，缓存使用独立namespace，记录冷启动自然命中率；不声称全暖缓存。原12英文问题仅代表高重复工作负载，低重复和长期稳定尚不能外推。模拟每次成功依旧调用一次3–4秒独立模拟器。

冻结选择标准：未知失败0、来源/版本/取消/模型结果一致性回归通过、预算归零、模拟答案落库0；成功P95较匹配控制下降≥20%，完成量不低于95%，逐轮和合并原始样本同时报告，不能只展示缓存组。并行不能以不受限内存换取速度，计入Python模型池与Redis资源。失败/未达标功能保持可用开关而不默认采用，后续低重复、故障与长期测试另存版本。

验证：单测覆盖并行峰值/资源释放、等待撤权、缓存key敏感维度、坏值/断连/命中与排序一致，Java内部接口鉴权及TTL/有限数值。Java mvn test、Agent全量pytest、受影响toolset/工具回归；不改前端。正式负载只走JMeter。所有失败与中断、新源码/JAR/模型/数据/配置指纹保存到全新输出并用evaluation_history.py归档。不能改历史证据。

回退：RERANK_CONCURRENCY=1、RERANK_SCORE_CACHE_ENABLED=false、RANK_CACHE_ENABLED=false；不删Redis/旧输出，停自己的容器及应用，不改原checkout数据。模型/缓存配置需重启生效，不能热改配置证明同一实验。

官方接口参考：[Spring Data Redis Template](https://docs.spring.io/spring-data/redis/reference/redis/template.html)。依赖跟随当前Boot3.5.16 BOM，本版不升级到文档中的4.x。
