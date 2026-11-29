# 运行与实验

配置按重启生效。启动独立缓存：

```powershell
docker compose -p javaqa-rank-v1 -f deploy/compose/rank-cache.yml up -d
```

模型池：`agent/.env` 中 `RERANK_CONCURRENCY=2`，`RERANK_CPU_THREADS=4`。缓存两侧：Python `RERANK_SCORE_CACHE_ENABLED=true`；Java `RANK_CACHE_ENABLED=true`、`RANK_REDIS_HOST=127.0.0.1`、`RANK_REDIS_PORT=16379`、`RANK_CACHE_NAMESPACE=javaqa:rank:v1`。示例文件保留关闭，最终采用与否以结果为准。Redis使用已锁定镜像digest，实际版本7.4.11；64MiB淘汰上限、容器128MiB，无持久卷。

Java `StringRedisTemplate` 写JSON，Lettuce命令100ms/连接200ms，断连拒绝缓冲命令，客户端待处理队列最多32。Redis失败短路2秒；Python内部回调连接200ms/读取500ms，不改变既有来源权限回调。缓存不保存内容、授权和答案，缓存丢失只增加计算。

正式2×2评测，必须选择全新目录：

```powershell
.\.venv\Scripts\python.exe scripts/performance/rank_compare.py --private-runtime .cache/rerank-redis-20261027-v1/matrix-runtime --output artifacts/performance/rerank-redis-20261027-v1
```

内部使用真实知识库 `real_kb.py --workload rank-trial --rounds 1 --employees 30 --admission on --sql-observation on --rerank-threads 4 --rerank-concurrency 1|2 --rank-cache off|on`。JMeter0.75 RPS×120秒、45秒收尾；4组×3轮、组序轮换。每组每轮服务重启、隔离H2和独立缓存namespace，自然从冷缓存开始，不调用FLUSHDB/FLUSHALL。1轮90请求，计划总1080请求，实际以JTL为准。

不与旧8线程/180秒协议直接计算收益。正常Java8执行/16等位/单员工3/15秒保持不变；更改并行只改变Python的重排模型池。Redis/模型池资源应在结果中单列；正常模拟调用仍3–4秒，成功答案不落库。

专项真实Redis回归可设`JAVAQA_TEST_REAL_REDIS=true`后运行`mvn test`；缺省跳过这个真实依赖用例，普通单元回归不需要Docker。故障与无效值按miss，取消/身份失效按拒绝，不能混为同一种降级。
