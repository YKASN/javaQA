# Java业务权威与单次Python计算边界收敛

## 1. 本轮范围
用户最新明确：Java负责身份、空间/附件权限、历史和Memory复用、最终授权、Question/Top5缓存、请求状态/截止/取消/准入/持久化；Python负责embedding/检索/重排/GPU微批、提示词裁剪、生成引用/结构校验及解析索引。Python保留内部身份/上下文和候选模型使用前向Java确认，不重复角色部门规则。Fast暂时只保留一次完整Python计算调用。

## 2. 已有实现与缺口
已有EvidenceAuthorization、MemoryService、QuestionCacheService、PerformanceOrchestrator、Java目录和保存片段Reader，保留并核对。当前Fast新拆prepare/answer两RPC，违背本轮不继续拆碎的要求；Python仍逐条过滤Memory复用，和Java决策重复。企业Reader默认已不按当前hash/version拒绝旧片段，需回归证明；附件和显式历史测试提供者保持校验。

## 3. 实施
Java AnswerOrchestrator以一个lease/绝对deadline执行一次Python完整compute RPC，PythonClient只负责传输；Java ChatService发布/持久化前统一授权。移除不再需要的Fast阶段端点，Python内部FastPipeline恢复单次入口。Java对已筛选Memory加内部java-verified-v1标记，Python只验证内部execution/actor/shape和完整lineage，收集依赖，不自行再次选择哪些Memory保留；模型使用前对完整依赖批量向Java授权，撤权仍阻止模型/发布。

## 4. 验证
Java证据批量、旧版本企业Reader、附件owner/version/hash、Memory撤权、单RPC/lease/deadline/取消和缓存fresh-get；PythonMemory标记不可伪造、模型边界撤权、Fast单次计算、内部双凭证和execution、候选访问检查；GPU队列/公平性定向回归保持。只使用受控模型/本地测试，无真实生成API。不进行容量声称；GPU4因源码漂移source_changed_during_run单独无效归档，旧QPS不能套用新契约。

## 5. 回滚和记录
历史JAVA-BUSINESS版本和CPU/GPU试验不改写。每版新结果和源码摘要归档，不提交环境、数据、权重；需要回退可还原本轮代码/内部标记并同步Java/Python部署。现有服务不在未验证状态热切换，组件独立配置与单机实例约束保留。
