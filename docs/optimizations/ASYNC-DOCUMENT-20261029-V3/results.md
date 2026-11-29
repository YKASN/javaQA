# 实施与验证结果：文档异步 V3

## 1. 结论和范围

2026-10-29，功能及真实基础设施恢复链路通过。知识库切块、Embedding、候选向量写入及条件发布，和会话附件文本提取，已经分别接入 RocketMQ。Java/Spring Boot 使用 MyBatis/MySQL 保存业务状态、原件、任务、outbox、额度和构建记录；Java SDK 管理 Milvus。Python 只执行隔离计算，通过受保护 RPC 核对实时任务句柄。

两个接受开关默认关闭。此次在独立开发验证配置中启用，没有修改普通运行配置来自动上线。最终私有 Java/计算进程已停止，积压为零；项目 MySQL、Milvus、原生 RocketMQ 和独立 Redis 保留运行，数据均保留。没有提交、推送或合并。

**本版没有正式 JMeter 混合负载、问答尾延迟、长期容量或答案质量验收，不能声称 QPS 提升或在线问答已完全不受大文件影响。** 后台计算已移出在线接口/执行池；上传网络、hash、加密、BLOB 入库，以及共享数据库、磁盘和 Milvus 仍有成本。

## 2. 具体实现

- 接受事务同时写输入/密文原件、job、outbox 和积压预占。唯一 dedup key、资源序号和条件更新限制重复接受、乱序覆盖与旧 worker 发布；lease/fence、心跳、有限重试、绝对期限及巡检处理崩溃窗口。
- 两条 Topic/group 各一个执行槽。独立 Python 服务使用 CPU 子进程，线程和 CPU 亲和性各限制到 2，Embedding batch=8，每棵子进程树 6 GiB 内存上限，KB/附件墙钟上限分别 900/300 秒。没有调用在线 Agent 模型池或真实生成 API。
- Redis 记录带 owner/TTL 的处理中键和输入摘要成功提示；命中仍检查 MySQL 终态。Redis 不可用时由 MySQL 继续控制领取与发布。成功发布后再 ACK，ACK 丢失可安全重投。
- Milvus 使用独立 build 物理 ID 和稳定 chunk 主键。Java 分批写候选、逐项读回核对，短事务切换正文/词法/目录/active_build_id 与任务终态；候选不参与检索。旧完整构建保留，TopK 前按当前授权文档及请求构建映射过滤。旧请求可继续读旧构建。
- 当前 actor/execution/site+space 检查保留；构建映射不授予权限，也不把企业内容更新变成正文新鲜度拒绝。附件完成时锁定当前附件与用户行，并检查 owner、启用状态、版本/hash、范围/chat、删除及到期；提交回调后再次检查 lease/deadline，过期即回滚。
- 前端识别 queued，退避轮询；未就绪附件不能进入既有选用流程。超额返回 429，不能转为同步解析。旧正文/向量/catalog 写入口在异步构建存在后也不能绕过发布流程。
- MySQL 新增 V7 任务/构建迁移，V8 将附件提取结果改为 LONGTEXT；既有历史 SQL 和数据保留。

## 3. 被测环境与源码

| 项目 | 实际值 |
| --- | --- |
| 拓扑 | 一台机器、一个私有 Java API；开发数据验证 |
| MySQL | 原生 8.0.43，127.0.0.1:13306；独立 test2/live schema，utf8mb4_bin |
| RocketMQ | 原生服务端 5.3.2 / Java 客户端 5.2.2；Nameserver 29876、Broker 21911、Proxy 28081 |
| Broker 存储 | 本版独立 D 盘目录，SYNC_FLUSH；原 C 盘尝试保留 |
| Redis | 独立容器 javaqa-async-document-v3-redis，26379；幂等提示无需持久化 |
| Milvus | 本项目 19539；新集合 javaqa_async_v3_evidence / javaqa_async_v3_sections |
| 计算 | 本地 bge-small-en-v1.5，384 维，强制 CPU，离线权重 |
| 授权 | 正常 Session/CSRF；dev-user 已授权 RAG=1867781；维护写入双 token |
| 验证背压配置 | 每工作流最多 3 个待完成任务，每附件 owner 最多 2 个；普通默认分别 100/4 |

共享工作区其他会话仍有修改。最终 Java 来自独立源码快照构建，完整指纹为 `f4a476c7075a6f3c35b129fe2a3a819488f8a3df0e14b2e1667b4f9043ecedf3`；最终 JAR SHA-256 为 `46b41782c2a4e229c6fac962edd4366b709711bfa4c84b5326c75d71a47bbde2`。`source-snapshot.zip`、`frozen-source-complete.json`、补充前端/测试/配置指纹及 `runtime-final.jar` 随证据归档；不是仅以 dirty HEAD 代替被测代码。

原始目录：`artifacts/performance/ASYNC-DOCUMENT-20261029-V3/`。配置与模型/依赖摘要见 configuration.json；不包含真实密钥、文档正文、原件、模型或运行数据库。完整真实文档输入 SHA-256：`30def18a7fe57f07ffb28326631533f3f177c64c0e747a942aab95c2c0695cec`。

## 4. 自动化验证

| 验证 | 最终结果 | 能证明的范围 |
| --- | --- | --- |
| 改动前 Java 基线 | 112 项中 75 通过、37 跳过 | 本轮基线源码下组件可运行，不是容量基线 |
| 最终冻结 Java test/package | 201 项中 **108 通过、93 跳过**，0 失败/错误 | H2、实际 MySQL、实际 MQ 与现有组件回归；日志 backend-frozen-3.log |
| 实际 MySQL | 19 项通过，包含上行总数 | 12 项异步及 MQ 测试、7 项既有持久化回归 |
| Agent | **472 通过、1 跳过** | 现有身份/证据/计算契约回归；agent-1.log |
| toolset/data-pipeline | **410 通过** | 解析/检索契约、纯计算、真实中文子进程 UTF-8、构建映射；packages-3.log |
| 前端 | **79 通过**；vue-tsc 与 build 退出 0 | queued 相关改动及既有静态回归；无人工浏览器验收 |

93 项跳过来自其他可选 Chat cache、Model guard、Chat history 专项配置，本轮未配置它们；不计为通过。真实 MQ 测试重复投递同一个 job，确认仅一次有效尝试和发布；其中计算/向量为替身，只证明协调，真实模型另见下一节。

异步回归包括 100 次并发重复领取、过期 lease/旧 fence、发送/ACK 崩溃窗口、乱序/删除/幂等冲突、额度和到期归还、部分向量失败保留旧构建、旧快照和 TopK 前过滤、附件原件与任务同事务、删除/修订/重试/禁用用户保护、有限失败终态。新增 17 MiB 提取结果在 H2 和真实 MySQL 中不截断，证明 LONGTEXT 修复；不等同于任意格式大文件解析容量。

主要复现命令（密码只通过环境传入，详见 runbook）：

```text
backend/: mvn -B -Djavaqa.build.directory=<独立绝对目录> test package
  JAVAQA_MYSQL_TEST_URL/USER/PASSWORD 指向隔离 utf8mb4_bin 测试库
  JAVAQA_MQ_TEST_ENDPOINT=127.0.0.1:28081
agent/: <项目 .venv Python> -m pytest
仓库根: <项目 .venv Python> -m pytest -c agent/pytest-packages.ini
frontend/: pnpm test
frontend/: pnpm exec vue-tsc -p tsconfig.app.json --noEmit
frontend/: pnpm build
仓库根: <项目 .venv Python> scripts/testing/async_document_acceptance.py --base-url http://127.0.0.1:28089 --document-file <ignored真实开发文档> --output <新结果路径>
仓库根: <项目 .venv Python> scripts/testing/async_fault_acceptance.py --runtime <本版ignored私有runtime> --output <新结果路径>
```

前端检查在最终 Java 冻结前完成；附件组件修改时间早于这些检查，组件指纹另存。完整仓库还有其他会话的并行变更；本版通过结果不为它们提供全部验收。

## 5. 真实模型与故障恢复

最终固定 JAR、真实 MySQL/RocketMQ/Milvus、本地 Embedding 和真实解析一起执行；原始结果为 real-system-final.json 与 faults-final.json。

| 场景 | 实际结果 |
| --- | --- |
| 真实开发文档两次构建 | 各尝试 1 次，各 1 Evidence + 1 Section；新构建可见 |
| 重复提交 | 返回同一个 job |
| 发布后旧请求 | 仍能读旧文档构建并检索相同旧 chunk；新请求选中新 build |
| 可见 chunk ID | 无重复 |
| Redis 停机 | 附件仍由 MySQL 控制并完成 |
| 计算进程停机 | 两个附件耐久接受，第三个因 owner 积压额度返回 429；恢复后均成功 |
| Java 重启 | 已接受附件成功恢复，解密下载的原件逐字节相同 |
| 5 MiB 文本附件 | 5,242,880 字节，真实加密/BLOB/提取，成功 |
| 最终额度 | 两种工作流 pending_count=0、pending_bytes=0 |
| 生成与外部评分 | 0 次 |

仅作功能样本的耗时：小附件接受 94 ms、完成 3188 ms；两次知识库构建分别 24547/14266 ms；5 MiB 附件接受 844 ms、完成 3516 ms。它们没有 P95、持续吞吐或 before/after 含义，不能推算大文件对问答的影响。

最终 live 库累计保留 13 个附件成功任务、4 个 KB 成功任务及早期 UTF-8 故障的 1 个 KB 失败任务；18 个 outbox 均 DONE。该累计含中间验证，不把失败删除后展示“全成功”。状态接口的故障计数是进程内计数，Java 重启后为零；不能用最终零值否认之前故障。

## 6. 失败、恢复与排除

| 原始尝试 | 原因与处理 |
| --- | --- |
| compile-1 | PowerShell 拆分未整体引用的 Maven -D 绝对路径；使用结构化子进程参数后编译通过 |
| backend-1 至 backend-4 | H2 CLOB 序列化、共享会话 V5/V6 编号冲突、MySQL INSERT IGNORE 锁升级死锁，以及新库默认排序规则与 V1 外键不匹配；分别修复类型/upsert、使用 V7、新建 bin 测试库；失败库和日志保留 |
| RocketMQ Docker 拉取 | EOF；改用固定官方 Maven 依赖的原生服务，本轮没有容器 MQ 部署通过声明 |
| 原生 Broker 启动/发送 | 无效启动参数、其他进程占用原计划端口、C 盘磁盘保护；改用 ProxyStartup 和独立端口/D 盘存储，没有停止别人的进程或抬高磁盘保护阈值 |
| backend-6 / backend-7 | 真实发送因磁盘保护失败、Proxy 拒绝过短轮询期限；修正运行配置和 10 秒轮询后真实 MQ 测试通过 |
| real-system-1 | Windows 子进程默认 GBK 无法解析中文 JSON，自动重试最终失败；固定 UTF-8、增加中文子进程回归，后续中间及最终真实运行通过 |
| packages-1 / packages-2 | 跨组件 pytest fixture 影响 RPC 契约测试；隔离测试函数引用后，最终 410 项通过 |
| backend-final 后源码漂移 | 其他会话继续修改共享文件；另取源码快照构建，不覆盖其他会话代码 |
| backend-frozen | 快照漏拷 pom.xml，Maven 未进入项目；补充 POM 并保存完整指纹 |
| backend-frozen-2 | 验证实例在会话间停止，19 项 MySQL 初始化连接拒绝；按原配置恢复项目实例，未改被测代码；backend-frozen-3 通过 |

backend-5/8/9/final、中间真实系统及 faults-1 等通过记录也保留，不覆盖成最终结果。共享验证库 javaqa_verify 的早期编号冲突不通过 repair/删表来隐藏；本版后续使用独立库。

## 7. 尚未验收与运维边界

1. 没有 JMeter 的在线问答+后台任务混合负载、突发/长期积压或恢复容量结果。后续须使用真实授权检索、独立 3–4 秒生成模拟器，区分接受与完成耗时，并记录可比源码/预算；不调用真实生成或外部评分。
2. 只实际验证文本附件；未对 50 MiB 上限、扫描 OCR、复杂办公格式做完整容量与耗时验收。CLI 来源文件解析仍在提交者本地，后台承担知识库切块/Embedding/索引和附件文本提取。
3. 历史/候选 build 不自动清理。待处理额度有界不代表 MySQL/Milvus/Broker 磁盘无限有界；需监控和后续验证保留/清理工具。
4. CPU/进程/内存限制减少后台争用，但共享 I/O、数据库和索引仍可能影响在线问答；没有测得改善百分比。
5. 旧构建保留不等于一键业务回滚。正文、词法、目录和指针需一致恢复；本版不自动退回旧 writer/H2。开关关闭后先排空/取消任务。
6. 证据归档不含业务数据与密钥。迁机须另备份 MySQL、Milvus、Broker 和附件密钥，同时迁移受保护 archives 并核对 SHA-256。

## 8. 记录入口

本版延续 JAVA-PERSISTENCE-20261029-V1，完成先前 ASYNC-DOCUMENT-V2 因持久层前置而中止的功能范围。计划、学习文档、手册、全部失败/重跑日志、源码快照和固定 JAR 纳入 `ASYNC-DOCUMENT-20261029-V3` 的独立历史与不可覆盖归档。登记结果见 `docs/testing/performance/history/ASYNC-DOCUMENT-20261029-V3.json`；保留旧记录和原始分数。
