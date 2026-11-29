# 优化与测试记录规范

2026-10-25 用户要求：每项优化、每一版测试效果都持久化，便于后续追溯。

后续每项优化固定交付两份配套文档，放入 `docs/optimizations/<版本ID>/`：`plan.md` 写实施顺序、评测和回滚；`learning.md` 用直白语言解释问题、逐步思路、技术、知识点、取舍及预期效果，供学习和面试使用。二者一起进入该版本归档。执行后另加结果记录，明确实际收益或失败原因；不得把计划写成已完成的简历成果。

## 保存位置

- `HISTORY.md`：统一查找入口，按运行时间显示版本与结果。
- `history/<evaluation-id>.json`：拟纳入 Git 的永久版本台账，记录改动、源码/输入/配置指纹、原始结果位置、指标、限制和归档哈希。
- `artifacts/performance/archives/<evaluation-id>.zip`：本机不可覆盖的证据副本，保存 JTL、日志、数值观测、汇总、已有源码快照及独立报告。大型可重新生成的 JMeter HTML 资源不重复打包；原始目录保留。

台账与归档是两层证据。文件已经落盘并不等于已 Git 提交或已异地备份；当前不会自动提交或推送。跨机器迁移时，除代码和台账外还须复制 archives 目录并校验 SHA-256。该目录不属于日常可清理缓存。

## 每版必须记录

1. 唯一版本/实验 ID、前一版本、问题、具体改动和预期目标；功能策略变更与同策略性能优化分开。
2. 被测源码 SHA、Git 基础 commit/dirty、配置、模型、语料、问题、授权策略、冷热状态、工具/计划和环境标识。未提交代码不能只写 HEAD 冒充被测版本，应同时保存被测源码快照。
3. 测试命令与参数、每轮原始输出、样本数、错误/空结果、P50/P95/P99、有效吞吐和相关资源。回归测试保留命令、退出状态、通过/失败/跳过数量及日志。
4. 安全/正确性回归、是否达到预先定义的门槛、限制、最终选择及回退方式。性能模拟不等于答案质量、浏览器或长时间稳定性验收。
5. 所有失败尝试、预期负例、内部重试、中断和排除原因。原始缺失应注明；后来重跑的结果必须是新版本记录。

单次运行可以被汇总版本引用，不把多线程并发数称为独立员工数，不平均各轮 P95，不在不同权限策略间计算同语义收益。

## 登记

先把原始数据保存到新的唯一目录，完成或失败后都登记。工具拒绝覆盖已有 ID 和 ZIP，并核对归档内容与来源 SHA-256。登记期间仍在写的证据会导致失败，不把不稳定副本登记成完整结果。

```powershell
.\.venv\Scripts\python.exe scripts/performance/evaluation_history.py --id PERF-YYYYMMDD-001 --label "优化名称与版本" --kind optimization --outcome passed --policy confluence_space_local --change "修改内容" --artifacts artifacts/performance/UNIQUE-RUN-DIR --report docs/testing/performance/REPORT.md --notes "结论、回归、限制" --previous-id PREVIOUS-ID
```

`kind` 可使用 tooling、diagnostic、baseline、policy-change-baseline、optimization、regression；`outcome` 明确区分 passed、failed、expected-failure、incomplete 等。字段描述的是证据状态，不把预期负例的业务失败计成正向成功。

JMeter 的 manifest/summary 自动抽取每轮工作负载、代码与问题摘要、P95、吞吐和门禁结果。存在 baseline.json 时只将其选定运行计入正式请求总数，其他运行及没有 summary 的中断仍保留。回归日志和其他结果也进入证据 ZIP，测试数量/结论写入 notes 或该版本的独立报告。

JMeter CLI 向 artifacts/performance 内的唯一目录完成输出时，会自动登记 RUN 时间戳版本并生成证据 ZIP，业务门禁失败也登记。运行开始前自动保存白名单源码快照，并在结束时核对源码是否变化。自动记录仅代表该次运行，不能自动认定其是真实知识库、预期负例或正式验收；由汇总版本说明分类。临时目录运行、强制中断和其他测试命令需要在继续修改前，用上述统一登记命令保存现存证据与状态。

历史记录首次补录时，以已有报告及原始文件为依据，不补造过去没有采集的指纹或计时。旧原生权限阶段已披露的详细回归日志丢失继续注明，不用后来日志替代旧证据。
