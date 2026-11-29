# 2026-10-27 源码差异清单校正

REMOVE-RANK-CACHE-20261027-V1 与 RERANK-LEASE-20261027-V1 的差异生成器只按常用源码后缀选旧文件，遗漏了 source_files 特别包含的 agent/requirements.txt，因而把这份实际未变的文件错误列为新增。

两个版本的完整 source-under-change.zip、整体 source_sha256、实际代码和未测试状态均正确，原始归档保持不变。新记录 SOURCE-DIFF-20261027-V1-CORRECTION 根据两个完整快照重新计算差异，把 requirements.txt 正确排除：REMOVE-RANK-CACHE 实际改变 19 个源码路径，RERANK-LEASE 改变 3 个。

修正后的变更清单及 patch 在 artifacts/performance/source-diff-20261027-v1-correction/。没有新业务修改、测试、模型调用、性能结果或权限变化；后续源码重现优先使用完整快照或修正后的 patch。
