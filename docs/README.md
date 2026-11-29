# javaQA documentation

Current integrated contract: [三项功能统一核验](optimizations/CROSS-FEATURE-20261030-V1/results.md)、[实际开关/依赖/恢复](optimizations/CROSS-FEATURE-20261030-V1/runbook.md)、[学习与面试](optimizations/CROSS-FEATURE-20261030-V1/learning.md)。代码已合在同一工作区；启用状态、功能回归、真实链路和容量成绩分开阅读。历史归档现状见 [用户授权清理](testing/performance/archive-retention-events/20261030-user-purge.md)。

Current chat history: [纯问答规则与验证](optimizations/CHAT-HISTORY-TEXT-20261030-V1/results.md)、[学习说明](optimizations/CHAT-HISTORY-TEXT-20261030-V1/learning.md)。旧来源追溯/摘要复用规则已由用户的新要求替代。

Current document workflows: [V5修复与验收边界](optimizations/ASYNC-DOCUMENT-20261029-V5/results.md), [V3实现](optimizations/ASYNC-DOCUMENT-20261029-V3/results.md), [runbook](optimizations/ASYNC-DOCUMENT-20261029-V3/runbook.md), [learning guide](optimizations/ASYNC-DOCUMENT-20261029-V3/learning.md). Default-off; functional infrastructure verification is separate from capacity acceptance.

Current migration: [Java backend](java-backend-migration-20261025.md).

Current product: [README](../README.md), [architecture](access-evidence/access-evidence-architecture.md), [integration](access-evidence/access-evidence-integration.md), [runbook](access-evidence/access-evidence-runbook.md), [cleanup record](feature-cleanup-20261025.md). Research, Topic, Personal Library and administration guides below describe the historical upstream product.

# 项目文档导航

本目录按模块组织跨层文档。组件内部实现仍在各组件的 `docs/` 和 README 中维护。

## 从哪里开始

| 任务 | 入口 |
| --- | --- |
| 了解项目、启动本地服务 | [项目 README](../README.md) |
| 理解身份、来源权限与证据链 | [访问架构](access-evidence/access-evidence-architecture.md) |
| 对接 Web / Agent / Toolset | [当前接入契约](access-evidence/access-evidence-integration.md) |
| 配置隔离环境、复现真实验收 | [运行手册](access-evidence/access-evidence-runbook.md) |
| 企业高并发路线与 Java / Redis / RocketMQ 学习 | [实施与评测计划](optimizations/ENTERPRISE-20261026-V1/plan.md)、[学习与面试说明](optimizations/ENTERPRISE-20261026-V1/learning.md)、[Java 路线图](java-backend-roadmap.md) |
| 三项功能统一状态与运行契约 | [本轮结果](optimizations/CROSS-FEATURE-20261030-V1/results.md)、[统一运行手册](optimizations/CROSS-FEATURE-20261030-V1/runbook.md)、[学习说明](optimizations/CROSS-FEATURE-20261030-V1/learning.md) |
| 文档异步解析与索引更新 | [V3实现](optimizations/ASYNC-DOCUMENT-20261029-V3/results.md)、[V5修复](optimizations/ASYNC-DOCUMENT-20261029-V5/results.md)；[V1规划存档](optimizations/ASYNC-DOCUMENT-20261029-V1/plan.md) |
| 模型速率/配额、隔离与熔断 | [实现与运行](optimizations/MODEL-GUARD-20261029-IMPL1/runbook.md)、[V2修复与测试](optimizations/MODEL-GUARD-20261029-V2/results.md)、[学习说明](optimizations/MODEL-GUARD-20261029-IMPL1/learning.md) |
| Java + MyBatis 持久层迁移 | [实施计划](optimizations/JAVA-PERSISTENCE-20261029-V1/plan.md)、[验证结果](optimizations/JAVA-PERSISTENCE-20261029-V1/results.md)、[学习说明](optimizations/JAVA-PERSISTENCE-20261029-V1/learning.md)、[运行与迁移](../scripts/migrations/README.md) |
| 多轮会话、Redis 缓存与 MQ 历史投影 | [V2实现与验证](optimizations/CHAT-CONTEXT-CACHE-20261029-V2/results.md)、[运行/回滚](optimizations/CHAT-CONTEXT-CACHE-20261029-V2/runbook.md)、[学习说明](optimizations/CHAT-CONTEXT-CACHE-20261029-V2/learning.md)；[V3 MySQL预热对照](optimizations/CHAT-CONTEXT-CACHE-20261029-V3/results.md)、[V4成本诊断](optimizations/CHAT-CONTEXT-CACHE-20261029-V4/results.md)、[V5组合优化与250ms受控结果](optimizations/CHAT-CONTEXT-CACHE-20261029-V5/results.md)、[V5学习/面试](optimizations/CHAT-CONTEXT-CACHE-20261029-V5/learning.md)；[V1规划存档](optimizations/CHAT-CONTEXT-CACHE-20261029-V1/plan.md) |
| 多员工与突发流量评测设施 E0 | [实施方案](optimizations/ENTERPRISE-E0-20261026-V1/plan.md)、[实际结果](optimizations/ENTERPRISE-E0-20261026-V1/results.md)、[已实现流程与面试稿](optimizations/ENTERPRISE-E0-20261026-V1/implementation-walkthrough.md) |
| 现有真实数据的多员工性能基线 | [真实基线结果](optimizations/ENTERPRISE-REAL-20261026-V1/results.md)、[面试复述](optimizations/ENTERPRISE-REAL-20261026-V1/learning-results.md)、[方案](optimizations/ENTERPRISE-REAL-20261026-V1/plan.md) |
| Java有界准入与过载治理 | [真实对照结果](optimizations/JAVA-ADMISSION-20261026-V1/results.md)、[学习/面试稿](optimizations/JAVA-ADMISSION-20261026-V1/learning-results.md)、[本机参数](optimizations/JAVA-ADMISSION-20261026-V1/runtime-profile.json) |
| 查阅验收结果与未完成事项 | [测试与验收](testing/README.md) |

## 模块目录

| 目录 | 内容 |
| --- | --- |
| [access-evidence](access-evidence/README.md) | 当前跨层访问架构、接口契约、运行手册与权限演示 |
| [data-pipeline](data-pipeline/README.md) | 解析、表格/OCR、索引契约与来源同步记录 |
| [data-persistence](data-persistence/README.md) | 持久化职责、优化记录及组件入口 |
| [knowledge-navigation](knowledge-navigation/README.md) | Section / Wiki 导航设计、接入边界与历史实现报告 |
| [personal-library](personal-library/README.md) | 个人库运维、部署、人工验收与实现记录 |
| [memory-context-plan](memory-context-plan/README.md) | Memory 分单元施工计划、契约及测试夹具 |
| [scaling](scaling/README.md) | 多实例、Redis 共享会话、配额与事件续传实现、部署及容量验证缺口 |
| [testing](testing/README.md) | 整合交接、回答质量、UI 复测与历史修复证据 |
| [archive/q1](archive/q1/README.md) | 2026 年 7 月 Q1 历史需求与 API 规格 |

## 阅读和维护约定

- 当前身份、权限、来源范围、接口和运行配置以访问与证据模块为跨层入口；模块专项契约补充其细节。日期报告只证明报告所述版本和环境，不自动代表当前分支已验收。
- 历史规格、实施计划、测试模板和实际测试结果分开阅读。运行成功、机器质量、人审及重复稳定性分别记录，未填写的验收表不算通过。
- 新文档放入对应模块，并同步模块索引；只有跨模块导航保留在本目录根部。通用契约使用稳定文件名，单次报告保留日期和环境说明。
- 移动文件时同步相对链接、根 README、AGENTS 与组件引用。Memory 夹具仍在原路径，由前端契约测试直接读取。
- 历史分数、失败记录和本机证据路径保持原意。凭据、源站导出、数据库及模型文件不进入文档目录。

本次目录整理迁移了 26 份原根目录文档，保留原文件名。原 `docs/<文件名>` 现在位于上表对应模块；其中 PR63 交接移至 `testing/integration/`，Fast 评测移至 `testing/quality/`，网页复测移至 `testing/ui/`。
