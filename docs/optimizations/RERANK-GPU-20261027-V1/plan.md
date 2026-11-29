# CPU联合调优与GPU重排验证方案

状态：2026-10-27硬件/代码核对完成，环境安装、代码接入与GPU压测尚未执行。本文承接用户提供的CPU线程/GPU讨论，保存可执行实验设计，不将计划写成GPU收益。

## 纠正旧结论

旧RERANK-REDIS-V1只证明：Torch4线程、0.75 RPS、每组120秒的配置中，两路模型没有稳定提速。它没有完成并发数×线程数调优，也没有测满机器。不能由约8–9核的瞬时使用或尾延迟变化，认定24核CPU已经耗尽。原始数据和历史报告不改写，解释补充见interpretation-correction.md。

本机实查：Ultra9 275HX，24核/24逻辑处理器；RTX5070Ti Laptop，12227MiB显存，驱动616.56；现有.venv为Torch2.12.1+cpu，torch.version.cuda=None，is_available=False。nvidia-smi的CUDA UMD13.4是驱动信息，不是项目已安装CUDA运行库。表格曾显示功率cap45W，而独立query返回power.limit=N/A、default_limit65W，不据此推断额定TGP或可持续功率；每次测试记录实际功率/温度/频率/供电状态，不自动修改系统电源配置。

## 技术和隔离

1. 保留现有CPU .venv和权重/索引/DB。新建项目专用CUDA虚拟环境，按官方Windows/Python兼容矩阵选择可用的稳定Torch CUDA wheel，锁定实际版本、URL/哈希和全部依赖。不预先假设cu134或直接改原环境。torch/torchvision须匹配；优先保持现有Torch版本，若不可用，则CPU控制与GPU都在同一新CUDA环境、同一库版本重跑，不能将换库收益算成GPU收益。
2. 兼容门禁不只看is_available：保存device name/capability、torch.version.cuda、get_arch_list；执行真实CUDA张量计算和本地CrossEncoder前向，检查权重实际device、结果有限、无下载和CPU回退。CUDA版wheel的运行库与系统完整CUDA Toolkit分开记录，不预设必须安装完整Toolkit。
3. 保持单Java/单Python；只迁移reranker到GPU，明确LOCAL_EMBEDDING_DEVICE=cpu。当前embedding存在自动选设备路径，不能让CUDA安装顺便改变embedding。Torch CPU线程是进程级算子设置，影响embedding，不是整个进程4核硬配额；需在加载模型前统一配置CPU线程，GPU组也显式固定这项，避免当前“只在CPU reranker加载时设置线程”的代码路径造成混杂。
4. 首测单GPU模型、FP32；新增精度配置再测FP16。FP32对照明确TF32开关与matmul precision，记录实际dtype/backend，不因参数名写FP32就默认计算精度相同。保留CPU开关回退。GPU不可用/显存不足/静默降级在正式GPU评测中直接失败，不允许用原始检索排序或CPU结果冒充GPU成功。
5. Redis两侧关闭，保留Java准入、身份/session/CSRF/当前空间权限/版本hash检查，使用真实85文档/771向量和现有模型，仅模拟3–4秒生成，不持久化模拟答案，不测流式/外部生成/评分。

## 实验分阶段冻结

每阶段先冻结实际包版本、问题集、配置、负载和门槛，再执行；所有试探、失败、中断都留档。下面是待执行候选矩阵。

- CPU筛选：并发1/2 × Torch线程4/8/12/24，batch8。每格记录配置和实际线程、整体CPU及进程CPU/时间、RAM、等位、rerank推理与端到端。其结果是整个Torch进程预算组合的表现，不声称只改变reranker CPU部分。
- 到达率筛选：30独立员工，Fast，依次0.5/0.75/1/1.5/2 RPS，每档60秒探索。阶段失效停止升档并排空，未知失败或内存/温度异常先停止收集诊断。探索不算稳定容量；最高合格候选用180秒×3确认，采用原容量门槛：零拒绝/未知、成功P95≤15秒、等位P95≤2秒、末段队列不增长超过1、排空≤10秒。
- GPU基础：单模型，CPU最佳组相同进程CPU线程配置，CPU/embedding保持相同；CPU-FP32对照、GPU-FP32、GPU-FP16。相同batch8先比较设备/精度，再分别测batch16/20。当前每个请求约20个候选，batch32/64不能自动变成跨员工合批，不把它们当有效新批量。跨请求微批需要独立调度/取消/来源隔离协议，留后续版本。
- 候选筛选后，CPU最佳与GPU候选同负载做AB/BA/AB三轮；30员工稳定负载、同一冻结突发曲线、恢复分别记录。不以0.75 RPS全完成就声称容量提升。较大且冻结的英文低重复问题集（候选至少120条）先验证有权且TopK非空，不能用缓存命中隐藏真实计算；旧12问题另列复现。

## 观测、正确性和采用

端到端、排队、分词、Host↔Device、predict、真实GPU工作、模拟器等待分开记录。CUDA是异步执行：单请求微基准用同步/CUDA events校准；服务并发时不能每个请求全局synchronize造成额外串行。核对predict默认numpy返回所隐含的CPU回传完成点，避免只测内核发起时间。预热在JMeter外完成并单列，避免既有OpenModel setup赶发问题；冷热结果分开。

记录GPU利用率、显存allocated/reserved峰值、nvidia-smi设备内存/功率/温度/时钟，CPU、RSS、HTTP在途/服务队列及实际完成吞吐。利用率不能代替吞吐；P95不相加，拒绝与成功分开计时。

数值回归候选门槛先在固定本地英文排序集冻结：FP32相对CPU最大分数绝对差≤1e-3；FP16≤0.05；Top5平均重合≥98%，所有变序及近同分边界单独列出。不同logit误差不解释成答案质量保证。即使数值通过，仍需当前来源/撤权/取消/版本检查和模型池资源释放回归。

性能采用候选：同负载完成量≥95%，未知0，真实rerank predict P95下降≥30%，或满足同稳定SLO的完成容量提高≥20%；各轮方向一致，端到端成功P95不回退超过5%，显存/队列有界。固定3–4秒生成会限制端到端降幅，不能将模型推理降幅套在全链路。门槛未通过则保留实验而不默认采用。

若随后重开Redis，key schema须包含实际dtype、TF32/精度/attention backend等推理契约，GPU/CPU不同配置不得误共享分数；即使当前禁用缓存，新增精度能力也需先解决该契约与回归。

## 留档与回退

计划、学习、硬件核对先以planning/0请求登记；GPU环境验证、每个筛选/正式版本另建唯一输出与记录，保留包锁/源码/JAR/输入/模型/驱动/功率配置指纹、原始JTL/失败与正确性结果。不能覆写CPU历史或声称已测GPU。当前报告只读，源码默认和原CPU环境不改。

回退指定原CPU解释器、device=cpu、原精度/并发开关；不删现有数据、模型、归档或旧项目，不自动修改驱动/电源策略。

依据：[CrossEncoder GPU/精度说明](https://www.sbert.net/docs/cross_encoder/usage/efficiency.html)、[PyTorch本地安装](https://pytorch.org/get-started/locally/)。实际依赖选择以官方可安装wheel及本机执行验证为准，不套用页面静态旧默认命令。
