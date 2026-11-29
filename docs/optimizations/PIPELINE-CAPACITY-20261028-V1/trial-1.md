# 第一组失败：工具32＋Torch2

同一8QPS/30秒，240请求，187成功、53次Java准入容量拒绝，有效5.317QPS；成功P95=12476ms，Java等待P95=3414.718ms。按规则停止，16/24/32未运行。工具容量503为0，rerank降级/服务traceback0，模拟器completed0且无助手答案保存。

容量错配已修复，但直接提高到32个工具线程和Torch2不是有效性能配置。拒绝保留失败样本；退出0只表示已知拒绝分类和流程完成。此配置不作为最终方案。

下一步诊断：真实CPU embedding短探针（独立于API，无生成）在tokenizer parallelism=false时32问题/32调用并发，Torch8约44.28次/秒，Torch2约38.989次/秒，Torch24约27.456次/秒；样本短、不能外推APIQPS。考虑并行tokenizer和CPU调度成本，并检查GPU评分返回的数据拷贝。完整诊断另存PIPELINE-EMBED-PROBE-20261028-V1。
