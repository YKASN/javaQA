# 当前完整工作区的日常部署，2026-10-30

## 当前运行方式

用户明确要求把完整工作区部署到日常系统，删除旧独立 JAR，以便整合其他会话的工作。本次没有使用先前任一功能的冻结 JAR，也没有合并、提交或推送。

| 组件 | 当前地址或路径 |
| --- | --- |
| Vue/Vite，当前 frontend 源码 | http://127.0.0.1:5173 |
| Java，当前 backend 源码，Maven spring-boot:run | http://127.0.0.1:8080 |
| Python，当前 agent/serve.py + toolset/data-pipeline 源码 | http://127.0.0.1:8000 |
| 日常 MySQL | 127.0.0.1:13306/javaqa |
| 日常构建、日志、临时目录、Vite cache | D:/javaqa-runtime/javaQA-daily/ |
| 部署收据与私有数据库/配置备份 | D:/javaqa-runtime/WORKSPACE-DEPLOY-20261030-V1/ |

配置仍取 backend/.env、agent/.env、frontend/.env；内部凭证匹配、附件原有加密密钥保留。普通性能/缓存/异步/模型保护等开关没有被擅自启用；完整实现部署不等于所有可选功能已开启。独立异步计算服务和原生MQ此前已停止，本次普通开关关闭，不将旧冻结后台进程冒充日常服务。需要启用时应按当前源码与日常地址配置，不恢复已退休的验收启动状态。

保留当前 D盘索引栈 javaqa-async-v5-storage，已启动 etcd/MinIO/Milvus，以及原有项目 async Redis。没有启动旧 C盘 Milvus/etcd/MinIO 栈，也没有清理容器或数据卷。

## 启停与后续整合

```powershell
./scripts/stop.ps1
./scripts/start.ps1
```

默认运行目录为 D:/javaqa-runtime/javaQA-daily/。自定义时两条命令都传 `-RuntimeDir`，并且选择空间足够的项目专属 D盘目录。启动器先等待 Java ready 再启动 Python，避免预热先于数据库/Java就绪；前端使用严格端口，服务日志写入唯一 launch-* 子目录，latest-launch.txt 指向最近启动记录。

当前启动器在隐藏后台运行，PID和命令记录在 latest-launch.txt 指向的 processes.json 中。stop.ps1 核对工作区、运行目录和 supervisor 命令后只停止该进程树；PID被复用则拒绝操作。MySQL、索引容器和其他会话不在此停止范围内。不要重复启动第二个 Java API 实例。整合后端或 Python 改动后需整体重启；前端源码使用 Vite HMR。

## 数据与验证

启动前以 --single-transaction 导出原 javaqa 数据库，并备份组件配置到 D盘 private-backup。原库排序规则 utf8mb4_bin 已核对。Flyway验证7份历史迁移并新增应用V6/V7/V8，从版本4升级至8；未repair、清空或重置原库。前后均为85文档、771块、10聊天、10消息。

| 检查 | 结果 |
| --- | --- |
| 完整 mvn test | 248总数：127执行通过、121条件跳过，失败/错误0 |
| Agent完整 python -m pytest | 478通过、1跳过 |
| 前端 pnpm test | 18文件、79测试通过 |
| vue-tsc / pnpm build | 均通过，静态产物在D盘 |
| 启动器与BM25/快照相关回归 | 12通过 |
| 三个日常端口 | HTTP200；Java/Agent ready |
| 前端代理登录/CSRF/Chat列表 | 正常；未登录401，登录后10条Chat可读 |
| 内部共享索引端点 | 浏览器Session不能替代内部token，403 |
| 真实MySQL + 当前Java共享BM25 | 85文档/771块装载，Top5可读，共享复用且空范围拒绝 |
| 当前Java Milvus SDK | 零查询向量连通性探针返回5条授权结果；不是检索质量成绩 |

前端有已有CSS解析提示及大chunk构建警告，测试和构建均退出成功。首次Smoke探针误用了Spring默认XSRF cookie名，按应用实际csrf-token/x-csrf-token修正；首页探针的严格div字符串也未匹配额外class属性，后续实际HTML和main.ts HTTP读取通过；没有据此改动应用。首次Agent测试命令因并行目录创建竞争尚未运行，目录就绪后完整重跑通过，未冒充第一次成功。

没有发起真实生成或外部评分，没有新增消息或模拟答案，没有JMeter容量/P95/答案质量/浏览器视觉验收。本次真实BM25是独立只读诊断进程，验证与日常Java/MySQL互通，不能当作在线Agent缓存热度或延迟测量。

## 旧JAR清理与可追溯性

在三服务就绪并通过数据检查后，逐个确认 javaQA BackendApplication 类、精确项目路径、SHA256及未被运行中Java引用，删除31个旧应用 JAR/.jar.original，共1.612GiB逻辑长度。包括先前独立持久层、异步、模型保护及缓存候选/最终JAR和旧backend/target打包产物；依赖JAR、环境、模型、数据库、源码快照未删除。所有324个既有ZIP证据归档SHA256保持一致。

旧 .cache/async-document-v3/live-state.json 与 .cache/java-persistence-v1/java-state.json 已标记retired，旧值备份在D盘私有目录。当前入口为 D:/javaqa-runtime/javaQA-daily/runtime-state.json。不能再按历史验收报告中的旧独立JAR路径启动。

部署目录保存测试原始日志、XML、数据库前后计数、健康/数据Smoke、删除计划/收据和归档前哈希；workspace-source.zip 保存750份部署时源码文件及SHA256清单，不含组件.env、数据库或模型。随后增加的启停/部署说明另作部署补充留存。private-backup含数据库和密钥配置，只用于本机备份，不进入Git或公共证据包。恢复业务数据需要维护窗口和一致的数据库/密钥/索引备份，不能只切回旧C盘索引或任意旧JAR。
