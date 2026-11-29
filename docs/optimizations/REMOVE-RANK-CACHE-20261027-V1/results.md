# 重排分数缓存移除记录

代码、接口、开关和当前调用链已移除，**未编译、未运行测试或压测**。Java JAR 和应用服务未重建/重启，不宣称运行验收或性能改善。

## 已移除

- Python `rank_score_cache.py` 桥接、`SCORE_CACHE` 上下文和数值分数 key；重排每次直接预测。
- Java `RankScoreCache`、`RankCacheController`、分数缓存运行指标与配置。
- 专用 rank_compare 脚本、rank-trial 工作负载、rank-cache 开关及仅验证已删除缓存的测试定义；模型并发与 GPU 定义保留。

共用 Redis 配置/Compose 改为通用名称，`REDIS_HOST`/`REDIS_PORT` 与 `deploy/compose/redis.yml`。相似问题 Top5 缓存及其 Java 空间权限、内容版本检查保留。性能脚本清理旧录制环境中已删除的开关，不再接受启用分数缓存的参数。

## Redis 数据维护

仅检查本项目 `javaqa-rank-v1-redis-1`，并核对 Compose 所属目录。该容器原先停止；短暂启动检查后恢复停止状态。库中原有 0 个键，因此实际删除 0 个分数键；前后均无 question 键，没有执行 FLUSHDB/FLUSHALL。

清理器仅接受 `javaqa:rank:*` / `javaqa:perf:*` 命名空间内、符合旧 schema/key/scores 结构的字符串键。没有删除其他项目 Redis、问答数据、模型或历史证据。原始维护结果见 `artifacts/performance/remove-rank-cache-20261027-v1/redis-cleanup.json`。

## 留档与使用

版本 `REMOVE-RANK-CACHE-20261027-V1`，前序为未验证的 `JAVA-SPACE-SCOPE-20261027-V1`。保存源码变更、配置示例及说明，0 个模型请求/负载请求，没有新通过分数。旧重排缓存的历史性能报告仍保留，复现旧结果应使用对应归档源码。

需要更新后的 Java/Python 进程才能实际运行移除后的代码。保留问题缓存时使用通用 Redis 连接配置；无需清空 Redis 或重建检索索引。
