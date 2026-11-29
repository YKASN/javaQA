# Redis 多实例基础 V1：实施前计划

本版建立共享登录会话与跨实例执行校验，不声称提高模型吞吐，也不实现 Redis 全局并发预算或 RocketMQ。前一版是 JAVA-ADMISSION-20261026-FINAL。

## 已知基线与问题

当前 Java 使用进程内 HttpSession 和 ExecutionRegistry。登录 A 后访问 B、Python 回调落到 B 都无法延续执行；StartupRecovery 会在任意实例启动时清除所有 busy 聊天和 parsing 附件。已有真实数据基线为 85 文档 / 771 chunks，Fast，真实检索与 reranker，只有生成用 3–4 秒模拟器。上一版单实例吞吐不能与新拓扑直接计算提升。

## 实施步骤

1. 增加默认关闭的 Redis 会话配置，明确独立 namespace、超时与连接参数；默认本地启动不需要 Redis。只存身份会话，不缓存来源授权。
2. Redis 保存短期执行描述：用户、chat、revision、凭证哈希、session ID、到期时间；每次检查重新读取共享会话和数据库，取消、禁用、退出均能生效。保留本地模式。
3. Redis 模式禁止启动时全库清除正在执行的任务。节点崩溃后的业务状态自动恢复仍待租约/异步任务版本完成，暂由现有取消操作恢复；不能把跳过清理称为自动故障恢复。
4. 用隔离的 javaQA Redis、双 Java HTTP 实例、同一隔离数据库验证非粘性路由。数据库共享采用明确的测试配置，不能把 H2 测试当作 PostgreSQL 验收。
5. 正向及负向回归：跨节点登录/读取、退出失效、执行凭证跨节点校验、错误凭证、取消/revision、用户禁用、会话轮换、Redis 故障无本地回退、第二节点启动不清理 live busy。保存原始日志与命令。
6. 如本轮完成实际双节点真实检索压测，必须使用原 85/771 数据、独立员工和版本化 JMeter Fast 工作负载；否则明确仅为分布式正确性基础验收，不发布容量/延迟改进数值。后续容量验收必须先落实 PostgreSQL、集群预算、路由及恢复协议。

## 通过标准

现有 Java 回归通过；新增 Redis 真实集成测试逐项通过，无授权回退；默认 local 模式继续工作；共享模式不保留 HttpSession 对象作为长期执行权威；Redis namespace 隔离且执行描述 TTL 有界。观测数值不含 token、cookie、原文。面试材料只陈述实测内容。

## 回退

停止全部共享模式节点，恢复 SESSION_STORE=local 后以单实例运行。不要在流量中混跑 local 与 redis 会话模式。原数据库、原语料/索引、旧归档和原项目均不删除。新增 Docker 卷单独命名，不复用旧项目卷。Redis 会话丢失意味着重新登录，执行描述丢失意味着终止执行；业务数据继续由数据库保存。

## 留档

计划、学习文档、执行结果和失败记录保存在本目录，源码/配置指纹及测试证据写入新的 artifacts/performance/redis-foundation-*，通过 evaluation_history.py 追加登记。不得覆盖 E1 证据。
