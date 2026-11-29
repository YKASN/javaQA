# 模型调用保护与持久化 Redis：实施版本

2026-10-29，前置设计：[MODEL-GUARD-20261029-V1](../MODEL-GUARD-20261029-V1/plan.md)。本版执行用户“开始实施”指令，继承该设计的单机、权限、真实检索、模拟生成与不可覆盖证据要求。实际验证结果另见本目录 `results.md`，不能以计划替代通过记录。

## 1. 本版实施顺序

1. 保存修改前源码与工作区指纹；先跑现有回归，保留起点失败。
2. 新增独立配额 Redis：AOF everysec、RDB、noeviction、命名卷与密码；不修改旧内容缓存实例。
3. Java 加入 ZSet/Lua 请求滑窗、共享账号/模型/员工 RPM 与加权 Token 原子预扣，按实际 HTTP attempt 记账。
4. Java 模型网关集中出站；Python 保留模型算法和提示词，并传递 execution/actor/deadline。Java 强制网关头不能被 Python 本地开关关闭。
5. 使用专用固定线程池、零等待队列、明确连接预算与 Resilience4j；校验超时底层退出、供应商429冷却和熔断分类。
6. 增加备份/校验/新卷恢复脚本，演练重启、强杀、OOM与写失败；新增安全维护入口对账 UNKNOWN。
7. 编译、组件/跨语言契约回归；通过正式 JMeter 入口尝试当前真实语料的新基线，按当前源码与环境判断有效性。

## 2. 具体边界与取舍

- 普通服务默认不开启保护，必须显式提供配额、模型名单、网关凭证、独立 Redis 密码与供应商执行期限；未给出的真实配额不代填。隔离模拟器可显式设置 recovery=0，真实供应商不得套用这个例外。
- 初版 token adapter 只支持经过操作者确认的文本 byte-BPE 上界，输入按完整 JSON UTF-8 字节和协议余量保守预留；图片/未知原生接口拒绝。输入上界偏大，会降低额度利用率。
- 网关完整读取有界响应（最多2MiB），然后将原 JSON 或 SSE 返回 Python。这保持完成结果和 SSE 格式，**不提供原供应商实时首 token 时序**。当前 Java 本就验证完成答案后发布；本版不开展流式容量测试。
- Fast attempt 默认15s/空闲5s/慢阈值6s，Thinking与auto独立180s/30s/60s，总execution deadline仍是原来的180s。Fast最多2次发送预算，Thinking/auto默认16次总发送预算；并非每次RPC都重新计时。
- UNKNOWN无限期保留预扣，直到可信usage或受保护人工对账。已完成维度最多多保留61s；有未决调用时禁止TTL。终态去重保留1h，超过现有execution最大生命周期。
- 一次Lua最多清理128条，Java最多进行16轮已知“仅维护”重试；网络/结果不确定不重发。Lua脚本错误和结构损坏进入保护，不能当作一次普通缓存miss。
- Redis everysec允许短时写入丢失；run_id变化、网络不确定和Java冷启动触发恢复保护。生产必须声明经核实的远端最大执行期限，保护至少覆盖该期限+60s。
- 当前工作区存在并行的数据库/缓存迁移。测试和JMeter必须记录实际源码；出现源码漂移、语料服务不就绪或资源竞争时保留无效/中断证据，不借历史分数补齐。

## 3. 验收

继承前版正确性、安全、资源、健康负载和故障恢复门槛。定向测试使用真实隔离Redis、真实HTTP socket及本地受控模型；新增Python→Java网关的真实HTTP JSON/SSE契约测试。不会调用外部生成或评分API。

正式性能入口保持 `scripts/performance/jmeter/run.py`。`real_kb.py --model-guard on` 使用独立3–4s模拟器、显式员工身份和当前授权；需独立配额Redis。若Java数据库迁移要求正文入库，`--import-existing-corpus` 仅向新建私有数据库按publisher协议导入既有85文档/771chunks，不扫描替换正式语料或重建原索引。

仅有短测时不能宣称长期容量或达到全部性能验收。组件通过、跨语言通过、持久化通过、新基线、长期稳定分别报告。

实施中最新持久化规则改为Java/MyBatis/MySQL及Java Milvus。已经完成的隔离H2实验作为明确标注的历史短测保存；不能视为当前MySQL容量。不得为延续旧基线恢复Python数据库/Redis/Milvus驱动或JSON/pickle在线持久化。

## 4. 回滚和证据

停发、取消与排空后，再对Java/Python成对回退。保留UNKNOWN、命名卷、AOF/RDB和备份；不自动FLUSHDB、不删除旧卷。原来内容缓存和授权策略保持独立。脚本只操作带 `io.javaqa.model-quota=true` 标签的明确实例。

证据目录为 `artifacts/performance/MODEL-GUARD-20261029-IMPL1/`；保存全部失败、负例、重试及最终日志，执行结束按统一工具登记新ID。原设计归档不修改；源码包含Lua与Redis配置指纹。数据库、备份实际数据、凭证和模型权重不进入提交或证据ZIP。
