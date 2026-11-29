# 会话缓存与历史投影运行手册

## 1. 默认行为

不修改现有backend/.env。代码默认使用有界SQL最近24条、同步app_messages写入；缓存、Redisson、Bloom与RocketMQ默认关闭。主数据库采用当前MyBatis/MySQL与Flyway；H2只用于隔离回归和明确标注的诊断夹具。生产数据、模型目录和旧评测归档不移动或删除。

全新MySQL库须使用`CHARACTER SET utf8mb4 COLLATE utf8mb4_bin`，与现有V1表一致；否则旧V2的附件外键会在创建时因字符排序规则不同失败。本次错误建库的负例已保留，随后新建了符合约定的隔离库，未改历史迁移或重置已有库。迁移文件改名后必须使用干净构建目录，防旧class目录残留重复Flyway版本；不能对业务库执行clean。

## 2. 缓存配置

独立Redis可沿用`deploy/compose/redis.yml`，通过新的Compose project和端口隔离试验，Redis继续可丢弃。`backend/.env.example`列出完整开关：

```dotenv
REDIS_HOST=127.0.0.1
REDIS_PORT=16379
CHAT_CONTEXT_CACHE_ENABLED=true
CHAT_DETAIL_CACHE_ENABLED=true
KNOWLEDGE_METADATA_CACHE_ENABLED=true
CHAT_NEGATIVE_CACHE_ENABLED=true
CHAT_REDISSON_ENABLED=true
CHAT_BLOOM_MODE=shadow
CHAT_CACHE_NAMESPACE=javaqa:chat:v2:YOUR_PROFILE
CHAT_CONTEXT_WINDOW_MODE=messages
CHAT_CONTEXT_ROUNDS=12
CHAT_HISTORY_MODE=sync
CHAT_HISTORY_ROCKET_ENABLED=false
```

`messages`保持原24条兼容策略，`rounds`才按最近N个user轮次选取；原始List内部最多暂存N+1个user边界以支持当前问题独立输入，最终模型窗口排除当前问题与摘要覆盖区间。List元素是服务端消息行，不是模拟回答或浏览器上传的历史数组。每次提交后尝试从前版本增量构建新窗口，旧版本缺失时下次读取走有界SQL。

可在backend配置中设置`javaqa.chat-cache.idle-seconds`（默认1800）、`hard-seconds`（21600）、`max-bytes`（262144）、`cleanup-ms`（300000）。超大窗口绕过缓存，完整持久消息不裁坏。单次Pipeline两条读取，窗口发布Lua一次写入List+meta+TTL；Java先裁剪，Lua发布完整有界结果，避免半窗口。版本辅助索引保留最近两个key，淘汰的旧key缩短到60s TTL，已经更短的不延长。

迁移旧chat可能默认content_version=0，不能据此建立空历史；增量更新仅在新消息seq=1时从空开始，否则使用已有完整窗口或回源。离线导入/直接SQL改变历史须停用缓存、维护版本或启用新namespace，不能保留旧版本号并期待缓存自行识别正文变化。

Bloom只接受off/shadow。它在后台分批预热并记录旁路结果，覆盖不全、驱逐、重建失败均不影响真实读取。尚未开放hard-negative；不能将“有Bloom对象”描述成已证明随机ID强过滤收益。负缓存只写DB确认不存在，403和故障不缓存为不存在。

## 3. 历史模式与MQ准备

| 模式 | 在线提交 | 消费目标 |
| --- | --- | --- |
| sync | 原消息表+版本计数 | 无新增MQ事件 |
| shadow | 消息表+journal/outbox同事务 | `app_chat_history_projection`影子表 |
| async | journal/outbox+序号/版本同事务 | `app_messages`；需要消息的读取可有界补投影 |

先在独立数据库用shadow对账，再评估async。新增表没有破坏性drop。已journal化的chat不能只改环境变量切换模式：写入会以`history_migration_required`拒绝，防混合投影。新chat可以从sync历史空状态进入选定模式。**本版没有提供在线全库模式迁移工具**，不得绕过这个保护；现有journal chat的迁移须先停写、对账追平，再用有审计的迁移版本处理。

MQ配置示例：

```dotenv
CHAT_HISTORY_MODE=shadow
CHAT_HISTORY_ROCKET_ENABLED=true
CHAT_HISTORY_ROCKET_ENDPOINTS=127.0.0.1:18081
CHAT_HISTORY_ROCKET_TOPIC=javaqa_chat_history_v2
CHAT_HISTORY_ROCKET_GROUP=javaqa_chat_history_v2
```

需自行启动项目隔离的RocketMQ Broker+Proxy/NameServer，创建FIFO topic，并将该group配置为有序消费。SDK为5.2.2，本版实例验证Broker/Proxy为5.3.2。示例管理参数（服务地址替换为本项目隔离地址）：

```text
mqadmin updateTopic -n 127.0.0.1:19876 -c JavaqaChatCacheV2 -t javaqa_chat_history_v2 -a +message.type=FIFO -r 2 -w 2
mqadmin updateSubGroup -n 127.0.0.1:19876 -c JavaqaChatCacheV2 -g javaqa_chat_history_v2 -o true
```

官方Docker示例见[RocketMQ快速开始](https://rocketmq.apache.org/docs/quickStart/02quickstartWithDocker/)。本机Docker拉取失败后，本次测试使用了校验官方SHA-512的发行包，具体版本与摘要在证据中；不把Docker模板说成已验证。Broker必须保留磁盘保护，不能靠提高磁盘满阈值通过测试。

## 4. 队列、读己之写与故障

默认最大待处理事件10000、最老事件60s、单chat读补投影上限100。`javaqa.chat-history.max-pending/max-age-ms/read-repair-limit`归backend配置。准入同时检查未投影和未发送outbox，不能因本地补投影成功就无限累积发送积压。已接纳请求仍有少量在途提交，阈值是接纳边界，不是已在途事件的强制丢弃线。

publisher按chat先后取最早未发送事件，每次最多查询100条、处理时间约5s预算；单次发送超时2s。worker claim有10s期限，只有当前未过期token能完成。失败最多5次进outbox的dead状态；有界journal reconciler仍可补齐投影，不能删除权威事件来“清积压”。consumer长轮询与生产超时分开，ACK在投影/inbox/checkpoint事务提交后执行；MQ至少一次投递，重复只生效一次。

详情、上下文、Reader、反馈/收藏、投票和分支需要消息时，先对该chat做有界补投影。纯身份/权限/execution检查不做这个写入。超过补投影上限返回`history_projection_pending`，不返回缺一半的历史。删除先保存tombstone，迟到消息不能复活；取消revision与消息event_offset分别处理。

出现dead或持续失败时，保留journal、outbox、inbox和tombstone；按event_id对账，修复依赖后通过受控运维脚本或Java维护入口调用`ChatHistoryDelivery.retryDead`重排。当前未新增管理页面或对外管理API，禁止手工伪造inbox。MQ retention过期可由journal恢复。

## 5. 观察与回滚

`ChatCaches.metrics()`提供hit/miss、context_sql_load、window_update、origin_load、singleflight等待、stale_builder、corrupt、oversize与bypass计数，当前为进程内诊断，不冒充已部署Prometheus。`ChatHistory.stats()`提供未投影、outbox待发数量/最老年龄及dead数量；客户端读取延迟、durable提交、MQ发送与投影延迟必须分开解释。

缓存关闭即可回有界SQL，namespace旧key等待TTL或有界任务清理，禁止FLUSHALL。async回滚须停新接纳、追平journal/checkpoint并核对引用，再迁移为sync；直接启动只理解旧消息表的程序会造成历史缺失。新增表/历史证据保留。

## 6. 复现验证

从backend运行`mvn test`；可选实例测试通过系统属性启用：

```powershell
mvn test '-Dchat.redis.port=16409' '-Dtest=ChatFeatureIntegrationTest,ChatCachesRedisTest,ChatContextHistoryTest'
mvn test '-Dchat.rocket.endpoints=127.0.0.1:18081' '-Dchat.rocket.topic=YOUR_FRESH_FIFO_TOPIC' '-Dtest=RocketChatHistoryIntegrationTest'
```

Rocket测试group默认与topic相同，须提前创建；每个独立重跑用新topic/group，防上一轮未消费测试事件污染新隔离数据库。MySQL测试还需显式设置`JAVAQA_CHAT_MYSQL_URL/USER/PASSWORD`到新的隔离库，启用`MySqlChatFeatureIntegrationTest`；凭据只经环境变量传递。

JMeter新增`--track context-read`，仍走真实session/CSRF/owner和Java上下文授权；只返回摘要/计数/耗时，不调用模型、不保存答案。不需要启动模拟器。`scripts/performance/chat_context_fixture.py`按同一JAR交错运行SQL/Redis三轮，生成英文受控长短历史，只能说明缓存读路径诊断，不能代替真实知识库检索容量。实际命令、结果与限制见results.md。
