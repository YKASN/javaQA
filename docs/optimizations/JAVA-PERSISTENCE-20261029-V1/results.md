# Java统一持久层：实施与验证结果

## 1. 结论与范围

2026-10-29，按用户“先迁移整个data persistence层，MySQL用适配Spring Boot的MyBatis”的最新顺序完成持久层迁移。状态：**IMPLEMENTED / REAL_MYSQL_AND_MILVUS_VERIFIED / PERFORMANCE_UNMEASURED**。没有合并或推送。

当前业务数据持久化、文档/结构化块/章节/词法chunk、资源、加密附件BLOB在Java/MyBatis/MySQL；Milvus读写与集合管理由Java SDK执行。Python生产路径不直接连接SQL/Redis/Milvus，不写正文JSON/BM25 pickle；只保留Java RPC与算法/内存读模型。离线迁移、历史测试输入和数据库诊断脚本不是线上存储后端。模型权重、代码配置、日志及受保护测试证据不属于业务表。

本轮完成的是用户新指定的前置迁移。RocketMQ双工作流、任务lease/outbox与后台隔离计算尚不能据此称为完成；附件仍是原有Java线程池异步，知识库CLI仍是顺序计算，但持久化已经通过Java数据库接口。

## 2. 实际环境与数据对账

| 项目 | 实测结果 |
| --- | --- |
| Java框架 | Java21 / Spring Boot3.5.16 / MyBatis Starter3.0.5；原JdbcTemplate业务调用经内部MyBatis绑定参数适配器，新文档/附件/目录使用专用Mapper |
| MySQL | 本机原生8.0.43，项目独立目录及13306端口；`javaqa`为迁移数据，`javaqa_verify`为回归隔离库 |
| Milvus | 现有项目独立服务器2.3.15，Java SDK2.3.11；新Evidence集合`javaqa_evidence_java_v1`，旧集合保留 |
| 旧H2业务 | 首次插入107行；重放全部107行一致并跳过，无新逻辑记录。含1个用户、10个Chat、10条消息、1条空间授权、85条来源映射；原活跃附件0 |
| 文档 | 85份完整JSON逐份往返一致；771个词法chunk、746个章节结构存MySQL |
| Evidence向量 | 771条逐项FP32摘要一致：`45bc98a151a584a519e5ba8c5d963a10879f907f1636e283e6baee220c1702f4`；重放后仍为771条 |
| 历史数据 | 510个文件、25,753,655字节，原始二进制与摘要归档MySQL；旧功能未激活，原文件保留 |
| Section向量 | 旧配置所指集合不存在；明确记缺失，未伪造迁移或重算。746个章节结构已存MySQL |

文档指纹：`6ec70964e595368e9f0c3df76a25a601e5ad691cc271655dae2848d8e709a797`。历史文件指纹：`3a4975732c801955c2a1d1a26a0e2674d058ed352a89da00b25b22c6cc6f2f92`。完整数值记录在 `artifacts/performance/JAVA-PERSISTENCE-20261029-V1/real-data-import-3.json`，不包含正文导出。

旧SQLite/Topic/Research/附件数据作为不可执行二进制归档，不能成为当前授权、Memory或检索来源。来源目录与授权按原记录保留，没有扩大dev-user或员工权限。附件新写入使用同库密文BLOB与原AAD/version/hash校验；没有继续写`.blob`文件。

## 3. 已执行的验证

| 验证 | 结果与实际边界 |
| --- | --- |
| 改动前Java基线 | 59项通过；只作为组件回归基线，不是吞吐基线 |
| 最终Java + 实际MySQL | `backend-final-source.log`：112项，0失败/错误，30跳过；82项实际执行。MySQL专属7项通过，含大附件密文BLOB、文档/词法往返、幂等/版本冲突、事务回滚、权限提交后失效和身份/空间/execution拒绝 |
| Agent | `agent-frozen.log`：472通过、1跳过；均为受控生成提供者，不是答案质量验收 |
| Toolset/Pipeline | `pipeline-toolset-regression-3.log`：400通过；解析算法、上下文/重排与RPC隔离夹具，不代替真实MySQL验证 |
| 前端 | 79测试通过，vue-tsc退出0，静态build退出0；保留已有chunk体积提示，没有浏览器人工验收 |
| 真实BM25检索 | 85文档/771chunk，4个英语问题Top5一致，最大分数差0；数据库授权chunk与受控旧索引对比 |
| 真实向量查询 | 3个既有向量作为查询，旧/Java Milvus Top5一致；最大分数差约2.75e-8 |
| 真实生成/外部评分 | 调用0；没有模拟答案持久化，也没有进行流式容量测试 |

Java命令通过 `mvn -f backend/pom.xml -Djavaqa.build.directory=... test`，实际MySQLURL/账号/口令通过专门环境变量提供，未写入日志。Agent从`agent/`运行`python -m pytest`；组件在根目录运行`python -m pytest -c agent/pytest-packages.ini`；前端从`frontend/`运行规定三项命令。30项跳过包含其他会话新增的可选外部基础设施测试，不能把它们计作已通过的Redis/RocketMQ验收。所有原始日志保留。

## 4. 失败与修正

1. MyBatis首轮有手工测试未设databaseId，修正H2测试配置；保留首次59项中的1错误日志。
2. 附件BLOB映射首轮错误，以及旧测试仍读取文件/清理时违反外键，改为显式byte[]结果映射与数据库验证。新增真实MySQL大附件/AAD篡改回归。
3. 新控制器曾直接访问事务代理字段，导致null；改为直接注入Mapper/Store，不读CGLIB代理实例字段。
4. MySQL出现重复V3迁移编号：另一会话已增加Chat迁移，删除本轮重复兼容文件，保留对方迁移。其他会话已有代码保留。
5. Docker拉取8.4.7镜像遇网络EOF，两次失败保留；改用隔离的已安装MySQL8.0.43，不修改机器现有数据库服务。
6. Agent两轮收集失败来自残留旧Wiki导出/无用import；移除旧存储入口。初轮正文新鲜度断言与现有企业版本容忍契约不符，改为验证索引元数据不被当前正文覆盖。包回归的GPU精度环境泄漏通过明确CPU/fp32夹具修正，没有改模型算法。
7. 真实迁移首轮旧SDK的numpy.float32不能JSON序列化，转为普通float后重放；数值按FP32逐项验摘要，不靠格式看似相同判定。
8. 原Section集合不存在造成第二轮停止，核查实际集合后把可选缺失显式记录，严格保留Evidence缺失硬失败。
9. 真实检索核验首轮运行JAR被共享target后台构建覆盖，出现类加载错误/超时；该核验无效。改为独立build目录和固定JAR副本，第二轮对账全部通过。
10. 首个旧库迁移的退出时序产生应用关闭警告；已修正为ApplicationReadyEvent后执行及先关闭调度器。107行在该次已提交，后续迁移对账确认没有重复/丢失。

11. 归档前另一会话ModelQuotaLedger/ModelGuardRedisTest发生最后两处写入；保留先前冻结记录，另建final-source指纹、固定JAR和112项回归日志，真实检索重新对账通过。新增的三项外部Redis回归在本轮仍跳过，不作为模型限流功能验收。

这些失败没有从记录或样本中移除；成功重跑使用新日志/结果文件，未覆盖首轮。源码移除前已校验旧Python实现ZIP；旧表定义保留为不自动执行的SQL历史，未删除任何原始数据/权重/卷。

## 5. 限制与下一步

本轮没有JMeter混合负载、长期稳定性、真实答案质量或新QPS结论；新增RPC、MySQL容量、BM25按授权范围内存编译的成本需要新基线。部门空间配置也由MySQL对象表持有；事务提交后失效权限缓存，遗留文件仅能作为显式迁移输入。SQL词法分页先按Java授权doc_ids过滤，再分页，不暴露未授权游标。

当前内存索引缓存上限8组，revision仅用于内容读模型失效；每次问答仍取Java当前空间范围，模型/Reader/Memory不比较正文最新版本。迁移导出工具对大于等于16000条的向量集合明确拒绝，需另做游标版本。

默认H2兼容路径保留；本机组件环境已切换到已验证的MySQL与Java集合。加密密钥不轮换。原H2/JSON/旧集合保留，不能把本轮新写入数据靠切回旧副本回滚。运行与备份步骤见 `scripts/migrations/README.md`。源码/台账与本地证据未自动Git提交或异地备份；archives与数据库/密钥需分别迁移。

最终运行源码指纹：`ab25727f5aaaaaf03829f6ed86e0f7002a87fb589b773418723daf6fafa0abbe`；固定JAR：`d1482dc20efac12f0c084812f22348df2f65244ef52c4a00e05f2b8e21443dcd`。最后核验使用`real-data-parity-final-source.json`，不是共享target中的可变文件。旧会话追加路径在行锁内以MAX(seq)+1初始化新序号，迁移记录无需重写历史消息。验证服务结束后停止；MySQL和项目独立Milvus保留供正常启动使用。

下一阶段才在该Java持久层上实现RocketMQ文档/附件双队列、outbox/消费幂等、条件发布和资源隔离；本轮不能提前声称已消除大文件/后台计算对问答的全部阻塞。
