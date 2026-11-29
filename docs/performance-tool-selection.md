# 压测工具调研与评测体系建议

调研日期：2026-10-25。目标：后续优化先建立可复现基线，再通过同一评测系统验证收益与回归。用户已明确选择 JMeter。原先候选对比保留作为调研记录；当前执行方式见 [JMeter 评测入口](../scripts/performance/jmeter/README.md)。JMeter 已接入，Prometheus/Grafana 尚未接入。

## 热门候选与项目适配

GitHub API 当日快照：k6 32,030 stars、Locust 28,239、Apache JMeter 9,576、Gatling 6,955。Stars 仅表示对应 GitHub 仓库关注度，不等于企业采用率、性能排名或测试结果可信度。

| 工具 | 脚本/配置方式 | 适合本项目的能力 | 需要注意的边界 |
| --- | --- | --- | --- |
| [k6](https://github.com/grafana/k6) | JavaScript / TypeScript | 开放/封闭负载模型、自定义阶段指标、阈值和 CI 自动判定；适配现有 JSON 性能接口 | SSE 使用社区扩展；分布式要明确 Operator/云服务或自行编排的边界 |
| [Locust](https://github.com/locustio/locust) | Python | 可编程用户行为、现有 Python 生态、开源 master/worker 分布式 | 默认用户循环偏闭环；每用户 constant_throughput 不是无条件全局固定到达率 |
| [Apache JMeter](https://github.com/apache/jmeter) | GUI/JMX、Groovy | HTTP 会话、参数化、多协议、远程引擎 | 正式负载使用 CLI；多引擎各跑完整计划，必须计算总负载并分配数据 |
| [Gatling](https://github.com/gatling/gatling) | Java 等 DSL | Java/Maven 工作流、开放/封闭模型、内置 POST SSE 与事件检查 | 官方分布式能力属于 Enterprise，不能把它算作 Community 已有能力 |

以上能力与限制依据项目维护方文档：

- k6 [固定到达率](https://grafana.com/docs/k6/latest/using-k6/scenarios/executors/constant-arrival-rate/)、[自定义指标](https://grafana.com/docs/k6/latest/using-k6/metrics/create-custom-metrics/)、[阈值及退出状态](https://grafana.com/docs/k6/latest/using-k6/thresholds/)。到达率单位是 iteration；只有每 iteration 恰好一个被测请求时才直接对应该接口的请求率。VU 不足时关注 dropped_iterations，不能假定目标负载实际发出。
- k6 [xk6-sse](https://github.com/phymbert/xk6-sse) 是社区扩展；当前 README 提供 k6/x/sse 与 POST/LLM 示例，并说明兼容的新版本可自动解析扩展。集成时锁定版本并验证 Cookie、CSRF、POST body、AI SDK data 帧及完成标志，不能把普通 HTTP TTFB 当作首个答案事件时间。
- Locust [分布式机制](https://docs.locust.io/en/stable/running-distributed.html)与 [constant_throughput](https://docs.locust.io/en/stable/api.html#locust.wait_time.constant_throughput)。Windows 不支持依赖 fork 的 --processes 快捷方式，可显式启动 master/worker；SSE 指标需要相应流读取和自定义事件统计。
- JMeter [Cookie Manager](https://jmeter.apache.org/usermanual/component_reference.html#HTTP_Cookie_Manager)与[远程测试](https://jmeter.apache.org/usermanual/remote-test.html)。不要把手工共享 Cookie 的负载称为独立多用户。
- Gatling [负载模型](https://docs.gatling.io/testing-concepts/workload-models/)、[SSE GET/POST 与检查](https://docs.gatling.io/reference/script/sse/)、[Community/Enterprise 分布式边界](https://docs.gatling.io/tutorials/faq/)。

## 已确定：JMeter

按用户选择，正式压测使用固定版本 Apache JMeter 5.6.3；提供 CLI、标准 JMX、Groovy 业务检查、原始 JTL、HTML Dashboard、机器可读摘要及可比较基线门禁。当前支持真实 TopK + 模拟生成的 JSON 接口，固定并发与 Open Model 平均到达率；不声称已实现正式 Chat SSE、多用户独立授权或分布式引擎。

已有 Python load/smoke 代码保留为独立连通性检查。监控存储与 Grafana 历史趋势为后续工作；原先 k6 候选建议不再作为当前实施方向。

## 评测系统应先固定的内容

1. 场景契约：普通 API、真实检索+模拟生成、后续 SSE、异常/撤权/取消四类分开；不把全部 API 的吞吐混成一个项目 QPS。
2. 负载模型：固定并发与固定到达率各一套。模拟等待 3～4 秒时，系统变慢会使闭环自行减流，开放负载用于检查积压和过载。记录目标/实际到达率、活跃请求、未发出的迭代与错误/拒绝。
3. 数据和身份：固定英语问题集与 SHA-256、用户/ACL/源站绑定、TopK、数据量与来源版本；多用户场景使用独立身份和聊天归属，保留权限边界。
4. 环境与版本：commit、未提交状态及源码摘要、CPU/内存/JDK/依赖、索引/embedding/reranker、冷热缓存、模拟器延迟/容量/响应长度、压测器资源。对照时保持一致，每次只改变已说明的因素。
5. 指标：客户端端到端与阶段 P50/P95/P99、非模拟开销、成功吞吐、HTTP/业务错误、空 TopK、压测器丢弃迭代；服务侧 CPU/GC/连接池/数据库等待与依赖耗时。成功条件须检查 simulated、persisted=false、success 和非空 TopK，不能只看 HTTP 200。
6. 结果门禁：先采集稳定基线，再冻结绝对阈值和允许回归幅度；权限、CSRF、所有权和证据失效检查是硬门禁，性能改善不能抵消安全回归。前后至少重复三轮，样本和持续时间足以解释波动，保留原始结果。
7. 产物：每次独立 run ID，保存 manifest、逐请求/指标数据、summary、基线差异、失败原因。答案质量使用另一套真实模型/来源验收，模拟答案不计入质量成绩。

已安装并校验项目内 JMeter，接入执行与门禁。受控 fixture 联调不代表真实知识库容量；正式基线和优化收益仍待实际环境重复评测。
