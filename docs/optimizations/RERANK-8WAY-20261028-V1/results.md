# 8路重排实施结果（2026-10-28）

## 1. 已完成
- RERANK_CONCURRENCY默认8、有效范围1..8；本地agent/.env、配置示例、模型池校验及GPU性能入口同步支持8路。
- Java MODEL_ADMISSION_MAX_ACTIVE从8调整32：本地backend/.env、示例、Spring配置及构造器默认一致。队列16、每用户在途3、等待15秒保留，准入本地开关保持true。
- real_kb.py默认模型8路/Java32执行；新增--java-active覆盖入口，运行配置、manifest和运行态峰值检查都使用该值；GPU不再强制单模型。旧对照需显式--rerank-concurrency 1 --java-active 8，不改历史runtime或成绩。
- Java重新打包完成，后续测试runner使用新JAR。组件env保留原设备CPU和原线程配置；CUDA测试仍使用独立已验证环境及显式设备参数。没有自动更换普通Python安装，也没有启动/重启业务服务；本地配置在下次启动生效。

## 2. 已验证
Python模型池/重排与计算汇总定向测试25通过；Java mvn test39通过，失败/错误/跳过均0；mvn -DskipTests package通过；git diff --check通过（只有已有CRLF提示）。

真实CUDA离线兼容性：torch2.12.1+cu130，RTX5070Ti Laptop，FP16，8份独立模型，每路20对短英文文本；8份同时借出并完成调用，所有8份归还，额外故障归还通过。全程无生成调用。包含载入约13.825秒；此数字不是API延迟。短文本检查的Torch峰值allocated660746240字节、reserved675282944字节，不代表真实长chunk的显存上限。8路调用不证明GPU同时执行8个kernel或达到8倍性能。

## 3. 未测与下一步
本轮是配置与正确性/兼容性验证，没有新的JMeter QPS或真实答案质量测试，不声称比单模型更快。上一轮8/16QPS记录仍属于单模型、Java8执行，不能移作本版本成绩。

后续真实知识库对照使用相同当前索引、问题、Fast、30员工、缓存关闭、无生成包体准备边界；显式参数--rerank-concurrency 8 --java-active 32 --rerank-device cuda:0 --rerank-dtype fp16 --rerank-batch 20 --rerank-threads 24。先8/16QPS，再按成功吞吐、成功P95、拒绝、排空决定升压。默认单机不变。

## 4. 回滚与追溯
模型1、Java8并重启对应服务；测试用相同覆盖参数。源码指纹、无敏感配置摘要、测试命令/日志、GPU检查脚本和结果在artifacts/performance/rerank-8way-20261028-v1；登记RERANK-8WAY-20261028-V1。归档需备份迁移并按历史台账校验SHA-256。未提交/推送代码，未覆盖任何历史成绩。
