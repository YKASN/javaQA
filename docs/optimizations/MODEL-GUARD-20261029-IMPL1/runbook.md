# 模型保护：配置、持久化与恢复

## 1. 配置顺序

使用 `backend/.env.example`、`agent/.env.example` 的组件级配置，不新建根 `.env`。代码默认关闭；普通服务没有在本轮被热切换。

1. 设置独立的 `MODEL_QUOTA_REDIS_PASSWORD`（32字符以上）并用 `deploy/compose/model-quota-redis.yml` 启动配额实例。仅发布127.0.0.1:16380；不要改用旧16379缓存Redis。
2. Java设置 `MODEL_GUARD_ENABLED=true`、`MODEL_ADMISSION_ENABLED=true`，明确provider完整URL、Java侧key、允许模型、共享账号标识和RPM/Token各级额度。
3. 两组件设置相同的独立 `MODEL_GATEWAY_TOKEN`；Python开启 `MODEL_GATEWAY_ENABLED`。标准启动器会核对它们，且清掉Python子进程中的供应商key。Java启用保护时仍会在每次计算RPC强制携带网关要求，不能因Python开关漏开而走直连。
4. 声明模型适配 `MODEL_TOKEN_ACCOUNTING=byte-bpe-upper-bound` 和可验证的最大输出。只开放确认适用的文本模型；图片/未知端点没有安全上界时拒绝。reasoning输出必须明确纳入上限。
5. 真实provider必须设置 `MODEL_UPSTREAM_MAX_MS`（实际供应商保证，不能照抄本地超时）以及至少“该期限+60s”的 `MODEL_QUOTA_RECOVERY_MS`。启动保护期间新模型请求503，历史浏览不因此关闭。

`MODEL_GUARD_SIMULATOR=true` 只能连loopback HTTP，并只接受性能probe execution，不能用于普通Chat保存模拟答案。真实性能评测始终禁用外部生成；`real_kb.py --model-guard on` 负责设置隔离的模拟模型、额度和namespace。

启动配额实例可显式使用组件环境文件：`docker compose --env-file backend/.env -f deploy/compose/model-quota-redis.yml up -d`。Compose不需要根`.env`；密码不会写入已跟踪的配置文件。

## 2. 运行观察

既有认证的 `/api/performance/runtime` 增加 `model_gateway`、`model_quota`；仅性能profile可读。检查真实active/worker/零队列、连接leased/pending、dispatched/timeout、breaker、UNKNOWN、ledger_uncertain、health与recovering。

Python RPC的stream transport统计只代表流读取执行器，不代表所有JSON RPC连接；后者继续看既有RpcTelemetry。流读取池最多32、零队列，deadline定时器在请求结束后撤销；session或Chat取消会关闭实际响应流。别把caller Future已完成当成所有底层资源已退出。

429表示请求速率、并发或额度拒绝，不能计为成功；503表示依赖/恢复/熔断；504表示截止。SSE已经建连时以错误帧报告，不能把后续错误解释成HTTP状态已改写。供应商429触发共享账号的短期冷却，不计成普通依赖失败。

配额键只存时间、状态、权重、摘要及去重记录。旧内容缓存可以淘汰，配额Redis不允许淘汰。有未决/UNKNOWN时不设置账本TTL；不要手动删键作为退款方式。

每个namespace有持久epoch，Lua在每次操作中核对它；同一Redis进程中丢失/改写epoch会停止支出，不能通过清库获得新额度。重启恢复仍执行保护期。超时通过取消HTTP来中止，不用Future中断去打断worker的Redis结算。

## 3. 备份与新卷恢复

先停Java新的模型dispatch，排空或保守标记未决调用，再执行备份。脚本会验证标签、实际持久化配置、优雅停止Redis并复制完整 `/data`，包含多段AOF manifest及其引用文件。密钥由环境传入，不写入备份清单。

```powershell
# 在进程环境提供私有 MODEL_QUOTA_REDIS_PASSWORD，勿写入命令日志或Git。
python scripts/redis/model_quota_backup.py backup --container <明确配额容器名> --output .cache/<全新备份目录> --quiesced
python scripts/redis/model_quota_backup.py verify --backup .cache/<备份目录>
python scripts/redis/model_quota_backup.py restore --backup .cache/<备份目录> --name javaqa-quota-restore-<唯一编号> --port 16381
```

恢复只允许全新容器/卷和明确loopback端口；不会覆盖旧数据、自动启动Java或自动跳过恢复保护。私有备份与命名卷要单独迁移；验证SHA-256后再启用业务。只复制单个旧AOF文件不构成完整备份。

重复演练入口：`python scripts/redis/verify_model_quota.py --output artifacts/performance/<全新演练目录> --private-backup .cache/<全新备份目录>`。它只创建自己的实例，完成后停止实例并保留卷和备份，不触碰已有服务。

## 4. UNKNOWN与明确对账

超时/断连/缺usage可能已消费，保留R；未来迟到的可信usage可以幂等结算。进程重启后，操作员需要核对供应商账单/请求记录后，通过内部端点 `POST /internal/python/model-quota/reconcile` 提交：

- 既有 `X-Backend-Internal-Token` 和独立 `X-Model-Quota-Maintenance-Token`；维护凭证未配置时入口关闭。
- `attempt_id`、从私有Redis记录取得的 `expected_fingerprint`、非负 `actual_tokens`、`reason=verified_provider_usage`。

维度键来自原始预扣记录，客户端不能选择退款账户。重复相同结算不再次返还，已结算后改变usage拒绝。若actual超过安全预留，先记录真实占额，再停止新的支出并修复token adapter。对账不会恢复已取消答案发布。

`quota_ledger_uncertain` 要先检查键类型、脚本/OOM和持久化错误并修复；不自动清零恢复。Redis重启或旧备份恢复仍需保护期。每次恢复、修复与性能验证另留证据版本。

## 5. 实施限制

网关初版缓冲完整响应再返回，最大2MiB；保留JSON/SSE数据格式，但不提供供应商首token实时转发。Token上界较保守；未支持图像计价适配。每分钟滚动额度不是日/月财务账本。实际生成费用和真实供应商取消行为未在性能测试中验证。

## 6. 回归复现

从`backend/`执行`mvn test`。真实Redis测试要明确提供`JAVAQA_REDIS_TESTS=true`，并在冻结源码没有venv时设置`JAVAQA_TEST_PYTHON`为项目现有解释器绝对路径；它创建自己的带标签容器并在结束后移除。不能把条件跳过算作通过。从`agent/`运行`python -m pytest`。

共享target有运行JAR时使用`-Djavaqa.build.directory=<全新项目.cache路径>`，不要覆盖其他任务使用的JAR。测试环境使用隔离数据库；本版旧H2短测不是当前MySQL容量验收。真实MySQL/Milvus生产职责遵循最新持久层迁移，不以旧runtime恢复Python存储驱动。
