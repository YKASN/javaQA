# Redis身份、Session和热会话元数据

用户明确授权身份/会话热信息常驻Redis，取代此前每次读取用户和归属都查SQL的策略；该授权覆盖身份与会话元数据，不扩大知识空间/来源授权。基线SESSION-CACHE-20261103-V1中用户SELECT10851/组未减少，热点读整体SELECT27102→21702，但延迟未改善。

实现一个默认关闭、可隔离验证的组合开关：Spring Session Redis保存登录Session（30分钟滑动有效期），活跃用户/会话元数据读Redis，冷读MySQL。资料TTL续期保持活跃常驻，冷数据可回收。保留CSRF、签名SSO、session换ID、退出和禁用失效。执行句柄的每次Session检查从Redis确认当前会话仍存在，不能只读长请求中保存的旧HttpSession对象。

单Java拓扑下，元数据用进程启动nonce、Redis run_id和本地变更代际隔离。MyBatisDatabase对用户/会话写入在SQL执行前标记pending并切换代际，事务完成后再次切换；pending/事务内读走SQL且不回填，阻止回滚/旧loader污染。按简单id参数定位单实体，无法确认范围的SQL整表失效。Redis重启换run_id、Java重启换nonce，旧快照不能重新成为身份权威。所有应用写入须走该入口；绕过Java直接SQL修改必须停服维护后重启，未引入CDC，不承诺外部SQL立即同步。

空间授权、文档版本/hash、附件权威检查维持现有规则。RedisSession不可用时不使用旧本地Session继续放行，返回明确503；普通内容缓存的SQL回退规则不替代Session校验。当前进程内写入、用户禁用/会话归属/删除/修订变化应立即使后续边界失效。

验证：保持旧模式全量Java回归；新隔离Redis下验证登录/换ID/退出/CSRF/禁用、热读用户/会话SQL归零、事务回滚/迟到loader、聊天修订与归属变更、Redis重启和故障拒绝、执行句柄不能复用已退出Session。新代码不得改旧分数，输出放D盘。先完成实现/正确性和小规模读压观测，不把未运行的大型JMeter/真实模型结果当成新收益；如性能不利仍保留。

普通应用/旧性能库保持停止，不开启日常新开关。只使用本轮新测试Redis，结束停止并归档源码/配置/失败与结果。后续部署时需持久化/容量治理Redis Session；本轮不做多实例或Redis高可用验收。

实现后补充同JAR配对JMeter：10员工、20RPS、预热30秒、正式90秒、3对交替SQL/Redis顺序；SQL组关闭窗口和身份Redis，Redis组同时开启。固定rounds12、100ms命令超时，使用原受控历史fixture和新隔离MySQL schema，无模型调用/Confluence拉取。受控历史只用于上下文路径，不是知识库问答容量。目标：全成功/摘要一致，Redis组正式窗口SQL回源0，用户/聊天SELECT减少至少95%，上下文P95改善20%、客户端P95回退不超5%；逐对及合并报告，目标失败也保留。原工具的直接SQL禁用/Redis内容回退后检不适用新Session权威，身份模式明确跳过，改由本轮真实Redis/HTTP的IdentityRedisTest覆盖，不宣称旧后检通过。
