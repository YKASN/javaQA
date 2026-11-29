# 当前完整工作区日常部署 V2

日期：2026-10-30。本次按用户再次要求重新部署当前完整工作区，为跨会话统一整合提供日常运行基线。V1记录保留；当前入口为`D:/javaqa-runtime/javaQA-daily/runtime-state.json`，部署收据位于`D:/javaqa-runtime/WORKSPACE-DEPLOY-20261030-V2/`。

## 1. 当前运行

| 组件 | 当前方式 |
| --- | --- |
| 前端 | 当前frontend源码，Vue/Vite，http://127.0.0.1:5173 |
| Java | 当前backend源码，Maven spring-boot:run，http://127.0.0.1:8080 |
| Python | 当前agent/serve.py及toolset/data-pipeline源码，http://127.0.0.1:8000 |
| 业务库 | 原有MySQL 127.0.0.1:13306/javaqa |
| 索引 | 原有D盘javaqa-async-v5-storage Milvus/etcd/MinIO |
| 日常构建、日志、临时目录 | D:/javaqa-runtime/javaQA-daily/ |

普通backend/.env、agent/.env、frontend/.env与部署前逐份摘要一致，密钥及默认功能开关不变。完整工作区实现一起部署，不意味着主动开启可选缓存、异步、性能或模型保护。没有使用冻结功能JAR，没有提交/推送/合并。

新launch为`launch-20261030-134114-506299`，实际Python supervisor为8724。以launch/processes.json和runtime-state.json记录为准，不以Start-Process返回的外层launcher PID作为停止目标。Java启动前清理了明确的日常backend-build编译目录，再从当前源码完整编译，避免已删除源码的旧class残留。

## 2. 切换前后验证

| 检查 | 本轮实际结果 |
| --- | --- |
| mvn test，从backend运行、独立D盘输出 | 248项：127执行通过，121可选条件跳过，失败/错误0 |
| python -m pytest，从agent运行 | 478通过、1跳过 |
| pnpm test | 18文件、79测试通过 |
| vue-tsc / pnpm build | 均退出成功，构建输出在D盘；保留已有chunk体积/注释提示 |
| 三项日常服务 | HTTP200，Java/Agent ready，Agent retrieval_ready=true |
| 前端代理Session/CSRF/Chat读取 | 未登录401，缺CSRF403，正常开发登录后10条Chat可读 |
| 内部共享索引隔离 | 浏览器Session不能替代内部凭证，403 |
| 普通性能端点 | 404，未启用性能profile |
| 当前Java/MySQL共享BM25诊断 | 85份授权文档、771块、Top5可读；同进程共享复用、空范围拒绝且不重建 |
| 当前Java Milvus SDK诊断 | 零查询向量返回5条授权结果，仅连通性验证 |
| 数据与迁移 | 前后85文档/771块/10聊天/10消息；Flyway仍为8、各历史迁移成功，无新增迁移 |

源码快照738文件，SHA-256为`1cc36fd34a2dd68017e1552bcb89f5406e5fe4aa3f1244ac0fd9691d64fe52de`；验证前后源码完全一致。workspace-source.zip及清单位于D盘收据目录，不含已填充环境、数据库、模型或原始文档导出。数据库单事务dump与组件配置在private-backup，不能提交到Git或公共证据归档。

BM25为独立只读诊断进程，不代表在线Agent的缓存热度或延迟成绩。没有调用真实生成/外部评分，没有新建消息或模拟答案，没有浏览器视觉/答案质量/JMeter容量验收。

## 3. 启动失败与依赖恢复

早期启动未达到就绪，日志与启动记录保留，没有算作成功。最终明确捕获Java在Flyway连接原生MySQL时Connection refused：13306未监听。使用已有`scripts/migrations/start-local-mysql.ps1`恢复同一原生实例，没有初始化、重置或迁移数据库目录；随后应用启动成功。

首轮实际向量检查返回500，Java SDK报连接超时；此时Docker引擎未运行。启动Docker Desktop后，核对现有三个索引容器的bind mount均指向`D:/javaqa-runtime/ASYNC-DOCUMENT-20261029-V5/infrastructure/`，再启动原有etcd/MinIO/Milvus及已有项目async Redis。未启动旧C盘冻结索引容器，没有重建集合或复制旧备份覆盖当前数据。恢复后同一只读向量检查通过；首轮失败记录保留。

不能把这些现象归因为应用源码缺陷，或声称已查明基础设施停止的根因。本次没有改变Docker/原生服务的机器重启自动恢复策略。

## 4. 旧JAR与历史保护

V1已经删除31个旧独立javaQA应用JAR/.jar.original。本轮在切换前及就绪后各扫描一次明确项目目录，验证BackendApplication类标记，均发现0个遗留应用JAR；本轮没有再次删除文件，也没有把依赖JAR当成应用包清理。

既有324个不可覆盖ZIP归档均逐份验证SHA-256未变化；数据库、模型、环境、源码快照、视频、原始结果和卷保留。旧.cache Java/live-state仍是retired状态，不能按旧独立JAR记录恢复运行。

## 5. 后续统一整合与启停

整合Java/Python源码后应一起重启；前端使用Vite HMR。不要同时再起第二个Java API。

```powershell
./scripts/stop.ps1
# 原生项目MySQL未运行时，恢复同一实例，不做初始化：
./scripts/migrations/start-local-mysql.ps1
./scripts/start.ps1
```

stop.ps1校验实际supervisor、workspace与runtime参数，只停本轮应用树，不停止MySQL/索引容器。日常启动需要Docker引擎和当前D盘索引栈已运行；不要启动旧C盘备份容器。数据库/密钥/当前索引必须一致地备份，不能只回切任意旧JAR或旧目录。

部署收据包含完整测试日志、源码/配置核对、数据前后计数、进程清单、所有中止启动与探针失败、JAR复扫和归档摘要检查。本次只更新日常runtime-state指针；V1收据保持原样。
