# 配置与复现

1. 复制 `deploy/department-access.example.json` 到私有运行目录，填写真实站点、启用用户ID、RAG/raws空间ID。原文档已确认RAG=1867781，raws尚无已验证ID；占位符会使启动失败，不能直接使用示例。主管只能由受信运维配置，不能按用户名猜角色。
2. Java设置 `DEPARTMENT_ACCESS_FILE` 指向该文件；Java、Python均设置 `QUESTION_TOPK_CACHE_ENABLED=true`，并使用同一独立Redis实例配置。Python设置 `QUESTION_CACHE_EPOCH=question-top5-corpus-config-v1`，配置变化必须轮换。
3. 模拟器设置 `SIMULATOR_SIMILARITY_GROUPS_FILE` 为仓库 `scripts/performance/fixtures/question-similarity.en.v1.json` 绝对路径。Java/Python仍需 `PERFORMANCE_TEST_ENABLED=true`、loopback绑定、原有内部token、执行句柄、会话和CSRF；生成模拟器仍是3–4秒。
4. 正常登录、创建各自chat后，调用原有 `POST /api/performance/ask`，`weight_mode=fast,top_k=5`。先问 `What is the review deadline?` 填充，再问 `When must the review be completed?`。该固定fixture并不承诺真实RAG库包含评审资料：真实数据接入时须用已确认有TopK的问题对替换标签，不要把fixture测试当真实数据基线。
5. 查看 `observation.counts`：`question_cache.candidates/miss/hit/writes/invalidated/errors/retrieval_skipped/rerank_skipped`，以及 `question_cache.lookup/select` span。命中没有 `phase.tool`，仍有 `phase.generation/release`。只有实际检索才产生reranker推理计数。

内部Java接口为 `POST /internal/python/question-cache/list|get|put`，需内部token与live execution ID/token；body含user_id、SHA256 contract，get增加ID，put增加entry。等级和空间由Java写入，不能由请求赋予。list只返回元数据；get才返回完整证据并重新校验角色/部门；所有模拟答案仍不进入业务数据库和Redis。

回归命令（Windows项目已有`.venv`）：

```powershell
cd agent
..\.venv\Scripts\python.exe -m pytest -q
cd ..
.\.venv\Scripts\python.exe -m pytest agent/tests/integration/test_performance_api.py agent/tests/unit/test_question_topk_cache.py infrastructure/model_simulator/tests -q
cd backend
mvn test
```

本版本只做模拟契约验证，没有正式JMeter容量成绩。Redis测试使用受控mock；真实Redis Lua联调、跨进程端到端、模型语义准确率、浏览器及长期稳定性尚未验收。
