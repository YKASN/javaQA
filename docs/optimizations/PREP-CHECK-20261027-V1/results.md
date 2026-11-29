# 检索前准备检查：单请求定位结果

## 结论

主要开销来自 **Python 在检索前逐份加载全部可读文档 JSON**，并非 reranker 或 Java SQL 已被证明很慢。虽然请求 TopK=5，准备阶段仍加载了当前可读的全部 85 份文档。

只发起一次真实 Fast 性能问答，没有启动 JMeter 或负载循环。走真实 Java/Python、SSO、CSRF、执行和空间/来源校验，缓存关闭，GPU FP16/b20、embedding CPU，生成只用独立模拟器，未保存模拟答案。正常服务启动包含既有检索预加载，不是额外的用户问答测试。

## 单次测量

| 位置 | 次数 | 耗时 ms | 含义 |
| --- | --- | --- | --- |
| guard.prepare | 1 | 331.670 | 完整准备阶段 |
| Java 授权回调 | 2 | 约 53.011 | Python 侧 HTTP 总往返，含响应处理；不能直接当 SQL 执行时间 |
| 本地来源过滤 | 2 | 约 278.102 | 一次空集合、一次 85 份文档 |
| source.load | 85 | 250.891 | 约占准备阶段 75.6% |
| DocumentRepository.load | 85 | 249.013 | 来源加载的具体实现 |
| json.load | 85 | 144.707 | 包含读入和 JSON 解析，约占文档加载 58% |
| 文件文本读取 | 85 | 51.383 | json.load 内部，含 UTF-8 解码，不等于物理磁盘耗时 |
| Path.resolve | 85 | 69.339 | 文档路径规范化与安全边界处理 |
| Windows nt._getfinalpathname | 170 | 45.530 | Path.resolve 内部的系统调用 |
| nt.stat | 174 | 23.750 | 文件属性检查，部分嵌套在路径处理里 |
| confluence_snapshot | 85 | 12.564 | 提取来源身份/版本并计算内容指纹 |

JSON raw_decode 合计约 89.676ms，87 次包含 85 个文件和 2 个 Java 响应；SHA256 本身约 1.408ms，85 次。该样本不支持“hash 计算是主因”的结论。

上述行存在父子包含关系，不能全部相加。cProfile 具有观测开销，单次空载耗时不等于并发 P95。API 全链路约 5.33 秒，其中模拟生成约 3.66 秒；本轮关注准备检查，不做整体速度排名。

## 调用链

```text
AccessGuard.prepare_tool(search_documents)
  ├─ check_dependencies → allowed_documents([])：检查当前身份
  └─ allowed_documents(None)：没有指定候选 doc_ids
       ├─ Java SpaceAccess.access：返回当前全部可读文档及来源元数据
       └─ SourceAccessProvider.filter_local_allowed
            └─ 对 85 个 doc_id 顺序执行：
                 DocumentRepository.load
                   → Path.resolve / 文件属性检查 / open
                   → json.load（完整文档正文和 chunks）
                 confluence_snapshot
                   → 检查 site、space_id、版本和内容 hash
```

源码位置：`agent/agent/service/access_guard.py:78`、`agent/agent/service/permission_service.py:26`、`agent/agent/service/source_access.py:110`、`toolset/tool_layer/document_tools.py:54`、`data-persistence/data_persistence/source_catalog.py:8`。实际 Agent 复用 repository 的 loader，本样本不是每份文档重新构造 repository。

## 与历史慢请求的关系

从已归档的 GPU 第一轮共同负载中读取一个现有慢样本，未重跑负载：prepare=2055.538ms，85 次 source.load 合计 1986.838ms，约占 96.7%；Java 回调两次合计 40.823ms。这与本次都指向全量本地文档加载。

但现有证据不能进一步定量区分：并发时文件缓存、操作系统 I/O、JSON CPU/GIL 竞争、线程调度分别贡献多少；也不能证明某个磁盘或杀毒软件是原因。本次 332ms 不是从 2.06 秒“优化”而来，两次负载条件不同，未修改业务逻辑。

## 后续方向

优先研究准备阶段使用轻量的文档/空间/版本元数据，减少在召回前读取全部正文。召回候选进入 reranker、模型上下文及最终返回前仍须保留当前权限和 hash/version 校验；不能用跨请求正向权限缓存代替。它是后续独立优化假设，本轮没有实施或宣称收益。

原始证据：`artifacts/performance/prep-check-20261027-v1/`，包含单次 observation、数字 cProfile、完成断言、历史样本的数字摘录、配置/脚本指纹。独立台账为 `PREP-CHECK-20261027-V1`；没有复制查询、正文、凭证或数据库。该记录不是正式 JMeter 容量基线。
