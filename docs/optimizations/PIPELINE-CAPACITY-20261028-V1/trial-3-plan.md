# 第三组：分阶段预算和GPU流

旧工具8线程不仅限制重排，也给CPU召回提供了隐式保护。扩成32后，不应让32个CPU embedding都同时计算；给query embedding增加独立4并发的信号量，显式记录等待/计算时长，获取前后沿用请求deadline，finally释放。索引构建批量embedding不受此问答门限影响。

8份CUDA模型分别持有独立stream，初始化时等待加载权重的stream，在各自stream中完成预测和整批CPU回传。每份模型仍只借给一个请求，异常后归还、源检查在租用外。使用已安装Torch Stream/stream上下文和wait_stream接口，先实际GPU新旧分数/Top5、8个不同流并发验证，不能假设GPU同时执行8kernel。

GPU8/Java32/工具32+16/Torch8/tokenizerfalse/embedding4，其余固定；先8/16/24/32QPS每档30秒与原门槛。后续可根据拐点单独确认12QPS，不为测试成功降低问题/候选/TopK或跳过权限。新目录归档。
