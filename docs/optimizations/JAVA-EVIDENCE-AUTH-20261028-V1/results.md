# 第一阶段迁移结果

日期：2026-10-28。状态：**UNVERIFIED：源码已实现，未编译、未运行测试、未部署**。

## 1. 完成内容

- 新增 Java EvidenceAuthorization：当前启用身份、Chat 所有权、provenance 结构、去重后的企业 doc_ids + active/site/space 校验；附件复用 AttachmentService 的 owner/chat/expiry/status 检查，再核对证据版本和正文片段 hash / 原始文件 hash。个人库及未知来源拒绝。
- Chat 历史上下文和最终答案发布、Memory 快照及压缩结果校验直接调用该服务。删除 PythonClient.verify，Java 这些业务路径不再调用 Python /evidence/check。
- Reader 在当前 Java 授权通过后返回已保存企业引用片段，source.read_status=saved_evidence_excerpt，保留原始 metadata；不重新读取最新企业正文来比对旧引用。附件 Reader 增加显式引用版本检查。
- Python 默认企业正文接口不再使用 expected_hash/expected_version 拒绝旧版本；显式历史 provider 仍校验。Python 检索、模型使用和输出边界的实时 Java 授权调用保留；没有将权限决定缓存到 Python。
- 增补 Java 授权单元用例、Reader/Memory 集成用例和 Python Reader 策略用例；更新旧 Reader 撤权用例，使撤权发生在真实 Java 授权表并刷新权限缓存，而非由模拟 Python 返回拒绝。

## 2. 实际验证状态

仅阅读源码、检查调用引用及工作区差异。没有执行 mvn、pytest、构建、启动服务、浏览器测试或 JMeter。新增测试源码不是 passing 证据。基线和结果是源码/调用链记录，无耗时、吞吐、真实模型质量或长期稳定性结论。不能复用此前 PIPELINE 等版本的通过成绩。

修改前已有大量未提交变更；本轮只增量修改列出的迁移文件，没有 reset、提交、推送或覆盖其他工作。源码快照包含实际工作区内容，不能以 HEAD 单独代表本轮实现。

## 3. 限制与后续

- 本轮迁移的是 Java 发起的授权决策。Python /api/internal/evidence/check 暂保留为兼容接口（显式历史 provider 使用原规则），Java 当前生产调用方已移除。Python 内部 AccessGuard 仍负责证据依赖收集、协议验证和在计算边界咨询 Java。
- 问题/Top5 缓存生命周期、目录元数据查询、Fast 编排仍为后续版本，未宣称完成全系统迁移。
- 同一授权边界内 doc_ids 去重并批量查询；不同历史消息仍分别本地检查，没有宣称整轮只查一次 SQL。权限信号、撤销与发布之间仍存在现有并发边界，不宣称线性一致授权事务。
- Reader 现在提供当时引用的片段，不保证最新完整正文。查看最新文档仍走已有 /api/documents/{id}，不是本轮目录查询迁移。
- Java 与 Python 应一起发布，本轮没有重启当前服务。未来编译/测试和容量验证必须新建证据版本。

## 4. 工具失败与证据

初次探测 python --version 命中了 WindowsApps 别名，命令以 1 退出且无输出；修改前快照已成功保存。随后使用 py 启动器选择已安装 Python，仅用于证据登记，不运行测试。探索时两个假定路径 evidence_routes.py / source_fingerprint.py 不存在，改读 compute_routes.py 和现有登记脚本；它们不是运行失败或测试结果。

一次批量文档补丁使用了不存在的标题上下文，工具整体拒绝，文件未写入；读取实际标题后重新提交成功。没有把失败补丁算作完成项。

归档由 scripts/performance/evaluation_history.py 以新 ID 追加，保存 plan、learning、results、前后源码快照及 SHA-256。archives 属于保护历史，迁移机器时必须复制并按台账校验，不是可清理缓存。
