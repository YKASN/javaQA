# 整体测试准备结果

2026-10-30。范围以用户最后修正为准：只打包数据库/缓存/MQ基础设施；本地开发依赖及模型保留。见[计划](plan.md)、[学习说明](learning.md)、[镜像说明](../../../deploy/images/infrastructure/README.md)。

## 已完成

- Docker Desktop通过设置迁移到D:/DockerDesktop/DockerDesktopWSL，原C盘docker_data.vhdx已不存在。迁移前后17容器、51卷、镜像引用和挂载内容一致；首次严格数组比较只因挂载返回顺序变化失败，按内容复核通过。原4个日常依赖恢复。
- 删除49个无当前进程引用的旧构建、测试产物和过时配置副本，逻辑大小140,076,215字节。含重解析点的19个候选目录保留，没有跟随链接删除。现用Python/CUDA环境、JDK/Maven、Node/pnpm、JMeter、模型、MySQL和原生MQ保留。
- 历史SQLite/PostgreSQL/Python SQL原地移到docs/archive/migrations，未删除历史schema。现用Flyway和测试schema不改；当前说明链接同步更新。
- 删除无容器引用的hello-world:latest和ai-qa-assistant-web:latest镜像。不清理其他项目引用的镜像/卷；未执行全局prune。
- .dockerignore补充local-assets、私有备份、运行状态等排除项。新构建上下文在D盘，只含Dockerfile、入口脚本和已安装的RocketMQ5.3.2库，不含业务数据、模型、组件.env或开发环境。

## 新镜像与探针

镜像：`javaqa/infra:test-prep-20261030-v1`；ID `sha256:4ad9a6c1e0ab014c7cf575a64b3a46c9507e9ecd1aa89a28f2cebe6f9b651bde`。Docker报告大小652,297,913字节；这是镜像元数据大小，不是Windows即时回收空间。

一个镜像按角色运行9个独立容器：MySQL、cache Redis、quota Redis、etcd、MinIO、Milvus、MQ Nameserver/Broker/Proxy。入口为deploy/compose/integrated-test.yml。数据位于本轮新的D盘isolated-data目录，密码只在D盘private-test.env注入，没有提交或打包。不会切换现有日常服务。

验证结果：9角色running；MySQL认证SELECT1成功；普通Redis及配额Redis认证PING成功；etcd提交探针成功；Broker集群列表正确；MQ Proxy TCP可连接；Milvus healthz200。日常Java、Agent、Milvus同时200。本轮测试容器验证后停止/移除，保留镜像、配置和独立测试数据；不删除卷或日常容器。

## 必须保留的限制与失败

1. Docker Hub官方/缓存源多次返回EOF。最终复用现有基础镜像，通过Ubuntu签名仓库安装MySQL/Java，未关闭TLS校验或改变全局代理。
2. 镜像内MySQL为Ubuntu仓库提供的8.0.42，日常MySQL为8.0.43；Java17.0.15用于MQ，Redis7.4、MQ5.3.2、Milvus2.3.15、etcd3.5.5和MinIO2023与现有依赖系列一致。**不是“所有组件已升级到最新”，也不是与日常环境逐版本匹配的正式基线。整体测试前需解决MySQL补丁版本匹配。**
3. 首次构建MinIO路径错误，修正为/opt/bin/minio；首次Redis探针受Milvus全局LD_PRELOAD干扰，修正为仅Milvus角色预加载。保留所有原始日志和后续修复层来源。
4. 首次MQ Proxy启动早于Broker注册，创建系统Topic失败；等待Broker就绪后成功，Compose补充Broker健康依赖。本轮没有重投/故障恢复或整体JMeter验收。
5. 新镜像使用现有本地镜像和传统builder完成，Docker已提示传统builder弃用；迁移到BuildKit和锁定全部可重取digest是后续构建维护项，不影响本次实际镜像ID记录。
6. local-assets/data的510文件已与MySQL510份实际BLOB的哈希、长度全部匹配。用户随后明确允许删除data/volumes，但自动审批再次拒绝（仅返回blocked by policy），两个目录实际仍保留。没有换工具绕过，不能计为已删除或已释放空间。

原始清单、成功/失败构建日志、迁移核对、validation.json、删除收据和私有测试配置在D:/javaqa-runtime/TEST-PREP-20261030-V1/。私有.env不可放进公开归档。无真实生成、无外部评分、无性能/答案质量或全开混合负载结论；未提交、合并或推送。
