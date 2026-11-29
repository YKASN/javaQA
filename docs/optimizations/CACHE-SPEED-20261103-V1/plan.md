# 提速实施与验收计划

前置诊断CACHE-PROFILE-20261103-V1保留不变。本轮针对窗口双阶段往返/重复转换和请求内身份资料重复读取优化，不跳过实时Session检查，不改空间来源授权。

1. ChatCaches新增原子读取+TTL/版本维护Lua，一次返回列表/元数据；保持hard TTL上限、损坏检测、发布claim、单飞、锁和SQL回退。原实现通过CACHE_PATH_OPTIMIZED=false保留为同JAR对照。
2. 模型上下文缓存用独立v3键、最小文本DTO；保留chat/id/seq/role绑定、N轮选择和当前消息排除，提交后窗口更新写相同格式。兼容原read接口，旧键不作为新格式使用。
3. 单Java写入条件下增加仅当前HTTP同步线程的身份资料memo，每次使用仍验证现有table/entity代际及pending。事务内不复用或回填，写前/事务完成失效，迟到loader不能污染；不可修改的副本防止调用者污染。ThreadLocal在finally清理，不传播到异步工作线程。SessionRepository仍每次检查，Redis Session故障503/退出失效不变；没有进程级资料正向缓存或空间授权缓存。Redis重启不会使旧Redis快照进入新命名空间；请求内已由SQL权威确认且代际未变的资料仅当前请求复用。

先跑Java回归与真实Redis，包括原子读/TTL/损坏/旧格式、DTO消息和轮次等价、提交窗口、回滚/禁用/owner/revision/迟到loader、memo线程隔离/清理/不可变、退出与Redis故障。必要工具检查完成再测。

正式用同一个最终JAR、相同数据/配置，仅CACHE_PATH_OPTIMIZED开关对比；两对反序before/after、after/before，10员工20RPS、预热30s正式60s、Redis100ms、rounds12、用户/会话Redis与窗口同时开启。JMeter正式入口，分段诊断全组相同。目标全成功/hash一致/无窗口回源，身份Lua从6降至不超过2、窗口读取维护单阶段；目标客户端P95相对旧Redis路径改善至少20%，同时报告服务端均值和上下文P95。若未达目标如实保留并继续按分段定位必要改动，不改历史分数。不是本地Llama/最大问答QPS或SQL基线提速证明；不调用模型/模拟器/Confluence。所有输出D盘，结束停止拥有的服务，日常默认开关与清理状态不改。
