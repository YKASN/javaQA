# 会话缓存实现 V2

## 1. 范围与基线

执行[V1方案](../CHAT-CONTEXT-CACHE-20261029-V1/plan.md)。沿用当前MyBatis数据库、MySQL Flyway与RocketMQ 5.2.2客户端；不改Python计算契约。基线源码与`mvn test`原始日志保存在独立V2证据目录；初始全套回归已有附件失败和三个权限查询错误，需保留并区分新回归。

## 2. 顺序

有界SQL/统一读取 → 版本列和Redis List/Pipeline/Lua → 详情、metadata、短负缓存、Redisson双检、Bloom shadow → durable journal/outbox、MQ投影和有界读补投影 → 回归与归档。默认保留同步历史；async为显式实验模式，不自动部署。保持24条兼容窗口为默认，N轮需显式选择。

## 3. 一致性选择

缓存以DB版本隔离旧回填，身份/可见性和模型来源授权每次确认。Bloom仅shadow，禁止未验证强过滤。异步读取采用按chat有界补投影再读取，与V1的overlay方案相比减少双重读语义，代价是首个读取可能承担落库成本，单独计时。删除tombstone和事件offset持久保存，过期worker不能标记新任务成功。

## 4. 验证与回滚

先验证窗口oracle、版本竞态、越权、Redis驱逐/宕机、MQ重复/乱序/重试、删除不复活和关联引用；再按V1新增JMeter轨道测量。当前无本版真实知识库容量基线，不能声称提速或QPS验收。运行适用Java回归，不调用真实生成模型。缓存可关；async回滚必须停接纳、追平journal/checkpoint再切sync，保留新增表。

## 5. 证据

保留原始失败、修复尝试、命令和配置/源码摘要；完成后新增results.md及学习说明，登记新的不可覆盖档案，不改V1规划证据。

## 6. 本版执行结果入口

核心实现及固定源码回归完成，结果见[results.md](results.md)，配置与模式迁移限制见[runbook.md](runbook.md)。本版先做10员工受控H2短时context-read诊断；它没有替代V1的30员工长期/真实知识库/MySQL容量及完整故障矩阵。选定1200次全部正确，缓存P95收益门槛未达到，默认继续关闭。源码漂移、无命中证明和编译干扰的样本均保留排除，后续完整矩阵须另建证据版本。
