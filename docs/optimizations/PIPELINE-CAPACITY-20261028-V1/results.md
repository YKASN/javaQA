# 并发预算修复与CPU编码调优结果（2026-10-28）

## 1. 结果
用户指定GPU重排8路、Java32执行保持。工具池从8工作/16等待改成32工作/16等待；CPU query编码独立阶段限流、Torch8、tokenizer内部并行关闭；GPU8副本独立CUDA stream，评分整批回CPU。最终选择CPU编码1路（不是CPU单核配额），生成请求包体准备好即返回，全程无生成HTTP。

| 最终配置到达QPS | 成功/请求 | 有效完成QPS | 成功P95/P99 | Java等待P95 | 拒绝 |
| --- | --- | --- | --- | --- | --- |
| 10 | 300/300 | 10.444 | 1104/1166ms | 0ms | 0 |
| 11 | 330/330 | 11.476 | 424/831ms | 0ms | 0 |
| 12（另一独立短轮） | 357/360 | 11.385 | 3825/3959ms | 1186.523ms | 3 |

每档仅30秒，30独立员工、现有85文档771块索引、Fast、候选20/Top5不变、问题缓存关闭、CPU embedding、CUDA FP16 batch20重排、Java32执行/16排队。完成QPS分母为首请求开始到末请求完成，随机首尾空白不计，可能略高于名义到达率。10与11的延迟并不单调，包含预热/运行时序/机器噪声影响，不能声称提高到达率会使服务变快。11是本轮无拒绝短时参考，不是精确最大值或长期稳定容量。12有3次拒绝仍未通过。

## 2. 修复了什么
原Java32放行数超过Python工具总容量24，16QPS产生252次tool_capacity_exhausted/503。工具池现为32+16，保留ContextVars、deadline、取消和实际完成后归还容量；工具容量错误明确返回429，Java只转发固定白名单代码，JMeter保留失败和拒绝统计，不把快速拒绝算成功。

query embedding另有独立有界信号量，获取前后检查请求deadline，异常finally释放；记录embedding_wait/embedding_compute、tool.queue_wait_us。它只约束在线问题编码，不改索引批量embedding。GPU模型独立stream依赖权重加载stream；CrossEncoder原生Tensor结果一次回CPU，避免逐个评分回传。真实GPU20对文本新旧分数差0、Top5一致，8流并发及归还通过。

## 3. 失败记录与取舍
| 试验 | 主要配置 | 结果 |
| --- | --- | --- |
| TRIAL1 | 工具32/Torch2，CPU编码未单独限制 | 8QPS187/240，53拒绝，成功P95=12476ms，退化 |
| TRIAL2 | Torch8/tokenizerfalse/整批评分回传 | 16QPS241/480，239拒绝，未改善 |
| TRIAL3 | 独立CUDA流/CPU编码4 | 8QPS240/240；16QPS335/480，145拒绝 |
| TRIAL4 | 同代码CPU编码4 | 10QPS300/300 P95=3636ms；12QPS326/360，34拒绝 |
| TRIAL5 | CPU编码1 | 12QPS357/360，3拒绝，仍不通过 |
| TRIAL6 | 同代码CPU编码1 | 10与11QPS全部成功，作为本轮选择 |

工具503在上述修复后全部消失。没有扩大Java等待队列，没有降低候选/TopK、跳过权限、引入分数缓存或换合成语料。与修复前模型8/Java32的16QPS228/480相比，TRIAL3同档完成335个；这些非交错运行同时改变多项配置，不编造单项或可靠性能提升百分比。失败日志、诊断、原成绩全部保留。

## 4. 验证及限制
Agent定向19项通过；最新Toolset52项和17子用例通过；JMeter门禁32项通过；Java40项通过并重新打包。早期61项组合回归与后续有重合，不重复相加。没有执行全仓/答案质量/浏览器/长期稳定性验收。

各试验模拟器completed=0、聊天无助手答案保存；无rerank降级/服务traceback/未知失败，容量拒绝如实保留失败样本；独立服务finally清理。普通本地agent设备配置仍为CPU，表中GPU重排使用独立CUDA环境和显式参数；常规部署需要相同设备与进程线程配置才有可比性。

## 5. 复现与证据
模型8/Java32/工具32+16/embedding1/Torch8/tokenizerfalse，使用real_kb.py --preparation-only --workload compute-screen --screen-rates 10 11 --employees 30 --admission on --rerank-device cuda:0 --rerank-dtype fp16 --rerank-batch 20 --rerank-concurrency 8 --java-active 32 --tool-workers 32 --embedding-concurrency 1 --torch-threads 8 --tokenizer-parallelism false --rerank-threads 24，指定新runtime/output及原seed/问题文件。数据、模型、问题、JAR和源码摘要见各environment/manifest。

证据目录artifacts/performance/pipeline-capacity-20261028-v1至v6；前两组已登记TRIAL1/TRIAL2，其余登记TRIAL3/TRIAL4/TRIAL5/FINAL。离线CPU诊断与GPU评分一致性有独立版本，不能当API容量。学习说明见learning-final.md。归档需迁移备份并校验历史台账SHA-256。后续GPU embedding是新的优化方向，不重写本版本结果。
