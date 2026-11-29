# 本地 Confluence 空间授权

> 2026-10-28 当前运行契约：用户角色→空间权限由 Java 内存维护，授权事务提交或受保护 permissions-changed 信号刷新；文档更新独立。企业召回内容允许新旧混合，不在模型/返回/Reader/Memory 边界重读正文校验 hash/version；附件及显式历史策略保持原检查。身份、execution、空间过滤仍保留。具体实现、维护和测试见 docs/optimizations/PIPELINE-20261028-V2/。本文更早的相反描述作为旧设计记录，以本段为准。

## 2026-10-27 当前调整：Java 按 space ID 决策

员工读取所属空间内全部有效文件；主管获取公司全部已知空间 ID 后仍通过同一空间过滤，不使用无限制查询。Python 准备阶段调用 Java `/internal/python/access/search-scope`，仅查询元数据；旧索引无真实 space_id 字段，因此 Java 将空间范围解析成 doc_id 查询集合，不创建逐文件授权。

Python 不再在检索前逐份读取全部正文。召回候选、模型调用、Reader/Memory 和返回前仍检查当前 Java 授权及实际来源版本/hash；标题/日期缩小查询改用内存 BM25 标题元数据。问题缓存 `space-id-v2` 也由 Java 按当前空间和来源元数据过滤，取消原提问者等级比较。按用户要求本轮只实施、不测试；见 [结果与部署说明](../optimizations/JAVA-SPACE-SCOPE-20261027-V1/results.md)。下方的初始化和同步流程仍适用。

2026-10-25。默认策略为 `confluence_space_local`：本应用按本地用户/site/space 的 read 授权访问已同步文档，不在问答期间查询 Confluence 原生逐页权限。页面限制、组继承和实时源站 ACL 同步不在首版范围内。

## 运行与数据

Java `app_space_grants` 保存显式用户空间授权；`app_document_sources` 保存实际 site、数字 space_id、当前版本/hash、有效状态和同步代次。旧 `app_document_grants` 和历史迁移保留，不自动转换成整个空间授权，也不再用于新 Confluence 授权。没有通配用户授权或管理员绕过。

`POST /internal/python/access` 仍需内部读取密钥及当前执行句柄，返回 `policy`、`allowed_doc_ids`、`sources` 和当前 role。`sources` 每项包含 site、space_id、source_version、content_hash。Python 逐次检查本地快照与 Java 当前映射匹配；不共享数据库，不缓存正向授权，不读取原生凭据。未知策略/映射、变更的空间/版本/hash、禁用用户和失效执行均失败关闭。

工具证据、模型调用、reranker 实际取得推理锁后、结果释放、Reader 和 Memory 均继续复核。已保存快照仍按原本的身份/owner/visibility 规则浏览；聊天附件继续使用 owner、scope、expiry、review 及版本契约，与空间授权无关。

这不是完整 Confluence ACL 镜像。源站上尚未同步的移动、删除或权限变化不会立即反映到本地；本地空间撤权可直接修改授权表，不依赖内容变更。

## 初始化

后端配置独立的 `BACKEND_CATALOG_TOKEN`（至少 32 字符），维护命令同时需要 `BACKEND_INTERNAL_TOKEN` 和该发布密钥；仅普通读取密钥不能修改授权或映射。密钥保存在 ignored 的组件环境/私有发布环境中，不写进命令参数或 Git。普通 Agent 读取不需要发布密钥。

准备 ignored JSON，例如：

```json
{"grants":[{"user_id":"alice","site":"example.atlassian.net","space_id":"101","can_read":true}]}
```

```powershell
.\.venv\Scripts\python.exe scripts/source_access.py --env-file backend/.env grants --file artifacts/local-space-grants.json
.\.venv\Scripts\python.exe scripts/source_access.py --env-file backend/.env sync --documents-dir C:/javaqa-runtime/data/documents --indexes-ready
```

`--indexes-ready` 是对相同快照的向量/关键词索引已完成的明确确认，仅用于初始化或维护。不会推断任何用户授权。site 使用真实 HTTPS 来源主机名，space_id 使用来源 metadata 的实际数字 ID，不能使用显示名称、附件目录名或旧 `document.space` 字符串推断授权。

正常批量入库接入 `pipeline.confluence.catalog.SourceCatalogClient`：准备分块后先 stage（不可检索），完成向量与 JSON 发布、全批 BM25 刷新后，再 commit。直接调用单文档发布接口只 stage，仍需协调器完成索引后提交，不能提前激活。

## 移动、更新与撤权

stage 总是将对应映射停用，并签发新的同步 token。commit 只接受当前代次且仍停用的映射；旧任务不能重新激活较新的移动或更新。失败的索引发布不提交。内容与数据库映射有任何不一致时，Python 也会拒绝模型使用。

移动同步成功后，文档只有新空间授权能读取。同步中的来源或缺少归属的来源不可读。删除/隔离快照由当前 JSON 状态拒绝；维护工具也可停用映射并使旧代次失效：

```powershell
.\.venv\Scripts\python.exe scripts/source_access.py --env-file backend/.env deactivate --doc-id DOCUMENT_ID
```

撤销用户空间授权使用相同 grants 命令，把 `can_read` 改为 false。每个边界读取当前数据库，因此在途生成期间撤权会阻止释放；不会通过另一用户、其他站点或旧文档授权绕过。

## 测试与性能口径

JMeter manifest、summary 和响应均记录 `access_policy=confluence_space_local`，默认 Fast。问答观测中原生权限 HTTP 应为 0；仍保留 `space.local_sources`、Java 回调、来源哈希、reranker 等计时。

新模式与历史实时原生权限模式的授权语义不同，环境标识分开；历史报告不改写。只能在相同策略下声称实现优化收益。当前空间模式的基线计划见 [space-local 计划](../testing/performance/space-local-20261025-plan.md)。
