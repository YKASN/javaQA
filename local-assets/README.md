# Local assets

2026-10-30：由原 `data-persistence/` 改名。此目录保存本地模型和保留的旧输入，不提供业务持久层代码。

- MyBatis/MySQL保存业务记录、正文、结构化块/章节、词法chunk、静态资源和附件加密BLOB。
- Java Milvus SDK负责向量连接、集合、写入、检索和迁移对账；Python只传计算结果与查询向量。
- `toolset/backend_data` 是认证Java RPC客户端；`toolset/runtime_support` 只保留纯计算契约和观测。
- 2026-10-30：BM25 使用进程共享的全量语料内存索引，用户/授权变化不重建，内容 revision 变化才刷新。每次检索与标题/邻块查询按当前 Java 范围过滤；全量词法分页仅供受信内部计算装载，不对员工导出。见 [实现与验证](../docs/optimizations/BM25-SHARED-20261030-V1/results.md)。
- `models/`：当前使用的 Embedding、意图与重排模型权重，运行配置及代码默认路径指向这里；不能作为缓存清理。
- 原 `data/`、`volumes/` 已由用户手动删除。2026-10-30重新从Confluence拉取的输入位于D:/javaqa-runtime/CONFLUENCE-REBUILD-20261030-V1/inputs，业务权威仍在Java/MySQL及当前Java选择的Milvus新集合；不得恢复旧JSON/pickle作为业务存储。
- 已删除仅含 `.pyc` 的旧 `data_persistence/`、`storage/`、`services/`、`tests/`，以及测试缓存和0字节SQLite。历史SQL位于 `docs/archive/migrations/python/`，不被Flyway执行。
- 先前历史证据ZIP已按用户要求清除，不能继续声称这些归档可用。历史结果说明仍保留。

运行、迁移、对账和备份见 [迁移手册](../scripts/migrations/README.md) 与 [本轮结果](../docs/optimizations/JAVA-PERSISTENCE-20261029-V1/results.md)。本地证据不等于已经提交或异地备份，迁移机器时需复制archives并验SHA-256，同时单独备份MySQL、Milvus和加密密钥。
