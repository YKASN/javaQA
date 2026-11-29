# V5 会话窗口优化计划

## 1. 基线、问题与边界

V4分段已确认逐消息用户/归属N+1及热命中三次Redis往返；不是未预热。保留其历史，只用新版本评价优化。先保存本轮改动前六个运行源文件及摘要；同一新JAR显式兼容/优化开关作匹配对照，不把它叫旧二进制。普通Chat TopK、强Bloom、历史写模式均不扩展。

## 2. 两项独立改动

历史复用批次前后检查当前enabled用户、owner和revision，中间仍逐条校验provenance、当前知识空间与附件owner/expiry/version/hash/AAD等现有路径。只合并重复的同chat归属查询，无跨请求权限缓存；任一批次边界失效使整体失败，不吞作单条不可复用。原逐条过滤403/404/409/410语义保留。解析parts一次复用。

Redis继续Pipeline读数据+meta，客户端完成大小/摘要/hard期限校验后，一次Lua维护TTL与版本索引，热读3往返降2；不在未验证内容上续期。不减少双检、版本隔离、令牌、hard TTL，旧key只缩短不延长。可通过legacy-owner-checks、legacy-maintenance分别回兼容路径。

## 3. 验证标准

先测试批次前后停用/换owner/revision、来源撤权、异常lineage、跨员工、附件过期/版本/hash与逐条丢弃语义；HTTP原回归与详情公开转私有等继续执行。Redis真实实例测部分驱逐/损坏、hard TTL、版本索引重建与旧TTL不延长、100并发合并。明确断言24条owner检查48→4 SQL仅该层，其他实时检查保留；两开关分开验证。

冻结源码/JAR后，单机独立D盘MySQL与Redis、相同英文长短历史、30员工/30RPS，预热60秒/正式180秒、三轮兼容→优化/优化→兼容/兼容→优化；两组都开启缓存、关闭逐请求诊断，保留身份/session/CSRF与摘要。JMeter正式入口不变。至少零未知错误、零bypass/窗口SQL、内容摘要一致，逐轮报告P95/P99；候选context P95降低20%、E2E回退≤5%，不平均P95，不靠移除安全检查达到。开始/阶段/员工预检磁盘≥2GiB和Redis就绪；环境中断保留排除，资源充足再新目录恢复。受控历史不是真实知识库容量。

## 4. 回滚与证据

CHAT_CONTEXT_LEGACY_OWNER_CHECKS=true恢复逐条owner路径，CHAT_CACHE_LEGACY_MAINTENANCE=true恢复3往返；后端拥有配置，不在UI暴露。缓存仍默认关、history仍sync；无schema迁移、无库重置。测试助手只操作独立库/容器，保留数据/所有失败。plan/learning/results与源码/配置/seed/JAR/JTL进不可覆盖V5档案，关联V4。不推送合并。

## 5. 100ms对照门禁失败后的单独配置版本

真实兼容组5400请求均成功、窗口SQL0，但hit增量5389/5401且redis_read_bypass=12；按原门槛排除，不称热读无故障。先增加固定异常类别计数，不记录错误正文。另冻结双方同250ms的Redis命令上限，其他负载不变，做三轮匹配对照；此为显式实验配置，生产application.yml默认100ms不改，不跨100/250ms成绩计算收益。250ms配置仍要求无bypass，若失败继续保留，不逐次放宽直到通过。
