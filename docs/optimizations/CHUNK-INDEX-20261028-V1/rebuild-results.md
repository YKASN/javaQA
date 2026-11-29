# 当前索引重建记录

2026-10-28 已按当前 agent/.env 指定的文档目录重建。85 份文档、771 个 chunk；逐条核对原索引 chunk 正文与本地文档 chunk 完全一致后，才绑定来源元数据。向量全部复用，没有重新 embedding 或调用生成模型。

新向量集合为 `javaqa_chunks_20261028_v1`，771 条记录均验证通过；原集合 `javaqa_baseline_20261025` 保留。BM25 重建到 `.cache/chunk-rebuild-20261028-v1/bm25.pkl`，771 条均有 content_hash、source_version 和 locator。当前 agent/.env 已切换这两个新索引；未重启应用服务，已有进程须重启后采用新配置。历史性能 runtime.json 不修改，未来压测须明确采用新索引配置，不应直接沿用历史集合名。

验证：向量字段与正文/向量指纹比对通过（忽略读取时间戳 read_at），BM25 检索返回 5 条、SearchTool 不读取文档的检索探针返回 5 条、真实 Milvus 复用已有向量的近邻探针返回 3 条，均带来源元数据。没有执行完整问答或性能评测。

中途保留三次失败：指纹序列化不支持 numpy.float32；重试重新生成 read_at 导致严格字节指纹不同；近邻探针误用 COSINE，但实际索引为 IP。分别修正序列化、仅排除易变 read_at 和探针 metric，最终通过。第一次探针又生成了一次 BM25，最终 SHA 另存 final-result.json，不覆盖此前 result.json。正式结论以 final-result.json 为准。全过程没有删除旧索引。

回退：将 agent/.env 的集合与 BM25 路径恢复为私有 `agent.env.before` 中相应两项即可。该备份含本地配置，不进入证据归档；原向量与原 BM25 均保留。新增 collection 是应用当前索引，不是历史成绩。
