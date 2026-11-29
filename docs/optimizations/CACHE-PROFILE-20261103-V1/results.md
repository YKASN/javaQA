# 缓存分段排查：问题已定位，尚未实施提速优化

四组共 **4800/4800** 正式请求成功，4800条样本全部关联到服务端数值日志，窗口摘要一致、源码指纹一致。结果支持两个具体开销来源：**窗口热读的两阶段访问与转换成本；Redis Session在入口、执行检查和提交中的重复访问。** 身份资料缓存本身减少SQL并有条件收益，组合后被其他开销抵消。

## 四组同JAR诊断

10独立身份，20RPS，预热30s/正式60s，MySQL8.0.43＋隔离Docker Redis7.4.11；每组新库、namespace，同一JAR、rounds12和100ms命令超时，按SQL→window→profiles→session阶梯运行。无模型/模拟器/Confluence。正式JMeter context-read入口，正常SSO、Session、CSRF、owner/revision检查保留。

| 配置 | 每正式请求SQL调用数 | 服务端整链平均 | 旧上下文计时P95 | 客户端P95 |
|---|---:|---:|---:|---:|
| SQL | 15 | 13.656ms | 12.398ms | 20ms |
| 仅窗口缓存 | 12 | 15.733ms | 14.852ms | 22ms |
| 窗口＋身份资料 | 1 | 13.632ms | 13.268ms | 21ms |
| 窗口＋身份资料＋Redis Session | 1 | 18.633ms | 13.776ms | 26ms |

这是一轮带仪表的条件分段实验，不是重复配对速度验收或完整因子实验；绝对P95不能与上一版无仪表结果直接比较。各组SQL调用和Redis命令数量变化是确定记录，跨组耗时差值包含运行时波动。相同消息SELECT的JDBC均值在window/profiles组约0.60/1.13ms，已有漂移，因此不把所有毫秒差值都归给开关。实际Session方法计时和命令数量直接证明其成本，不依赖跨组差值来推断是否访问Redis。

## 1. 窗口缓存比被替代的SQL路径更重

SQL→window：每请求15→12次SQL调用，`sql_total`累计平均11.456→8.898ms（减少约2.558ms，包含MyBatis/结果读取，不是单纯服务器执行）。但window组每请求平均新增：

| 热读操作 | 客户端阶段平均 |
|---|---:|
| Pipeline批量取List与元数据 | 2.836ms |
| JSON解码与整窗口digest校验 | 0.641ms |
| 续期/版本维护Lua | 1.149ms |
| 上述三项合计 | 4.627ms |

服务端整链平均13.656→15.733ms。缓存存完整消息行，命中后还要解析JSON、重新序列化校验digest、转换Map，ChatService再解析parts生成文本。Pipeline虽然批量取两项，维护仍是后续独立往返。对原本有界的12轮SQL读取，这些额外成本足以抵消查询节省。

Redis commandstats中LRANGE约0.033ms/次、维护EVALSHA约0.058ms/次；远小于客户端阶段2.836/1.149ms。大头位于客户端调用链（传输、等待、客户端处理）及本地转换，**不能据此把差值全算成网络，更不能说Redis服务器CPU饱和**。Lua内部GET/PEXPIRE等不计作额外网络往返。

## 2. 身份资料缓存有收益，但仍重复读取

window→profiles：每请求12→1次SQL调用，服务端平均15.733→13.632ms。profiles组每请求5次Store.owned，合计6次身份Lua读取（入口用户1次＋5次归属），解码11份用户/会话资料。身份Lua累计5.612ms、身份解码0.154ms；窗口读和维护另计。相同用户在多个边界被重复取回。

SQL观测区间（含运行器准备/探测）用户SELECT7251→0、聊天6030→30；不能写全部聊天SQL为0。正式请求剩余1次是消息MAX(seq)读取。用户/归属校验没有取消，缓存代际和事务围栏没有改变。身份脚本内INFO server不产生独立网络往返；它的服务器CPU成本与多个串行请求是不同问题，不能先删安全代际检查来追求数字。

## 3. Redis Session是组合回退的主要可见增量

profiles→session：服务端平均13.632→18.633ms，观察增量约5.001ms。三段分布如下，单位ms，均为每请求平均：

| 配置 | Controller前 | Controller内 | 返回后序列化/Session提交 |
|---|---:|---:|---:|
| SQL | 1.756 | 11.355 | 0.543 |
| 仅窗口缓存 | 1.752 | 13.423 | 0.553 |
| 窗口＋身份资料 | 2.049 | 10.958 | 0.622 |
| 窗口＋身份资料＋Redis Session | 4.166 | 11.729 | 2.735 |

Session组相对profiles的Controller前、后分别增加约2.118、2.113ms，合计约4.230ms落在旧context_load_ms范围之外。此前上下文P95只能解释中段，不能单独解释客户端P95。

Session组每条正式请求的逻辑计数稳定：入口findById 1次、执行校验findById 2次、返回后findById 1次、save 2次。对应方法累计平均：入口1.123ms、执行检查两次合计1.471ms、返回后读取0.714ms、两次save合计1.352ms，总计 **4.659ms**。这些是相互独立的Repository方法计时，仍未完整包含HttpSession对象的IMMEDIATE刷新。

观测区间Redis HGETALL4846、EXISTS2444、HMSET1222、PEXPIREAT1222（含准备/探测），与每请求约4次HGETALL、2次EXISTS、1次HMSET、1次PEXPIREAT一致。**save两次不等于两次完整写Session**；IMMEDIATE模式读取时更新lastAccessedTime，随后save可能只做存在性确认。

核对本地Spring Session3.5.7字节码：SessionRepositoryResponseWrapper.onResponseCommitted调用commitSession，SessionRepositoryFilter.doFilterInternal在finally也调用commitSession；commitSession清空requested-session缓存并检查请求Session，可重新调用findById。当前RedisSessionRepository.save先hasKey，saveDelta再按delta决定是否HSET/设置期限。额外读取/保存来自明确的框架和应用边界组合，不应误判成两个过滤器重复注册或盲目屏蔽框架保存。字节码检查文本已入新证据。

## 下一步修复顺序

1. **窗口读与维护合并成一次原子读取流程**，减少一个串行往返，保留hard TTL、版本及损坏回退检查。
2. **缓存最小上下文DTO**，减少完整数据库行和parts的重复JSON转换；新schema/键版本隔离旧缓存，保留chat/sequence/版本/归属绑定。
3. **合并必要边界的Session＋身份＋会话状态读取**，减少同一请求的重复远程取值。执行中的退出、禁用、revision变更仍必须生效，不能换成入口验一次后整轮放行。
4. 根据实测确认Session读写批处理空间；不能只改FlushMode就宣称命令减少，也不直接跳过Spring Session的提交/失效逻辑。

本轮只增加观测和独立开关，**未实施上述优化、不宣称已提速**。后续每项修复应单独配对复测，并保留退出/禁用/回滚/迟到loader/Redis故障检查。

## 验证、范围与证据

完整回归266项：187执行通过、79条件跳过；补齐最终三段边界后相关12项复测通过并打包。计时只在loopback性能模式＋诊断开关开启，数值日志不含身份、Session值或正文。每个随机trace ID与JTL唯一关联，三段相加与整链的平均残差各组均小于0.005ms；其他父子跨度有重叠，不能相加或相加P95。Controller后的计时是服务端Filter链，不含完整网络传输；客户端另报HTTP耗时。

新独立开关IDENTITY_PROFILE_CACHE_ENABLED和IDENTITY_SESSION_REDIS_ENABLED未设置时继承IDENTITY_REDIS_ENABLED，普通默认仍关闭。原REDIS-IDENTITY-V1的历史结果/归档不改写。无真实知识库/本地Llama能力、最大吞吐、十并发、全因子、生产HA或持久化验收结论。连接获取在本轮观测不是主要耗时，不外推为高负载无瓶颈。

测试JAR `D:/javaqa-runtime/CACHE-PROFILE-20261103-V1/build/backend-0.1.0-SNAPSHOT.jar`，SHA256 `8c21c14e6cca101bfc56a26bda4c4da48ee0d671cc5d59048f8f8361a423b7e3`，不重复装入ZIP；正式源码指纹 `5166756fe1d8901655de23739ca8a77889cbd2383596fe603da95d1f95b04e00`。四组原始JTL、数值日志、GC/Redis/SQL计数、源码快照、字节码核对、分析程序和报告保存D盘新版本并归档，私有凭据/数据库不进ZIP。最终停止状态见D盘state.json；普通应用未启动、javaqa日常库未初始化，未拉取Confluence，四个隔离测试schema保留。
