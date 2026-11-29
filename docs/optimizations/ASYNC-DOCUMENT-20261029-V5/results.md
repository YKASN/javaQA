# V5 修复结果：运输与恢复验证通过，容量门槛仍失败

## 1. 结论

完成异常consumer重建、在线JSON/模拟器连接管理及HTTP/1.1适配，并修复验收启动器的端口、排序规则、metrics鉴权和解析器冻结遗漏。没有放宽Java32/queue16/per-user3/wait15s，没有启用拒绝豁免。普通异步接受开关仍默认关闭。

Broker恢复功能样本在启动命令后32.97秒完成，低于本轮60秒目标。最终真实附件和两次KB构建通过，旧快照保留、重复提交返回同任务、可见chunk无重复、额度归零。

最终JMeter仍未通过：720次中534成功，186次model_user_limit，503为0，成功P95=12092ms。Python RPC和独立模拟器各完成537次（含3次预热），未观察到运输错误。零拒绝门槛未满足，因此没有混合或长期容量成绩，也没有延迟改善结论。

## 2. 定位与实际改动

| 问题 | 证据与处理 |
| --- | --- |
| V4每用户429 | 重建JTL时序，36次拒绝均对应同员工已有3个未完成请求。保持既定保护，不将其改成成功 |
| Python RPC EOF/reset | Java JSON RPC采用32连接上限、空闲寿命2秒、空闲有效性检查、绝对deadline和执行取消；禁止自动重试/重定向 |
| 模拟器503及协议警告 | 首次候选Python RPC无错误，但模拟器仍出现1次simulator_unavailable。最终模拟器也使用同一JSON运输契约；PythonClient其余JDK请求固定HTTP/1.1。最终两个服务unsupported upgrade警告均0 |
| 异常分类可比性 | Apache连接关闭/无响应仍归入io_eof_or_reset，不靠归类到other掩盖错误 |
| Broker约一分钟后推进 | V4 Proxy重启后出现settings为空异常。receive失败撤销该kind consumer，限制重建频率并重建订阅；旧client在有界独立关闭线程处理，不阻塞另一kind/outbox |
| 错误的就绪判断 | 启动器先拒绝被占用端口，再检查自己的子进程；占用端口负例通过 |
| 新库迁移不兼容 | MySQL新schema必须utf8mb4_bin；在Flyway前检查。错误库保留，另建库，没有改历史迁移 |
| metrics与源码冻结 | 补Bearer头；补顶层data-pipeline/parsers包，正式源码采集纳入该目录，启动器缺包时提前拒绝 |

这些改动不证明V4两次EOF的唯一根因。历史日志没有线级网络记录；空闲连接竞争和h2c协商是不应混为既定因果的机制。受控测试验证修复行为，实机短样本记录有无错误。

jar-baseline-differences.json核对最终JAR：仅PythonClient、RocketAsyncTransport及其内部类、RpcTelemetry、SimulatorClient发生变化，新增JsonRpcTransport及Reply；其余原有Java类字节码与V3一致。observed-model-budgets.json核对V4/V5实际预热观测，CUDA、重排8/FP16/线程8、embedding4/FP32及tool32/pending16一致。最终186次429也全部在客户端时序中对应同员工已有3个成功请求未完成，见final-user-limit-audit.json。

## 3. Java、工具和真实功能验证

冻结V3/V4完整检索树，只叠加本次修复。首次全量Java回归207个：95执行通过、112个条件测试跳过；最终完整冻结版本再做全量211个：99执行通过、112个条件测试跳过，失败/错误0，原始XML另存final-full-test-reports.zip。最终Java定向25个也全部通过，包括连接空闲回收、截断响应不重放、响应头/响应体deadline、执行撤销、SSE取消、单carrier下回调可运行、模拟器不发h2c升级、准入额度和consumer重建。最后JMeter工具36个通过。未把旧Agent/前端成绩当作本轮重跑。

单carrier诊断通过，因此没有据此假设新增平台线程编排层。原始编译、测试、失败工具调用均保留；一次通配Map测试断言类型错误已修正，不冒充运行时缺陷。

real-system-final-2.json使用同一真实开发文档，输入SHA-256为30def18a7fe57f07ffb28326631533f3f177c64c0e747a942aab95c2c0695cec。附件接受47ms、完成2093ms；两次KB构建15781/14281ms，各尝试1次，Evidence/Section各1条。重复提交同任务、旧快照可检索、新构建被选择、可见chunk ID唯一，真实生成0。这是功能样本，不是大文件或P95成绩。

infrastructure-1.json及fault-audit.json验证Broker关闭期间耐久接受和独立数据库连接故障：

| 故障 | 结果 |
| --- | --- |
| Broker重启命令到完成 | 32969ms，尝试1次，原件一致；本轮功能样本满足命令起算60秒目标 |
| 数据库代理恢复到完成 | 26344ms，尝试1次，原件一致；MySQL时间戳验证接受 < 停代理 < 确认不可达 < 恢复 < 领取 < 完成 |
| 最终额度 | 两类pending_count/pending_bytes均0 |

数据库故障不是mysqld重启验收。Broker测量使用首个候选JAR；broker-code-equivalence.json证明其RocketAsyncTransport字节码与最终JAR完全相同。没有将一个样本扩展为长期可靠性保证。

## 4. 两轮正式在线结果

均由scripts/performance/jmeter/run.py注入：Fast、10独立员工、签名SSO/Session/CSRF、显式RAG=1867781授权、4RPS/180秒、drain65秒、warmup0，另有3次真实预热。20条既有英文问题重复使用，真实85文档/771向量，独立3–4秒模拟器，真实生成/外部评分/assistant持久化均0。每员工72次，拒绝豁免关闭。

| 样本 | 成功/请求 | 每用户429 | 503 | 成功P95/P99 ms |
| --- | --- | --- | --- | --- |
| V4历史，仅引用 | 682/720 | 36 | 2 Python RPC | 6441/7463 |
| V5候选B：online-preflight | 608/720 | 111 | 1模拟器 | 9131/10373 |
| V5最终：http1-recovered/online-preflight | 534/720 | 186 | 0 | 12092/13042 |

两轮V5都因failed_or_empty_context_probes退出1，没有改门禁。候选B中612次Python RPC全部成功，模拟器仍失败一次；后置metrics采集缺Bearer而401，原始JTL、summary、Java快照仍有效，未补造已退出模拟器的计数。

最终Python RPC537/537成功，所有I/O/upstream/other异常类别0、active0；模拟器完成537、拒绝0、active0。Java active_peak30、per_user_inflight_peak3、queued_peak0，最终active/queued/tracked_users0，186次拒绝与JTL一致。SQL核对10个用户、10条设置消息、assistant0、async_jobs0。没有注入更重后台负载。

最终成功P95虽低于15秒，零拒绝条件失败，不能称4QPS通过。最终拒绝更多、延迟更高，不能宣称性能改善。期间发生磁盘耗尽、Docker故障和存储部署变化，环境不满足延迟因果比较条件；环境ID字符串不能代替storage-copy.json等实际指纹。不能据这些结果断言整机CPU、GPU或Java32总预算饱和。

## 5. 环境故障、恢复与保留

构建时C盘空间耗尽导致命令未启动。将明确属于本轮及V3的可再生JAR/构建缓存移到D:/javaqa-runtime/ASYNC-DOCUMENT-20261029-V5，保存路径/摘要映射，旧archives未删除或迁移。

Docker Desktop进程存在但引擎查询无响应，普通restart超时；验证进程身份后重启Desktop及仅docker-desktop发行版。恢复后MinIO明确报告C盘低于最小剩余空间阈值。停止本项目三个索引依赖，将208个etcd/MinIO/Milvus存储文件完整复制并逐文件校验到D盘，用独立compose项目javaqa-async-v5-storage启动。原C目录、旧容器保留，阈值不降低。MySQL13306、原生RocketMQ及其D盘存储未因此停止或重置。

最终771向量FP32摘要仍为45bc98a151a584a519e5ba8c5d963a10879f907f1636e283e6baee220c1702f4，文档身份摘要也与V4一致。旧C目录已是冻结备份，新写入在D盘；不能直接切回旧容器，否则可能与当前MySQL构建指针不一致。

保留的中止/负例包括：根目录误调用Maven；测试断言编译错误；端口占用；排序规则错误的部分迁移库；metrics401；磁盘满构建；Milvus不可达时导出500；冻结计算目录缺parsers导致附件三次失败。均未重置历史、删任务或手工改成成功。

缺parsers纠正了此前“完整源码”表述的范围：先前快照覆盖在线检索，未覆盖后台解析器包。补16个解析器源码，受控子进程探针通过后真实链路重跑通过。在线结果不依赖此包，原始快照/成绩不回写；后台最终源码以source-manifest-compute.json与补充ZIP为准。

## 6. 指纹、复现与当前服务

最终JAR SHA-256：2b5171db2fe79672af91486104f436452bbd07fb91516c7f0b7ab4312157cb37。在线完整源码清单摘要99e9e8940eafb3de316b93c5e9a448e129d43a9cfb4820a3c973d16118667222；加入解析器及工具修正后的清单摘要f47b74f8747c706fa33848b12dd293dedd2964a0f5dbb0468b157bc84b8d921b。complete-source-final.zip含最终JAR和在线树，compute-source-supplement.zip补齐最终后台目录；早期候选、源码与失败日志另外保留。

被测实现是冻结版本加修复；共享工作区另有7个后端文件与之不同，见workspace-scope.json，本轮不作为那些变更的运行时验收。修复源码同时应用到共享工作区。

共享工作区另做了mvn -DskipTests package，类型集成编译通过；该构建没有执行测试、没有部署，不代替上述冻结版本的运行记录。

```powershell
$env:AI_QA_ACCEPTANCE_VOLUME_ROOT='D:/javaqa-runtime/ASYNC-DOCUMENT-20261029-V5/infrastructure'
docker compose -p javaqa-async-v5-storage -f deploy/compose/acceptance.yml up -d
```

不要启动旧C盘索引容器与新栈争用端口，也不要对已填充的性能schema重跑初始化。新性能运行要新schema/集合/输出，schema使用utf8mb4_bin，并使用最终补齐的冻结树。私有配置、身份cookie、源正文、运行库和模型不进入证据归档。迁机必须保存D盘索引、业务库/密钥及artifacts/performance/archives并核对摘要。

四个依赖容器、原生MySQL/RocketMQ保持运行；性能Java/Agent/模拟器/后台进程在排空后停止。最终私有Java28089与冻结CPU计算28085保留，状态在.cache/async-document-v3/live-state.json；compute_script字段给出实际冻结脚本路径。普通应用配置未启用性能模式或异步接受。

## 7. 剩余验收范围

未完成10员工4RPS零拒绝目标、混合负载、三轮配对、30分钟稳态/突发/热点、大文件/OCR全格式容量、答案质量和浏览器验收。运输修复不能替代容量优化；现有每用户3不变时，后续需要在新协议中定义可承载的员工到达模型或优化服务时间，并重新建立同环境基线。V3/V4的证据和历史分数均未改写。
