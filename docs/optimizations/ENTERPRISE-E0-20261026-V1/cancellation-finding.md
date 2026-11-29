# E0 执行中发现：空闲聊天的探针无法取消

2026-10-26。原冻结方案预计只改评测脚本；实际安全试验发现性能等待中的取消接口返回 200，原请求仍成功返回 200。原始失败保存在 cancel-audit-before，不能计入通过样本。

原因：非独占 PerformanceController 探针使用聊天 revision 绑定执行，却不设置 busy；ChatOperations.cancel 只在 busy=TRUE 时更新 revision。于是取消未使探针句柄失效。

必要修正：保持所有权检查，使每次取消均推进该聊天 revision，并清除 busy。旧执行在后续实时检查失败，已提交的历史消息不被删除。增加 Java 回归覆盖多个非独占句柄、跨用户取消拒绝及 idle 状态；然后重建 JAR、重跑真实 HTTP 的等待中取消和注销。此修复不引入 Redis/MQ，也不改变来源授权。

另一次构建与使用相同 JAR 的受控服务并发，Windows 文件锁导致 repackage 失败；此为编排失误。之后严格依次构建、校验 JAR、启动服务，保留失败与重试记录。
