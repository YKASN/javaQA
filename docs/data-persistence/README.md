# 数据持久化

文档与附件异步任务现在同样由 Java/MyBatis 管理，MySQL 保存 job/outbox、输入和构建指针，Java SDK 写入候选 Milvus 构建后条件发布。两条 RocketMQ 工作流及故障恢复边界见 [ASYNC-DOCUMENT-V3](../optimizations/ASYNC-DOCUMENT-20261029-V3/results.md)。旧构建保留，目前没有自动清理；开关默认关闭。

2026-10-29：当前持久层在 Java 后端，使用 MyBatis/MySQL 与 Java Milvus SDK。Python 旧 SQLite/JSON/Milvus 存储实现已归档，当前通过 `toolset/backend_data/` 的内部 HTTP 客户端访问。当前依据：[迁移结果](../optimizations/JAVA-PERSISTENCE-20261029-V1/results.md)、[运行/迁移手册](../../scripts/migrations/README.md)。较早报告保留原时代和分数，不代表当前存储边界。

[返回文档导航](../README.md)

| 文档 | 性质与用途 |
| --- | --- |
| [组件 README](../../data-persistence/README.md) | 当前组件职责与隔离数据路径入口 |
| [持久化优化报告](data-persistence-optimization-report.md) | 2026-09-30 实施记录及当时验证结果 |
| [访问与证据架构](../access-evidence/access-evidence-architecture.md) | 已保存内容的当前权限、版本与 hash 复核 |
| [运行手册](../access-evidence/access-evidence-runbook.md) | 共享数据库、迁移、Topic 与 Research 路径 |

优化报告是历史实施记录。数据已落盘不代表永久获准使用；未知 lineage 的历史衍生内容仍须隔离。
