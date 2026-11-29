# Java统一持久层迁移方案

## 1. 用户最新决策与状态

2026-10-29：先迁移整个Python data-persistence层到Java后端，数据进入数据库，再继续异步解析与索引。MySQL使用Spring Boot集成MyBatis。状态：实施及真实MySQL/Milvus验证完成；详见results.md，没有性能收益结论。此前ASYNC-DOCUMENT-V1保留为规划历史，V2未完成尝试保留日志。

## 2. 存储边界

MySQL保存身份/会话关联业务、Chat/Memory、正文/结构化块/章节/解析结果、词法chunk、加密附件原件、静态资源和迁移记录。Milvus继续作为向量数据库，由Java SDK统一读写，Python无pymilvus连接。Redis仍为Java拥有的可选缓存，不能替代源授权。模型权重与运行日志不属于业务数据库内容；临时解析文件和显式迁移输入允许读取，但不能继续作为持久化权威。

Java使用MyBatis-Spring-Boot-Starter3.0.5（匹配Boot3.5/Java21）、MySQL驱动与独立Flyway迁移。遗留JdbcTemplate业务调用经内部MyBatis绑定参数适配器执行，新增文档/附件/索引有专用Mapper。不把业务和任务分放两个数据库后声称原子性。

## 3. 顺序与准入

1. 保留旧数据与历史迁移。保存当前基线和所有失败日志；现有mvn test原始59项通过，MyBatis手工测试配置首轮失败保留。
2. 新增MySQL profile与独立项目schema；适配H2 MERGE/DDL、长正文类型、布尔值及外键。
3. Java建立文档、chunk、加密BLOB、资源/归档表及双token维护API；普通读取检查当前身份、site/space和execution。附件继续owner/版本/hash/过期约束。
4. Java管理独立Milvus集合、稳定主键及向量查询，Python只发送计算出的向量、保留算法。不可改删旧集合。
5. Python替换所有在线本地SQL/JSON/pickle/Redis/Milvus持久化为Java RPC，纯过滤/观察/模型契约移到runtime_support。BM25从Java授权chunk构建内存读模型，文件只用于显式历史测试或迁移。
6. 提供可重入迁移与对账工具：JSON、旧H2业务库/加密附件、旧SQLite归档及向量迁移；原记录不删不重置，逐批计数/hash核对，未知lineage不激活。
7. 实际隔离MySQL/Milvus集成、权限/执行/附件/检索回归，随后全组件检查；失败保留、修复复测另记。没有本版基线不能声称性能提升。

## 4. 验收

当前产品路径无Python持久层SQL驱动/连接、无正文JSON或BM25 pickle落盘、无Python Milvus/Redis直连；所有数据操作经过Java。MySQL实际启动和迁移通过，文档原内容/块/章节/引用元数据往返一致、附件密文BLOB可解密且不写文件；跨空间/owner/禁用身份/过期execution拒绝；重复迁移不增行，版本竞争拒绝；向量数值和检索可比。不以Mock/H2替代实际数据库结论。不调用真实生成或外部评分。

## 5. 回滚和记录

独立MySQL schema、Milvus集合、端口和卷；旧目录/数据库保留。切换前停止写入并对账；新数据库已有新写入时不能盲退旧副本。代码回滚与数据回滚分开，不DROP历史表。结果另写results.md；所有失败、测试命令/退出码、源快照、模型/数据/配置指纹进入新版本历史与不可覆盖归档，禁止归档密钥/正文/模型/数据库。
