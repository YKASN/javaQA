# Redis 多实例方案终止记录

2026-10-26 用户纠正：“不需要多实例，默认单机”。本版在实现前停止，按用户要求撤回多实例方向。原 plan.md 与 learning.md 保留原样作为当时方案，不能当作当前执行要求或已完成经历。

## 实际做过的工作

只读检查了 HttpSession、ExecutionRegistry、StartupRecovery、SQL 方言和旧路线图，查阅了 Spring Session 官方 Redis 配置文档。发现执行描述在进程内、启动会清除 busy/parsing 状态，属于未来扩容时需要考虑的问题；当前单实例没有必要为它们迁移共享会话。

曾向 backend/pom.xml 临时加入 Spring Data Redis 与 Spring Session 依赖，随后已撤回。没有修改 Java 类、application.yml、组件环境、数据库、索引或运行部署。没有启动第二个 Java 实例、Redis 或 PostgreSQL，也没有测试多实例能力。

依赖检查保留三次尝试：第一次 dependency:get 遇到本机 Maven 的 HTTP 镜像拦截；第二次使用 HTTPS 临时 settings，但从根目录执行 dependency:resolve，因没有 pom 失败；第三次在 backend 执行成功。下载只进入 Maven 缓存。项目私有 settings 留在 .cache；未改全局 Maven 设置。这些不是功能或性能测试。

## 当前决定与限制

恢复原来的单 Java 运行依赖与配置，保留 E1 已验收的单实例准入参数。更新 AGENTS.md 和当前 Java 路线图为单机方案，不改写旧压测分数和历史报告。本次只做文档及依赖撤回检查，不宣称延迟、吞吐或容量提升，未运行新的 JMeter、真实问答或质量验收。

接下来围绕单机实测瓶颈推进：先衡量 SQL/连接池与实际 SSE 路径；Redis 仅在有明确重复计算/读取成本时引入版本绑定的内容缓存；RocketMQ 用于有界异步任务、幂等和重启恢复。每项仍须先冻结独立方案和学习文档，再实际实现与对照测试。

归档 outcome=cancelled-by-user，选定性能请求为 0；不能算失败实验或通过验收。历史档案须随项目迁移备份并校验 SHA-256。
