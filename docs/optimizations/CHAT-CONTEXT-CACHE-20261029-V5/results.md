# V5：历史组装与热缓存维护优化结果

## 1. 结果与适用范围

代码优化已完成。历史组装将同一chat的重复归属检查合并为批次前后检查，逐条provenance/当前来源/附件仍验证；parts解析一次复用。Redis保持读取后校验，将续期与版本索引维护合并为一次Lua，正常热读从3次逻辑往返降为2次。没有缓存权限、绕过身份或改历史模式。

三轮同JAR兼容/优化对照在**250ms显式Redis实验配置**下通过：32400/32400正式、10800/10800预热请求成功，全部零窗口SQL回源、无bypass，跨组上下文指纹一致。context P95分别改善45.08%、81.19%、69.61%，客户端探针P95改善39.44%、79.14%、66.04%。这是组合实现的受控读路径结果，不是单项Redis收益或真实知识库/模型容量。

**生产application.yml仍100ms，Redis缓存仍默认关，history仍sync。** 100ms兼容控制组未通过无bypass门槛，单列失败；不能将250ms结果当成默认100ms验收。批次检查与合并维护默认代码路径启用；两个legacy开关可分别回退。没有自动部署已有业务实例。

## 2. 安全边界与实现

| 位置 | 改动及保留规则 |
| --- | --- |
| EvidenceAuthorization.reusableHistory | 批次开始/结束各检查enabled用户、owner、expected revision；结束失败使整批拒绝，不吞成单条false |
| 原verify/verifyProvenance | 仍独立做owner检查，Reader/其他调用方未绕开；只抽取私有依赖校验复用 |
| 每条历史 | schema/complete/依赖类型严格检查；当前知识空间授权照查；附件owner/scope/expiry/status/version/hash等现有路径照查，不跨消息复用附件授权 |
| ChatService.request | 保留403/404/409/410逐条丢弃语义；合法parts只解析一次；snapshot和模型/发布/execution检查未改 |
| ChatCaches | Pipeline读List/meta→大小/摘要/hard期限验证→meta比较保护的合并维护；不为未验证内容续期，旧TTL只缩短不延长，索引缺失可重建 |
| 元数据与DTO | 缓存格式仍chat-content-v2；私有聊天/详情使用前后权限与版本确认；新旧开关通过方法读取实际Spring目标对象状态 |

该层原来每N条有效复用历史调用N次Store.owned（每次2个SQL），现在固定2次，即2N→4。24条历史是48→4的例子；普通messages24已包含当前问题时可复用条数不同。空/仅1条批次会增加少量边界检查，不声称所有首问/极短窗口提速。没有跨请求正授权缓存；企业版本容忍和附件严格检查继续沿用。

## 3. 回归记录

| 日志/源阶段 | 实际结果 |
| --- | --- |
| maven-full-2 | 221项、144通过/77可选环境跳过，package成功；初始核心实现快照 |
| mysql-tests | 30/30真实隔离MySQL HTTP回归通过 |
| verified-boundary-tests-2 | 修正代理开关观测与测试后81/81通过，包含H2/MySQL各30、真实Redis9、授权11、Trace1 |
| 250ms-targeted-tests | 最终异常分类观测补丁后39/39通过，package成功；业务授权代码未再改 |
| tool-tests-250ms | 36/36通过 |

测试覆盖批次前后停用/归属/revision失效、每消息撤权、异常/退休lineage丢弃、跨消息附件过期不复用、24条owner调用恒定2次、两项开关独立内容等价、旧key短TTL不延长、索引缺失重建、数据损坏/部分驱逐、hard期限、晚回填、100并发构建与已有跨员工/CSRF/来源/附件HTTP回归。

不把初始完整快照的144项包装为“最终所有源全量重跑”。各源/日志阶段分别归档；后续探针与分类更改有对应定向回归。未改前端或Python计算运行时，未新增其全量验收或答案质量/浏览器验收。

## 4. 三轮性能对照

单机单Java、MySQL8.0.43/128MiB buffer pool、独立Redis7.4.11/128MiB allkeys-lru，无持久化。30员工各自session/CSRF/private chat，英文手写1/12/100/1000轮历史，messages24、Fast、sync。平均30RPS开放到达、预热60秒再测180秒，同组进程不重启，排空10秒另列。两组都开启缓存、逐请求诊断关闭；同JAR，只改变两个legacy开关，顺序兼容/优化、优化/兼容、兼容/优化。实际开关在预检和阶段探针验证。

| 轮次 | 配置 | context P50/P95/P99 ms | 客户端探针 P95/P99 ms | 成功/请求 |
| --- | --- | --- | --- | --- |
| 1 | 兼容 | 26.036 / 64.446 / 162.256 | 71 / 192 | 5400/5400 |
| 1 | 优化 | 16.196 / 35.396 / 88.534 | 43 / 142 | 5400/5400 |
| 2 | 兼容 | 41.782 / 149.035 / 311.030 | 163 / 339 | 5400/5400 |
| 2 | 优化 | 13.596 / 28.036 / 56.733 | 34 / 72 | 5400/5400 |
| 3 | 兼容 | 37.311 / 97.314 / 189.688 | 106 / 215 | 5400/5400 |
| 3 | 优化 | 16.108 / 29.571 / 61.910 | 36 / 72 | 5400/5400 |

每组delta hit=5401（含结束指标探针1次）、miss=0、origin_load=0、context_sql_load=0，所有bypass/failure增量为0。六个新库各保留15608条种子历史、journal事件0，原数据/消息数量未改变。拓扑及输出摘要指纹统一：8ad075969cd6c8ebeefaa8ac80f9004752b4e4e8865f22ef8e3378c0f399bb88。

三轮均通过预定context P95至少改善20%、客户端P95回退≤5%的候选门槛；没有平均分位数或用最优单轮替代其他结果。每分钟分布在minute-distributions.json，各配对分钟优化P95也更低，但兼容组波动显著，优化组第三分钟仍有抬升；不能称旧版第三分钟原因已经解决或长期平台稳定。

这里客户端是上下文组装探针，不含真实检索/3–4秒模拟生成/完整Chat答案。30身份不是30并发执行；未测最大QPS、长期/突发/写入混合/真实知识库容量。没有CPU剖析，不能宣布整机饱和或CPU利用率降低多少。两项合并测量，不能将全部收益归给Redis，也不是“优化Redis对比优化SQL”的测试。

## 5. 失败、修复与排除

| 尝试 | 保留的结果与处理 |
| --- | --- |
| 初始编译 | 新测试缺JsonNode导入，编译失败；补齐后完整构建通过，原日志保留 |
| 第一次预检 | 直接读取Spring代理字段得到默认值，实际开关验证拒绝，未产生JMeter样本；改成目标方法读取 |
| 新测试反射 | 泛型重载误选Class参数导致4个ClassCast测试错误；显式实例类型后81项通过，失败Surefire ZIP保留 |
| 100ms兼容组 | 5400请求全部成功且窗口SQL0，但redis_read_bypass=12、hit增量5389/5401，未过无降级门槛；没有与优化组比较或作为收益基线 |
| 异常分类 | 增加timeout/connection/invalid_content/other固定类别，不记录错误正文；旧12次未分类，不能追认都由100ms超时造成 |
| 250ms配置 | 在启动前追加修订协议，双方同配置，生产默认不改；仍要求零bypass，不反复放宽至通过 |

V4磁盘/容器故障不并入本版成功样本，也不改写V3/V4证据。所有预检失败、未通过控制组和预热单独留存，不以HTTP成功掩盖缓存门槛失败。

## 6. 指纹、复现、回滚与归档

最终源码作用域java-chat-context-v2，SHA-256：cf1ea8b9ddf4fccf0a52d8f123c0c27e700df7bf0625d26a08302b65b4d63c92。
同一JAR SHA-256：120bb1d007e41c0857a91318a6947a408fee9858235883e61c5d42d24683d95b。冻结D目录无Git元数据，使用源码ZIP及文件摘要；构建/运行前后指纹一致，全部选定manifest匹配。旧未修改源文件封装在baseline-runtime-source.zip，其余修复快照分别保留，不覆盖。

冻结源码运行chat_context_steady.py --comparison implementation --redis-timeout-ms 250 --jar SAME_JAR --redis-port 16412 --employees 30 --rounds 3 --rate 30 --prewarm-seconds 60 --steady-seconds 180 --drain-seconds 10，指定已校验JMeter5.6.3、独立MySQL私有CLI配置/port13316、D临时与全新output。正式执行仍通过jmeter/run.py；manifest包含实际legacy标志和SPRING_DATA_REDIS_TIMEOUT。私有文件不归档，不调用生成/外部评分，不保存模拟答案。

回滚设置CHAT_CONTEXT_LEGACY_OWNER_CHECKS=true、CHAT_CACHE_LEGACY_MAINTENANCE=true并重启目标实例，无schema或cache格式迁移，不清库不FLUSHALL。详见runbook.md。新库与所有数据保留，仅关闭本版测试Java/Redis/专用MySQL；未改原业务库、原checkout或已有运行实例，没有提交/推送/合并。

本版history ID为CHAT-CONTEXT-CACHE-20261029-V5，关联V4。baseline.json只选implementation-pairs-250ms六组正式请求；全部失败和预热另列。档案位于ignored的artifacts/performance/archives，SHA登记docs/testing/performance/history，跨机须复制并校验；若需要原始字节JAR，还需保留D盘build-250ms下原JAR并核对上述摘要。源码、日志、JTL、只读证明、协议与学习说明均留档。
