# 分段排查计划

保留REDIS-IDENTITY-20261103-V1原始结果，不修改其归档。本轮先诊断，不预设Redis必然更快。补齐请求入口到响应写回计时；标记身份Redis读取/解码、Store调用、SessionRepository方法、上下文窗口读取/维护/JSON转换、SQL总耗时，并记录逻辑调用次数。计时存在嵌套，不相加解释为独占耗时。外层数值日志不保存身份、Session值或正文；仅性能模式+诊断开关生效。

将身份资料和Redis Session开关独立，默认仍继承原IDENTITY_REDIS_ENABLED，普通配置不变。四组阶梯对照：SQL；仅窗口；窗口+身份资料；窗口+身份资料+Redis Session。相邻对照解释其条件增量，不当完整因子实验。首次每组10员工20RPS、预热30s、正式60s，真实MySQL/隔离Redis、同JAR和相同夹具，通过正式JMeter context-read入口。无模型/模拟器/Confluence。以每请求分段分布、逻辑调用次数、隔离Redis INFO commandstats增量和SQL增量定位；命令CPU耗时不等于客户端往返。保留冷读/预热与正式区间区别，失败也保留。若时间漂移或计时不足以支持归因，再重复对应对照，不以单组P95宣称普遍提速。

先完成回归/计时有效性验证，再开始正式四组。保持身份、CSRF、owner/revision/Session失效和来源检查；本轮不直接删除校验或加入正向空间授权缓存，不在诊断测试中修改优化算法。记录首次工具失败、仪表开销和边界。结束停止本轮拥有的MySQL/Redis/Java，日常应用继续停止，测试库保留；原始输出和新归档在D盘。
