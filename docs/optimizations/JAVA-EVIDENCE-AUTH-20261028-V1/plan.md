# Java 证据授权迁移：第一阶段

日期：2026-10-28。范围：单机、单 Java 实例。状态：实施前计划；本轮沿用不运行测试的约束，交付标记 UNVERIFIED。

## 1. 问题与基线

当前 ChatService.verifyParts、最终发布和 MemoryService.snapshot/compact 通过 PythonClient.verify 调用 Python /evidence/check，Python 再向 Java 查询身份、空间和附件。历史消息逐条重复该过程。基线为本次修改前工作区源码快照及 SHA-256，不使用 Git HEAD 代替大量未提交的实际实现。

这是职责与调用链基线，没有运行耗时或 QPS 基线。旧 JMeter 成绩不作为此次迁移效果。

## 2. 实施顺序

1. 新增 Java EvidenceAuthorization，复用 SpaceAccess 与 AttachmentService。企业文档按去重 doc_ids 批量校验当前 active + site/space；不比较正文版本。附件保留 owner/chat、状态、过期、证据版本及内容 hash 检查。未知来源拒绝。
2. Chat 历史、最终发布、Memory 快照与压缩结果直接使用该服务，删除 Java 的 PythonClient.verify 依赖。Python 模型调用前的实时授权检查继续存在。
3. Reader 根据当前 Java 授权返回已保存引用片段及其原始元数据，不把旧片段标成最新正文。默认企业正文接口不再根据旧 hash/version 拒绝；显式历史 native provider 仍执行旧检查。
4. 增补回归源码与契约文档，保存本轮结果和不可覆盖的证据归档。

## 3. 验收标准

- Java 发布/Memory 路径不再请求 Python /evidence/check；Python 不可用时，本地权限判断仍独立完成。
- 撤销空间授权、禁用身份、停用文档、跨 Chat/跨用户附件、过期附件、附件版本或 hash 改动仍拒绝；未知 lineage 不可复用。
- 企业旧版本内容允许复用；Reader 返回原始引用元数据，不重新读取企业正文。
- 浏览器权限、CSRF、execution 检查、Java32/队列16/每用户3、Python8路重排及 GPU 微批保持现有配置。
- 后续验证命令：backend 下 mvn test；agent 下 python -m pytest。本轮不执行，不借用旧 passing 数字。无前端修改，无真实生成或外部评分调用。

## 4. 性能验证与后续阶段

本轮不宣称性能提升。后续在同一模型、数据、空间策略和 Fast 模式下，通过版本化 JMeter 比较多轮历史消息的完整业务路径；当前首轮性能接口不会自动覆盖 Memory/Reader 迁移。正式压力评估仅使用真实检索和独立 3–4s 模拟生成，不持久化模拟答案。

缓存生命周期、目录元数据查询和 Fast 跨服务编排属于后续版本，不能标记为本轮已迁移。Python 保留完整模型计算流水线，避免每一步算法新增 RPC。

## 5. 回滚

保留修改前源码于本轮 ignored evidence 目录。按文件恢复这一轮改动及依赖注入关系，不 git reset、不覆盖用户其他工作。Java/Python 联合发布；不删除数据库、索引、授权或历史归档。Reader 旧版本拒绝策略已被用户新政策取代，回滚代码不能作为恢复旧产品政策的依据。
