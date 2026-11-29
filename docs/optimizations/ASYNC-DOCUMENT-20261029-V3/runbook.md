# 单机运行与恢复手册

## 1. 组件和默认状态

Java使用MyBatis/MySQL保存任务、原件、结果、额度和outbox；Java SDK管理Milvus；独立Python服务运行原有解析/切块/本地Embedding。RocketMQ需要5.x Proxy，本次实际验证服务端5.3.2、Java客户端5.2.2。两个接受开关默认false。

MySQL数据库默认字符集/排序规则必须是utf8mb4/utf8mb4_bin，与现有V1外键列一致。原生实例端口13306；本版实际验证库为`javaqa_async_v3_test2`和`javaqa_async_v3_live`，不能拿它们冒充生产数据。V7添加任务/构建表和指针，V8把附件提取结果扩至LONGTEXT。V1–V6历史SQL不改写；不要repair或清空已有历史来隐藏冲突。

## 2. RocketMQ原生验证路径

Docker镜像拉取发生EOF，未验证容器部署。本次使用`deploy/messaging/rocketmq-runtime-pom.xml`取得固定5.3.2依赖，放在项目专属`.cache/async-document-v3/rocketmq/lib`。例如：

```powershell
mvn -f deploy/messaging/rocketmq-runtime-pom.xml dependency:copy-dependencies "-DoutputDirectory=C:/javaQA/.cache/async-document-v3/rocketmq/lib" -DincludeScope=runtime
```

`C:/javaQA`须替换为当前项目路径。设置ROCKETMQ_HOME和独立user.home，不使用原Q&A checkout或其他会话存储。Nameserver实际为127.0.0.1:29876，Broker21911，Proxy28081。Nameserver配置listenPort/bindAddress；Broker配置独立cluster/name、brokerIP1=127.0.0.1、listenPort=21911、namesrvAddr、独立storePath、16MiB commitlog、SYNC_FLUSH、关闭自动创建Topic；Proxy配置对应cluster、grpcServerPort=28081和loopback绑定。

Java21实际入口是`org.apache.rocketmq.namesrv.NamesrvStartup -c <namesrv.properties>`以及`org.apache.rocketmq.proxy.ProxyStartup -pm local -bc <broker.properties> -pc <proxy.json> -n 127.0.0.1:29876`，classpath为该目录lib/*。直接对BrokerStartup传--enable-proxy会被拒绝。实际JVM使用Xms128m/Xmx512m、ActiveProcessorCount=2，并为java.nio、sun.nio.ch、java.lang增加java.base的add-opens。Windows后台启动必须隐藏窗口。

C盘使用率触发Broker保护，本版没有放宽阈值；本次独立空Broker存储位于`D:/javaqa-runtime/ASYNC-DOCUMENT-20261029-V3/rocketmq-store`。原C盘尝试目录保留。迁移到新机器时要选择空间充足的独立路径，保存Broker数据、配置和进度，不能只复制JAR。

使用`org.apache.rocketmq.tools.command.MQAdminStartup`创建普通消息Topic（message.type=NORMAL）和对应group：

| Topic | Group |
| --- | --- |
| javaqa_kb_index_v3 | javaqa_async_v3_kb |
| javaqa_attachment_parse_v3 | javaqa_async_v3_attachment |

测试另用`javaqa_async_v3_probe_kb`及`javaqa_async_v3_probe_attachment`，不得让测试消费者加入正式group。发送器和消费者均使用`DOCUMENT_MQ_ENDPOINTS`的Proxy地址。轮询10秒，领取前不批量预取，两个流各一个执行槽。

## 3. 配置和启动

`backend/.env.example`列出接受/MQ/Redis开关；内部token、publisher token、计算token分别配置且至少32字符。普通Agent不持有publisher token。

1. 保留MySQL、原件密钥、Milvus和旧数据备份；停用旧CLI writer并核对遗留任务。
2. 启动隔离MySQL、Milvus和RocketMQ，创建Topic/group。Redis可选，失效不改变MySQL权威。
3. 复制`data-pipeline/.env.example`为该组件内ignored的`.env`，填写Java回环地址、内部token、与Java相同的ASYNC_COMPUTE_TOKEN、本地模型路径和真实维度。运行`python scripts/async_compute_service.py`。默认独立端口18085、CPU线程2、Embedding batch8、6GiB子进程树内存、KB900秒/附件300秒墙钟上限；禁止把该服务切到在线Agent端口。
4. Java设置DOCUMENT_MQ_ENABLED=true、KB_ASYNC_INDEX_ENABLED=true、ATTACHMENT_ASYNC_PARSE_ENABLED=true及正确Proxy/compute URL，再启动。两个接受开关可分别启用。读取继续走正常Session/CSRF和site/space授权。
5. CLI设置KB_ASYNC_INDEX_ENABLED=true且与Java一致，再使用既有run_batch/auto_process入口。它在调用者解析来源文件后提交原始Document，切块/Embedding/索引更新在后台进行；接收回执不等于已可检索。知识库输入上限8MiB、单build最多15000个Evidence和15000个Section；超限明确失败，不能把迁移工具的16000条限制当无限游标。

已有异步构建后，即使关闭接受开关，旧正文/向量/catalog writer仍拒绝写入，避免绕过fence。消息投递和消费开关要保留至已接受任务排空；关闭开关不是自动的数据回滚。

## 4. API和排障

维护请求需X-Backend-Internal-Token与独立X-Catalog-Token：

| 请求 | 用途 |
| --- | --- |
| GET /internal/persistence/jobs/status | 工作流开关、额度、状态、outbox及发送/消费/Redis故障计数 |
| GET /internal/persistence/jobs/documents/{doc_id}/sequence | 取得条件提交所需desired_seq |
| POST /internal/persistence/jobs/documents | 原始document、source、expected_seq、idempotency_key、chunk参数；202耐久接受 |
| GET /internal/persistence/jobs/{job_id} | 终态、次数、错误及manifest摘要 |
| POST /internal/persistence/jobs/{job_id}/retry | 仅当前资源的FAILED/EXPIRED知识库任务；建立新任务，保留retry_of，不能复活已被删除/取代的任务 |
| DELETE /internal/persistence/jobs/documents/{doc_id} | 停用来源、取消任务、增加资源序号，旧结果不能复活 |

附件沿用现有批次、上传、状态、重试、修订和删除API。异步上传返回202、job_id、status_url和queued；解析开始后parsing，ready/needs_review前不可用于问答。附件人工重试仍需当前Session/CSRF，并增加证据版本。

排障先看job终态和error_code，再看outbox、attempt记录、Broker磁盘、Proxy连接和计算进程。不要直接把RUNNING改成SUCCEEDED。Redis键可丢失；不能仅凭Redis成功提示跳过MySQL。有限重试后要修正输入或配置，再按维护API显式重试。

候选和旧build目前保留，不自动清理历史；持续监控MySQL、Milvus和Broker磁盘。不要运行无范围的delete_document_chunks或清空集合来“去重”。未来清理必须先验证build不是active、没有在途读者且超过保留期，另做版本验证。

## 5. 验证和恢复

`backend/`运行mvn test；配置隔离JAVAQA_MYSQL_TEST_URL/USER/PASSWORD后才执行实际MySQL测试，JAVAQA_MQ_TEST_ENDPOINT启用真实MQ重复消费测试。该测试使用独立probe Topic/group，计算/向量替身只验证协调，真实完整系统另用`scripts/testing/async_document_acceptance.py`。受控停机脚本`async_fault_acceptance.py`仅适用于本版自己的ignored验证runtime和固定Redis容器，不能指向生产服务。

生产故障恢复依靠job/outbox巡检，不依靠测试脚本。任务的接受、队列等待、计算、发布和终态耗时分开解释。本轮没有正式JMeter混合负载或长期容量验收，不能把小样本accept/complete毫秒数当作P95。

## 6. 回滚和证据备份

先停止新接受，保留投递/消费排空或显式取消，再停计算；备份MySQL、附件密钥、Milvus构建和Broker进度。旧构建仍在，不代表能只改一个active_build_id就完成业务回滚：正文、词法和目录也必须在同一维护事务恢复一致，恢复工具需要单独验证。本版没有自动降级到旧writer或旧H2。

方案、学习、结果、源码/配置指纹、失败和重跑日志进入独立历史记录；本地archives须单独备份并校验SHA-256。证据ZIP不包含正文、附件原件、模型、运行数据库或密钥，不能代替业务数据备份。没有自动合并、提交或推送。
