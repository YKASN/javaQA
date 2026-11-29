# 第二组方案：控制tokenizer并行及批量评分回传

第一组Torch2失败保留，不沿用收益假设。短CPU诊断支持试Torch8，并关闭Rust tokenizer内部并行，避免外层请求并发与内部线程竞争；不是GPU算力限制。

本地已安装SentenceTransformers实现中，CrossEncoder.predict(convert_to_numpy=True)对每个评分分别score.cpu().numpy()，20候选产生20次评分回传；改用其原生convert_to_tensor=True保持排序/激活/截断语义，再对整批detach/float/cpu/tolist一次转换。CPU旧路径不改，独立模型/tokenizer与权限边界保持。先核对真实GPU分数和Top5完全一致，再测试正式接口。

继续模型8、Java32、工具32+16，Torch8、TOKENIZERS_PARALLELISM=false；同一真实问题/索引，8/16/24/32各30秒、原停止规则。多项变化一起测试，不能归因单一项。失败保留、新目录、新历史ID，不重写第一组。
