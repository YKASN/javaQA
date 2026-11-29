# V5 配置、对照与回滚

## 1. 默认代码路径

后端历史组装默认采用批次前后owner/identity/revision检查；每条来源/附件仍验证。Redis启用时，完整性校验通过后合并TTL与版本索引维护。Redis缓存本身仍默认关闭，history仍sync；没有数据库迁移，旧cache-content-v2数据格式兼容。

## 2. 两个独立兼容开关

```dotenv
CHAT_CONTEXT_LEGACY_OWNER_CHECKS=false
CHAT_CACHE_LEGACY_MAINTENANCE=false
```

true分别回到逐条归属检查、独立续期+索引维护。修改后重启目标Java实例。它们不是浏览器参数，也不改变来源许可、当前身份或附件有效性规则。无需删除key、回滚数据库或切换历史模式；不得FLUSHALL或删除证据。

## 3. 实验配置与边界

本版基于同一个冻结JAR，用chat_context_steady.py --comparison implementation比较legacy两项true和两项false，两组cache都开。保持30员工/30RPS/60s预热/180s正式/三轮交错，--diagnostics不传。--redis-timeout-ms 250只用于本版另立的实验配置，通过SPRING_DATA_REDIS_TIMEOUT覆盖两组；普通application.yml仍100ms。100ms失败批次单列，不与250ms计算提升。

每次给全新--output，指定--jar、--redis-port、--mysql-client、--mysql-admin-file、--mysql-private、--mysql-port与--runtime-temp，私有文件仅放ignored或本机私有目录。运行器验证实际legacy开关、上下文摘要、阶段Redis就绪与磁盘≥2GiB；命中/回源/异常门禁不放宽。控制账号和数据仅位于新隔离库。

## 4. 验证与限制

相关安全/数据语义回归和本版逐轮结果见results.md。该层查询公式是每N条有效复用历史的2N次变4次；对空/仅1条的批次会增加少量边界检查，性能负载最低为已有1轮(2条)，不声称所有首问/短窗口都提速。普通messages24包含已落库当前问题时通常只复用23条；探针不落库当前问题，可复用24条，例子的48→4不是所有真实请求固定值。

本版测组合路径，不分摊单项贡献，也不是“优化后Redis优于优化后SQL”的对照。没有真实知识库检索/模型/长期容量验收；100ms默认配置未获得本版无故障三轮验收。源码并未自动部署到已有业务实例。新开启缓存或调整生产期限需要单独验证，不能直接复制测试成绩。
