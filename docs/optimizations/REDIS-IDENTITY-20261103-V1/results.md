# Redis 身份、Session 与热会话：实测结果

本轮记 **partial-pass：身份与会话 SQL 减负通过，延迟提速目标失败**。按用户授权新增身份/Session Redis，不再要求每次身份/归属校验查SQL；日常开关仍关闭、普通应用未启动。

## 实现与正确性

`IDENTITY_REDIS_ENABLED` 同时启用 Spring Session Redis（30分钟滑动有效期）及活跃用户/会话元数据缓存（默认30分钟滑动TTL）。`Store.user` 和 `Store.owned` 读缓存，owned 一次Lua读取用户与聊天资料；冷读由SQL回填。执行句柄每次从SessionRepository确认当前登录Session存在且actor匹配，不能复用长请求中保留的旧HttpSession。

MyBatisDatabase对用户/会话写入在SQL前切换本地代际并标记pending，事务结束再切换；事务内和pending读走SQL、不回填。迟到读取不能写入新代际，失败/回滚也使旧缓存失效。新Java实例nonce及Redis run_id隔离旧快照。简单id更新按实体失效，无法确定范围及插入按表失效。未引入长进程锁。

保留 enabled、owner、revision、busy、CSRF、签名SSO、Session换ID，以及现有空间/来源版本/hash校验；空间正向授权未纳入此缓存。写事务和行锁、消息序号、来源及部分详情查询仍使用SQL。只能支持当前单Java写入拓扑；直接外部SQL维护必须停Java后修改并重启，没有CDC，不能声称外部SQL立即同步。Session存储模式切换需要重新登录。

完整Java构建/回归：265项，186执行通过、79条件跳过、0失败/错误。其中10项新增隔离真实Redis/H2/HTTP测试通过：热user/owned读取SQL为0；禁用/归属/删除/修订/批量写入失效；回滚与未提交值不回填；迟到loader；失败SQL与字符串问号；不相关会话保持热；新实例namespace隔离；旧执行Session在repository删除后拒绝；HTTP登录/换ID/旧Cookie/CSRF/退出；真实Redis停止返回503、恢复后不能复用旧run_id资料。事务竞态使用H2夹具，不是MySQL全故障或所有并发交错证明。普通旧模式亦通过回归。

最初两次编译失败（过滤器泛型声明）原日志保留，修正后测试/打包通过。中间7项和扩展10项测试日志保留，不覆盖首次失败。

## 同JAR JMeter配对

10独立员工、20RPS、预热30秒/正式90秒，三对按SQL→Redis、Redis→SQL、SQL→Redis交替。每组新隔离MySQL schema和namespace，Redis7.4.11、命令超时100ms、rounds12；使用1/12/100/1000轮英文手写历史。正式入口为 `scripts/performance/jmeter/run.py --track context-read`，共 **10800/10800** 成功，各组1800/1800，窗口摘要一致，源码指纹均为 `1432fc121c0b2f4d5c04a59d719c514afcb94ffeac5da3ebe9b1d7e3c84bb1eb`。

SQL组同时关闭身份Redis和窗口缓存；Redis组同时开启两者。因此收益属于整套组合，不能分解成纯Spring Session、纯身份资料或纯窗口缓存收益。Redis组5400次正式窗口读取均命中，无窗口回源/bypass；原始hit增量每组1801含1次结束边界probe。

| 配对 | SQL / Redis 上下文P95 | Redis上下文变化 | 客户端P95变化 |
|---|---:|---:|---:|
| 1 | 10.627 / 13.173ms | +23.96% | +47.06% |
| 2 | 9.562 / 13.037ms | +36.34% | +50.00% |
| 3 | 13.174 / 12.057ms | -8.48% | +15.00% |

合并原始正式成功样本（nearest-rank，不平均各组P95）：SQL/Redis各5400次，上下文P50=7.6113/9.1776ms，P95=12.2090/12.9365ms（Redis **+5.96%**），P99=16.1278/15.3278ms；客户端P95=19/24ms。三对均未达到上下文P95改善20%和客户端回退不超5%的延迟目标。

## SQL减负

三对的SQL观测增量完全相同：

| 每组观测区间SELECT | SQL组 | Redis组 |
|---|---:|---:|
| 用户 | 10851 | 0 |
| 聊天 | 10830 | 30 |
| 消息 | 5410 | 1810 |
| 其他 | 11 | 11 |
| 合计 | 27102 | 1851 |

用户SELECT归零，用户/聊天合计减少 **99.86%**；整体SELECT减少 **93.17%**，达到身份/会话减少至少95%的目标。观测区间包含运行器准备/探测及观测调用，并非每个正式请求的精确SQL计数；Redis组仍有30次聊天查询，不能写全部聊天SQL为0。窗口loader每组1801→0（含结束边界probe），正式窗口回源为0；消息序号等持久化查询未移除。

这证明减少数据库访问，不能证明降低数据库CPU/连接峰值或提高最大问答吞吐。当前单机有界SQL较快，Redis Session、资料读取及序列化/网络往返可能带来额外开销；本轮没有剖析，不能确定各项耗时比例。

## 范围与证据

这是上下文读取夹具，非真实知识库检索/本地Llama问答容量；没有模型或模拟器调用，不是10并发能力，也没有新测真实问答P95。上一版真实Llama结果维持原记录，不归因于本轮代码。原运行器的直接SQL禁用和Redis内容回退后检不适用于新Session权威，本轮identity模式明确跳过，使用上述真实Redis/HTTP测试覆盖，不宣称旧后检通过。MySQL普通库未初始化，未拉取Confluence，未启动日常应用。退出/禁用校验保留，Redis Session不可用时503，不能套用内容缓存200回退规则。

测试JAR保留于 `D:/javaqa-runtime/REDIS-IDENTITY-20261103-V1/build/backend-0.1.0-SNAPSHOT.jar`，SHA256 `a7097365c370ec596dbfd11c40ac1aaf8b419840629c07c354fc8dc19429a63f`；JAR不重复装进ZIP，源码、配置模板、原始JTL/日志/汇总/首次失败、报告和分析程序归档。私有凭据/身份/数据库不入ZIP。停止状态及最终证据位置见同目录state.json与evidence-location.json。Redis Session测试无持久化；不代表生产持久化、Redis高可用、跨实例或长期容量验收。

简历可写：**通过Redis缓存活跃用户/会话资料与最近12轮上下文，在10员工、20RPS上下文热读配对测试中保持10800次请求全部成功，用户表查询归零、整体SELECT减少93.17%，并验证退出、禁用及版本变更失效。** 不写缓存提速或整套问答20QPS。
