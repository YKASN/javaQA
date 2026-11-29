# 8路重排与Java并发调整

## 1. 已有基线
PAYLOAD-QPS-20261028-SCREEN-V1/V2：单reranker、Java8执行/16排队，8QPS短测240/240成功，P95=551ms；16QPS246/480成功，234容量拒绝，成功P95=4104ms。不是长期容量。

## 2. 本轮实施
用户明确指定reranker8路，Java同步调整32执行，队列保留16、每用户在途3、等待15秒。扩展模型池有效范围1..8，保留每副本独立tokenizer/model、异常finally归还、deadline和ContextVars。更改当前组件env、示例和Java默认值；性能入口默认8路/32执行并显式可覆盖Java执行数，不再禁止GPU多副本。默认设备选择保持当前配置；GPU试验仍用独立CUDA环境和显式cuda:0/FP16/batch20参数，不静默把CPU安装当CUDA环境。

## 3. 验证及判定
针对性模型池回归覆盖8路同时执行、单副本不可重入、失败归还、等待超时与检查不占模型。Java单测验证有界准入和清理。离线GPU兼容性检查只验证8份模型能加载和并发推理，无生成调用；不当作真实知识库QPS成绩。此轮不自动做长时间压测，性能收益保持未测；下一轮复用生成前JMeter相同问题/索引/员工，显式--rerank-concurrency 8 --java-active 32，对8/16及更高到达率另建证据。

## 4. 回滚
RERANK_CONCURRENCY=1、MODEL_ADMISSION_MAX_ACTIVE=8，重启对应Python/Java；运行器用--rerank-concurrency 1 --java-active 8复现旧限制。显存不足或吞吐下降时保留失败记录，不增加无界队列、不恢复分数缓存。当前无服务热更新机制，配置需重启。
