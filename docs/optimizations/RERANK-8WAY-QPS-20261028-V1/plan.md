# 8路重排、Java32执行：生成前QPS测试

## 1. 目标与基线
复用PAYLOAD-QPS-20261028-SCREEN-V1/V2的首轮企业文本生成前边界。旧配置模型1/Java8：8QPS240/240、成功P95=551ms；16QPS246/480、234拒绝、成功P95=4104ms。本轮不是单变量实验，同时改变模型并发和Java预算；旧组未交错复测，比较只表示两次配置观测，不作可靠提升百分比或长期容量承诺。

## 2. 固定环境与命令
30独立员工及会话/CSRF/聊天，现有85文档771块重建索引javaqa_chunks_20261028_v1及对应BM25，Fast，真实embedding CPU、真实CUDA FP16/batch20、Torch24线程、reranker8路，Java32执行/16排队/每用户3/等待15秒。问题内容缓存关闭、分数缓存已删除。首轮无附件、历史Memory，不调用生成HTTP或模拟等待，不保存答案。独立服务/数据库目录，不更改旧runtime或业务数据。

正式入口real_kb.py调用JMeter，显式--preparation-only --workload compute-screen --screen-rates 8 16 24 32 --rounds 1 --admission on --employees 30 --rerank-device cuda:0 --rerank-dtype fp16 --rerank-batch 20 --rerank-concurrency 8 --java-active 32 --rerank-threads 24，固定同一问题文件。

## 3. 过程与判定
预热模型，检查真实CUDA和配置、非空Top5及生成前边界。各档30秒、排空窗口15秒。任何未知失败停止；成功数不足、成功P95>15秒、准入等待P95>2秒或排空>10秒停止升压。已知容量拒绝如实保留，退出0仅表示脚本执行与分类通过。每请求检查真实embedding/重排/payload_prepare且无generation，核对模拟器completed/peak为0和聊天无assistant。

## 4. 证据与回退
记录源码/JAR/模型/数据/问题/工作负载指纹、JTL、CPU/GPU和Java状态、来源与异常计数、成功吞吐/成功P95/拒绝/队列排空。保存失败与中断。独立服务finally退出，本轮不进一步改代码优化；需要回退时模型1和Java8重启并保留新记录。
