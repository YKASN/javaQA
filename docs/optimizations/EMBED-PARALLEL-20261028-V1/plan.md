# GPU Embedding并行与重排重叠

## 基线
LATEST-BASELINE-20261028-V1：30员工/Fast/真实85文档771chunks/缓存关闭/无生成/包体准备终点；8QPS240/240，P951193ms；12QPS331/360，29个model_capacity_full，P954554ms。GPU embedding单worker批4/等1ms与8路重排互斥；12QPS成功请求embedding批等待平均1530.2ms。

## 改动与假设
默认关闭跨阶段互斥，让独立CUDA stream的embedding与重排可重叠提交。GPU Embedding增加可配置1..8 worker，当前选4；共享有界待处理队列32，每worker独立模型副本和stream，单批4/窗口1ms。用独立副本避免并发encode触发模型状态变更的风险。批ID加锁唯一，取消、逐请求Future/截止、过期剔除、故障恢复、ContextVars隔离保持。编排只保护短元数据锁，不围住推理。显存增量和GPU争用是取舍，增加并行不预设收益。

## 验证与实验
先受控测试并行峰值、真实多worker进度、输出归属、全局队列界限、批ID唯一、关停清理、取消/异常恢复、默认重叠配置；再真实GPU对比CPU向量余弦>=.9999/最大差<=1e-4，混合8路重排检查分数/finite和许可清理。不调用生成。
固定Java32/16/每人3、工具32+16、rerank8FP16batch20、Torch1、同知识库/问题指纹；8/12/16/24QPS各30秒，失败即停止升压。零拒绝/未知错、成功P95<=15秒、准入P95<=2秒、排空<=10秒为短测通过；同前版JMeter协议，不把已知429底层gate通过当容量通过。所有源码在试验期间冻结。若12QPS未通过可尝试worker2/8但每组单独证据，不抹除失败。

## 回滚与归档
QUERY_EMBEDDING_WORKERS=1、GPU_STAGE_SCHEDULING_ENABLED=true可回到互斥单worker，设备和模型不变。改动可逆，不改索引/数据/权限/Java业务边界。保留基线和全部新结果，评测日志/源码/模型配置指纹不可变归档。新结果与学习说明区分实测、假设和长期容量尚未证明。
