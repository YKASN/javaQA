# 多轮会话管理与缓存：实施与评测计划

状态：**PLANNED / UNIMPLEMENTED / UNMEASURED**。2026-10-29，本轮仅阅读源码、核对官方技术说明、编写与归档方案；未改运行代码、依赖、数据库、配置，未编译、测试、部署或压测。所有参数和收益门槛都是待验证提案。

## 1. 要解决的问题与范围

在默认单机、单 Java API 实例上，减少活跃会话重复加载历史的成本，限制 Redis 内存，保护会话详情和知识库热点读取，并通过 RocketMQ 将历史投影写入移出在线关键路径。Java 继续拥有身份、会话、权限、执行状态、持久化和缓存业务；Python 保留完整检索/模型计算的一次 RPC。

按顺序实施：有界 SQL 对照 → 最近上下文 List → 详情/知识内容缓存和热点保护 → 可靠异步历史投影。每阶段独立开关、独立证据版本。不能一次加入全部组件后，把收益都归给 Redis。

不扩展产品范围，不新增管理页、Research、Topic、Personal Library；不要求多实例或共享登录会话；不恢复 reranker 数值分数缓存。已有历史基线及不成功实验保持原样。

## 2. 源码现状与真实缺口

以下为当前工作树的静态阅读事实，**不是运行验收**。基础 HEAD 为 `3aeb86fd2d0e9d9e81c3b6361621eea2f172b411`，工作树已有大量修改与未跟踪文件，不能用 HEAD 代替实际源码指纹；本版规划证据记录所读关键文件 SHA-256。

| 位置 | 当前行为 | 规划影响 |
| --- | --- | --- |
| `backend/.../ChatService.java:request` | `store.messages(chat)` 读取全部消息，再截最近 24 条、排除当前消息及摘要覆盖区间并逐条授权 | 先增加数据库最近窗口查询作为低成本对照 |
| `backend/.../Repository.java:messages/addMessage` | 全量历史按 seq 排序；新增 seq 取 MAX+1，同步写 `app_messages` | 异步化前必须改序号分配，不能让投影延迟影响 MAX+1 |
| `backend/.../ChatService.java:persist/execute` | 校验最终证据和执行状态，事务保存 assistant 后释放答案 | 不允许改成仅写 Redis 就返回“已保存” |
| `backend/.../MemoryService.java` | Java 校验快照；非 Fast 压缩读取历史，Fast 不压缩 | 最近窗口缓存不等于摘要；截尾不能破坏 covered_to_sequence |
| `backend/.../ChatController.java:get` | 归属/公开可见性判断后返回完整历史 | List 只服务上下文；不能悄悄把详情接口变为最近 N 轮 |
| `backend/.../ChatOperations.java` | 取消、截断、分支、删除和元信息变更各有现存行为 | 缓存必须覆盖全部变更入口，不能只接 ask |
| `backend/.../QuestionTopKCache.java` | 性能模式专用共享 List，20 项、300s；Java 当前 site/space 校验 | 不把它描述成普通 Chat 已有热点问答缓存 |
| `backend/.../QuestionCacheService.java` | 性能模式下 select→fresh-get；依赖模拟器选择，不用于普通生成 | 首轮保留；新增确定性精确键是新契约，不替换旧模式成绩 |
| `backend/pom.xml`、`RedisConfiguration.java` | Spring Data Redis/Lettuce；无 Redisson、RocketMQ 依赖 | 版本与 Spring Boot 3.5.16/Java 21 兼容性须在实施时锁定验证 |
| `deploy/compose/redis.yml` | 64MB maxmemory、allkeys-lru、无 RDB/AOF | 可丢缓存；不能作为历史唯一持久载体；锁/Bloom 也可能被驱逐 |
| `scripts/performance/jmeter/run.py` | 现有正式 track 仅 retrieval / chat-read | 尚无上下文、异步落库对账或 MQ 恢复压测轨道，需先补工具 |

本文 `backend/.../` 均指 `backend/src/main/java/com/javaqa/backend/`。

## 3. 不可变边界

1. 每次读取先确认当前 enabled identity 和会话可见性/归属；缓存内容不能替代这些判断。详情允许按现有规则读取 public 会话，写入和模型上下文仍按 owner/execution 规则。
2. 展示已存历史不新增企业正文 freshness 校验；模型使用、释放、Reader、Memory 继续 Java 当前 site+space 权限和执行检查。企业旧片段可复用，保留原 hash/version 元数据；不按企业内容漂移拒绝，不重读正文。
3. 附件保留 owner、draft/chat scope、expiry、status、review、version/hash 检查；未知或不完整 lineage 不得进入模型上下文。
4. SpaceAccess 已有按明确权限变化信号失效的空间集合缓存保留；新内容缓存不再创造一份长期授权结论。grant 事务提交、双 token 外部变更信号仍有效。
5. 单个 chat 的 `busy`、revision 和数据库事务仍决定写入合法性。Redis 锁只协调缓存重建，不授权、不分配消息序号、不保证业务写入正确。
6. 性能模式只使用真实授权检索、独立 3–4s 模拟器；模拟答案不进入 List、MQ、历史、Memory。异步耐久性用明确标注的受控测试消息验证，不拿模拟生成输出充当真实历史。

## 4. 最近 N 轮：数据与读写协议

### 4.1 窗口定义与键

建议 `N=12`，与现有“最近约 24 条消息”接近，**不是完全等价**：一轮按一个服务端 user message 标识及其已完成 assistant 配对；失败、取消、澄清、无答案可能只有 user。缓存保留最近 N 个已接纳 user 轮次及各自已提交 assistant，当前 user 独立提供，拼接时按 message_id 去重。未完成输出永不写入。

P0 保持原 24 条语义取得对照；P1 若切换为 N 轮，单独标记为上下文策略变更，固定保留消息/顺序 oracle，不能将答案变化当纯性能优化。摘要依然独立保存，应用窗口时排除 `seq <= covered_to_sequence` 和 `seq >= current_sequence`。

| 键模板（带项目/实验 namespace） | 内容与用途 |
| --- | --- |
| `javaqa:ctx:v1:{chatId}:r{revision}:cv{contentVersion}:turns` | List；每项一个受限大小的轮次 envelope，含 user/assistant message_id、seq、原 parts/lineage |
| 同前缀 `:meta` | schema、revision、contentVersion、窗口边界、条数、payload bytes、ready、hard_expires_at |
| `javaqa:detail:v1:{chatId}:dv{detailVersion}:p{page}` | 可重建详情页/内部段，保留接口完整返回语义 |
| `javaqa:negative:v1:{actorHash}:{resourceType}:{id}` | 已确认不存在的短期 sentinel；不保存无权结论 |
| `javaqa:fill:v1:{resourceDigest}` | 缓存重建协调锁；不共用模型准入锁 |

`contentVersion` 是规划新增的单 chat 内容计数，`detailVersion` 覆盖标题、可见性、模式、收藏等展示变更；都由数据库事务递增。不是全局语料 generation，也不是企业来源版本 gate。普通新增消息不改变现有 revision，所以只用 revision 做键无法阻止同 revision 的陈旧回填。

### 4.2 写路径与原子性

P1/P2 保持现有同步 `app_messages` 事务。提交后更新缓存；更新失败只计 miss，真实消息仍由数据库恢复。不能在事务回滚前发布缓存。主路径传完整的服务端记录，禁止直接缓存浏览器上传的 `messages` 数组。

每次提交创建新 contentVersion 的窗口：只能从已确认的前一版本复制有界窗口并应用本次事件；前版本缺失或不连续则走有界SQL重建。旧版本不再接受新内容，不依赖回调到达顺序。候选仅保留最近两个版本的辅助引用，过时key缩短至60s TTL或有界UNLINK；清理失败由总maxmemory与TTL兜底，避免每轮复制的旧版本长期积累。P1即需要content/detail版本列的additive迁移，P3沿用。

Lua 在同一脚本完成 envelope 校验、同轮幂等合并、List 裁剪、字节预算、meta 更新和 EXPIRE。assistant 到达时按 user message_id 合并对应轮次；无法匹配、重复冲突、序号缺口或版本不符则标记 miss 并重建，不能盲目 LPUSH 造成重复轮次。脚本输入/循环严格有界；预校验类型和参数，Redis 脚本异常不提供数据库式回滚，不接受部分坏键。

对“读取旧数据→新写提交→旧回填”竞态采用**版本化键**：请求先读 DB 当前 contentVersion，旧回填只能写旧 key；新请求从 DB 取得新版本后不再访问旧 key。回填者发现版本变化放弃；返回前复核相关版本/visibility，必要时有界重试一次。authority 永远不从 Redis meta 推断。失效失败也不能让旧 key 重新成为当前 key。

### 4.3 读路径与 Pipeline

1. Java 校验当前用户、可见性/归属，取 chat revision/contentVersion/detailVersion，绑定本次 execution/deadline。
2. 用 Pipeline 批量读取独立的 List、meta、可选快照数据；单 chat 一个 LRANGE 本身已是批量，不为“使用 Pipeline”逐条 LINDEX。
3. Pipeline **不是事务快照**。List/meta 不一致、过期、部分缺失、ready=false、版本不符时整组 miss；需要一致 bundle 的读取用短 Lua。快照继续由 MemoryService 校验。
4. 命中后检查结构、轮次顺序、重复、revision、边界、上下文总预算；Java 对将进入模型的完整依赖进行当前授权，保留 `java-verified-v1` actor/chat/execution 绑定，再发一次完整 Python compute RPC。
5. miss 用有界 SQL 读取最近轮次：先用 `(chat_id,seq)` 索引找最近 N 个 user 边界，再读边界内消息，并读取当前摘要。不能退回“读全量再截尾”。详情的完整历史则独立按页/段读取、组装，前端分页属于单独 API 变更。
6. Redis 不可用时降级到有界 SQL，加本机同键 singleflight 和全局 DB 回源并发上限，超过预算明确拒绝；禁止故障时所有请求无限制打数据库。

持久消息不会因缓存字节超限被截断。超大窗口直接不缓存，按原 token 裁剪规则计算；不切碎证据、丢掉依赖或伪造 provenance_complete。

## 5. 会话详情与知识库热点保护

### 5.1 三种机制各管什么

| 机制 | 适用 | 不能据此作出的判断 |
| --- | --- | --- |
| BloomFilter | 已知 chat/document ID 存在性候选，过滤随机不存在 ID | 不判断权限、不判断任意自然语言问题有无答案 |
| 空值缓存 | DB 确认不存在的资源；可选精确检索空集短缓存 | 403、超时、连接失败不是“空”；不把撤权固化为无结果 |
| Redisson 锁双检 | 同一热点 key 失效时合并重建 | 不替代 DB 唯一约束、revision 校验或消息幂等 |

普通详情请求：认证→参数/速率约束→可用的存在性保护→当前可见性检查→内容缓存→同键短等待锁→**再次读缓存**→有界回源→版本复核/填充→释放。不存在/不可见对外沿用一致错误语义，不能泄漏私有会话存在性。

负缓存默认 5–15s 抖动，按 actor+资源隔离；创建成功清除相关 sentinel。knowledge 查询空集如启用，必须包含当前授权范围摘要、精确 query、检索契约，默认不启用，先评估空间新增文档后的短期陈旧。授权拒绝不写空缓存。

### 5.2 Bloom 生命周期：先正确，再启用强过滤

使用 Redisson OSS `RBloomFilter`，不默认引入 RedisBloom 服务模块。容量按当前 ID 数和增长余量计算，误判率候选 1%；成本和参数在 manifest 固定。误判只允许多一次回源；普通 Bloom 不删除单项，删除对象即使仍可能命中，也由 DB/负缓存确认。

P2 首先 shadow 模式：记录 negative 与真实 DB 结果，不用 negative 直接返回 404。只有以下闭环实现并验证后才允许 hard-negative：

- 启动先 bypass，全量元数据快照构建新 filter generation，记录构建期间新增 delta，再切换 ready；不复用上次 Java 进程的 ready 判断。
- 单 Java 内同类资源的新增提交/增量添加与 hard-negative 读取采用短覆盖屏障；新增可见前应让读路径 bypass，DB 提交并成功加入 filter 后才恢复 ready。Bloom 写失败、未知外部写入或 catalog 同步开始，立即 bypass 并重建；正常读不能等待全量构建。
- 在当前 allkeys-lru 下，位图、配置或 ready 任一驱逐/过期都视为不可用。适配器须以一次受校验的读取确认完整 filter 状态和 generation，再认可 negative；无法保证时保持 shadow，不能拿不完整 Bloom 拒绝真实 ID。
- 批量导入/外部 SQL 必须先显式关闭覆盖保护，结束后重建再开启；未受控外部写入场景禁止 hard-negative。权限变化信号不能冒充存在性增量完成信号。

这解决的是**构建/更新缺口造成的应用级漏判**；“Bloom 算法理论无 false-negative”不能替代上述工程约束。若现有数据量小、DB 存在性索引已很便宜，保留 shadow 或关闭，记录不采用的理由。

### 5.3 Redisson 双检与陈旧持有者

Lettuce 保留承担普通 Redis I/O，新增一个受限 RedissonClient 负责 RLock/RBloomFilter；评估两套连接池和线程开销，不让 starter 自动替换现有 Redis 序列化/超时。实现阶段锁定具体版本与依赖树。

详情/metadata 重建候选 `tryLock(wait<=50ms, lease=2s)`，回源 deadline<=1s；均受请求剩余 deadline 限制。获取后第二次读缓存，仍 miss 才回源；同一线程 finally 中仅解本人持有的锁，捕捉租约过期后的解锁异常，不能掩盖原错误。固定 lease 与 watchdog 方案二选一，不能假设传了固定 lease 仍自动续期。

等待失败只允许受限 DB 降级或明确 busy，不自旋、不无限等待。长 GC/Redis 驱逐可能让两个持有者重叠：Redis 锁只减少重复重建，发布仍受 DB 版本、每次构建唯一 buildToken 及 Lua compare-and-set 保护，过期/被替换 builder 不得发布。锁键被驱逐按锁丢失处理，不认为当前缓存 Redis 能提供耐久锁。

### 5.4 知识库“热点查询”的具体范围

分清三类：

1. **目录、统计、文档 metadata 热点**：第一版正常业务优先做的缓存；键含 site+当前 space set digest+查询/分页参数+缓存 schema。返回前仍应用 Java 当前空间范围和 active 元数据；目录更新事务提交失效。禁止恢复正文全表扫描。
2. **精确问题的 TopK 内容热点**：先在现有默认关闭的性能路径，增加独立精确键分支，与已有语义 select→fresh-get 路径分别评测。键含原样/无损规范化 query 摘要、site+排序 space 集合摘要、fast/hybrid/topK、检索模型/索引配置契约与实验 epoch。共享仅限纯企业内容；带 Memory、附件或会话特征的查询绕过，或明确隔离，不能把一人的追问上下文发给另一人。缓存原 evidence 及完整 lineage，命中后仍 fresh-get 和当前 Java 来源范围确认。模型/索引配置变化可换局部契约，企业文档版本变化不引入全局强制失效 gate。
3. **普通 Chat 的 TopK 内容复用**：当前不能直接打开性能专用开关。后续需设计内部有签名/执行绑定的 cached evidence 输入，由一次完整 Python compute RPC 使用并执行计算边界检查；不新增 prepare/answer 拆分、不恢复旧缓存回调、不复用答案。此项另列接口里程碑，第一版不声称实现普通 Chat 热问加速。

性能 TopK miss 的重建可用同键 RLock 双检；lease/构建 deadline 单独按真实检索时长配置，有界等待，**锁只覆盖检索内容构建，模拟生成在释放锁后独立执行**。正常 Chat 不把生成 RPC 放进缓存锁；在单 RPC 契约下未设计好内容填充时，保持普通检索与原准入保护，不给出虚假的“所有冷热点已合并”承诺。

## 6. RocketMQ：可靠异步落历史，而非 Redis 到期刷盘

### 6.1 采用 durable journal / outbox，承认同步写入成本

P3 才启用异步历史投影。在线事务持久化 `app_chat_events`（含完整已验证 parts/lineage）与 `app_chat_outbox`（引用 event_id），并更新 chat 序号/版本；随后才允许报告 durable 或释放答案。Redis 是可重建近端副本。publisher 读取 outbox 发 MQ，consumer 将事件幂等投影到 `app_messages`。不是“等 TTL 再落库”。

这是用追加持久事件替换在线历史投影写入，**仍有同步 DB 提交，可能不比当前快**。先保留同步 app_messages 并影子投递，验证后再切换；若未改善尾延迟/资源或复杂度不值得，保留同步历史，只把审计/非关键投影异步化。

不选择“先写 Redis、MQ sendAsync 回调后再算可靠”，也不同时依赖 Redis 与 MQ 的双写恰好成功。本机数据库和 MQ/Redis 仍共享硬件故障域；这里承诺的是已提交事件在进程/依赖故障后可恢复，不是单机磁盘损毁零丢失。

### 6.2 规划新增表与事件字段（仅 additive）

| 对象 | 最小字段/约束 |
| --- | --- |
| `app_chats` 新列 | `next_seq BIGINT`、`event_offset BIGINT`、`content_version BIGINT`、`detail_version BIGINT`、删除/迁移状态 |
| `app_chat_events` | event_id PK、chat_id、event_offset、revision、message_id、message_seq、turn_id、event_type、schema、完整 payload、payload_hash、committed_at；UNIQUE(chat_id,event_offset) |
| `app_chat_outbox` | event_id UNIQUE、status、attempts、next_attempt_at、worker_token、lease_until、last_error_code |
| 投影 checkpoint/inbox | 每 chat 已连续应用 offset，event_id 去重；投影与 inbox/checkpoint 同一事务提交 |
| 删除 tombstone | chat_id、deletion_offset、revision、retention；不依赖已级联删除的 chat 外键保存 |

message_seq 与事件 offset 分开：截断后原消息 seq 可能复用，事件 offset 永不回退；不再依赖尚未追平的 `app_messages MAX(seq)+1`。所有消息生成保持服务端 message_id，同 event_id 重试 payload_hash 必须相同，冲突进隔离记录。

删除路径需新增持久 tombstone，保留原有历史迁移文件/表；不能因引入 journal 偷改删除用户可见语义。journal、inbox 清理与备份期限另配置，不能被 Redis 冷会话清理任务删掉。

### 6.3 写入、顺序、幂等与恢复

1. 在线在 chat 行锁事务中检查 actor、busy、revision/execution，分配 seq 与 event_offset，写事件/outbox/版本并提交；不在此事务里等待 Redis 或 MQ。
2. publisher 用有限批量、唯一 worker_token、lease claim outbox；网络发送在 DB 事务外。超时状态未知也用同 event_id 重试；仅当前 worker_token 可标记 sent，过期 worker 不能覆盖新 claim。
3. 使用按 chat_id 分组的 FIFO 发送/消费配置；publisher 对同 chat 顺序调度，不假设 broker 修复生产者乱序。不同 chat 可并发；单 chat 本来受 busy 限制。
4. consumer 先查 tombstone/事件 schema/offset；按权威 journal 补齐有界缺口后推进连续 checkpoint。重复已应用事件直接幂等成功；同 ID 不同内容拒绝。消息插入/截断/删除投影与 inbox/checkpoint 同事务，提交成功才 ACK。
5. 旧 revision 的 append 不能一概丢弃：若它是合法较早历史，应先顺序应用后执行 truncate/delete 事件。只有已被 tombstone、较后有序变更覆盖或非法执行产生的迟到事件才拒绝/忽略，不能把当前 revision 当简单相等过滤器导致漏历史。
6. 暂定 5 次业务重试，指数退避带抖动；具体 SDK/broker 重试配置匹配选定版本，避免双重重试无限放大。耗尽进可追踪死信/隔离表；reconciler 以 journal/checkpoint 检测缺口并有界重放。send 成功也不能立即删除 journal；broker retention 到期可从 journal 恢复。
7. MQ 消费不触发模型、授权重算或“重新放行旧答案”。它保存已经合法提交的历史投影；对外读及未来 Memory 复用仍按当前权限与执行规则。模拟答案在 producer 入口硬拒绝。

### 6.4 读己之写、删除与关联表

List 未命中且投影有延迟时，详情与上下文读取“已连续投影历史 + checkpoint 后 durable journal”，按 message_id/offset 合并，再应用截断/删除。不能只查落后 app_messages 就返回历史缺失。快照 covered_to_sequence、收藏、反馈、分支、临时会话保存、Reader 都必须用同一统一读取抽象。

当前 app_votes/message 外键依赖 app_messages；因此异步切换前须决定并验证：对尚未投影消息的引用操作，事务内按 journal **有界补投影到目标 offset**，再执行原操作；若预算不足返回可重试状态，不能造假“消息不存在”。收藏/反馈作为有序事件或先补投影再事务写入并同步记录变更，避免后来的 append 覆盖用户修改。

删除/截断先提交有序变更及 tombstone/版本，立即使缓存旧版本不可达；延迟 append 不能复活。会话重新创建使用新 ID。重启先恢复未完成 outbox/checkpoint、清除过期 worker claim，期间不把未追平投影当完整历史。

### 6.5 有界积压与故障行为

候选起点：publisher batch=100、consumer batch<=50、消费并发=2、积压上限=10,000 事件或最老年龄 60s（任一触发），均待测。阈值包含业务载荷字节/磁盘余量，不能仅数消息。

MQ 中断时允许在阈值内持久接纳并走 journal 读取；到阈值在昂贵模型调用前停止新增工作，返回明确可重试容量错误。已经生成且已准入的答案预留 journal 空间与提交预算；不能生成完成后因已知积压再无计划丢弃。DB 不可用则不能确认保存。Redis 故障不丢 durable event，MQ 恢复后有限速追平，避免恢复流量再次压垮数据库。

## 7. TTL、冷会话与资源预算

以下是初始实验值，不是已上线默认值：

| 参数 | 提案 | 原因/约束 |
| --- | --- | --- |
| ctx window | N=12，实验 6/12/24 | 同时限制轮次、bytes、token；策略差异另标记 |
| 单 chat 缓存 payload | <=256KiB，单轮<=64KiB | 超限绕过，不截坏 parts；计入 List+meta 的预算 |
| ctx TTL | 空闲30min，±20%抖动；最长驻留6h | 合法读/提交可续空闲TTL，不能越 hard expiry |
| detail TTL | 60s，±20% | DB detailVersion 控制即时变更可见性 |
| TopK TTL | 保留独立300s试验，再比较60/300 | 不改变旧实验；统计 hit/miss 与内容陈旧窗口 |
| cleanup | 每5min，最多200个候选/次、受时间预算 | TTL 为主，任务补偿冷索引/旧版本残留 |
| Pipeline | 每批<=32条命令、响应总量<=1MiB | 部分失败可检测，避免客户端/Redis 响应堆积 |

单机规模优先 `SCAN` MATCH 专用 namespace 的有界游标；每轮只处理有限候选，删除前原子复核版本/last_access/PTTL，防止清掉刚活跃会话。可用 UNLINK 异步释放较大键；禁止 KEYS、全库删除和刷新整个项目 Redis。旧版本键自然 TTL；任务不删除 durable journal、证据 archive 或持久历史。

当前 64MB 缓存预算不能直接照搬承载所有窗口：仅按示例 100 个活跃 chat×256KiB 已约25MiB，未含对象/键/Bloom/锁开销；这不是实测内存。记录 MEMORY USAGE、used_memory、RSS、evicted_keys、命中率与 JVM 堆，先在独立 Compose project/新端口的新缓存中做预算试验，不能改掉现有运行缓存冒充可比 A/B。锁/Bloom 驱逐时正确降级，不靠缓存禁止驱逐来掩盖内存溢出。

## 8. 分阶段施工与交付门槛

| 阶段 | 修改点/拟新增组件 | 进入下一阶段的条件 |
| --- | --- | --- |
| P0 基线 | Store 最近窗口 SQL、ChatContextReader 抽象；冻结原始全量读取对照与窗口 oracle | 相同上下文逐字段/顺序一致；采集 SQL 行数/字节/耗时；不加 Redis/MQ |
| P1 List | ChatContextCache、短 Lua、Pipeline、contentVersion；接 request/提交后失效及全部 mutation | 重复/竞态/撤权/故障回源/内存上限回归通过，建立 SQL vs Redis 配对结果 |
| P2 热点 | ChatDetailCache、KnowledgeMetadataCache、CacheRebuildCoordinator、Bloom shadow、负缓存、Redisson；精确 TopK 先限性能路径 | 假阴性0、漏权限0；单热点实际回源数/等待/失效可见性达标，决定是否启用 hard-negative |
| P3a 影子 MQ | ChatEventJournal、OutboxPublisher、HistoryProjector、Reconciler；独立 RocketMQ Compose/固定版本 | 同步主表保留；影子投影与权威历史对账、kill/retry/DLQ/删除不复活全部通过 |
| P3b 异步切换 | 统一 journal+projection reader、关联表补投影、按 chat 迁移 epoch/读写模式 | 读己之写、seq/offset/删除/收藏/Reader/分支完整回归及三轮故障恢复证据 |
| P4 整体评测 | 新 JMeter 轨道与对账器、冷热/热点/超载/恢复、资源采样 | 满足本版指标；未达标保留失败证据并关闭对应开关 |

开关建议（尚未添加）：context-cache、detail-cache、knowledge-metadata-cache、negative-cache、bloom-mode=off/shadow/enforce、cache-rebuild-lock、history-write-mode=sync/shadow/async。旧性能 question-cache 开关保持原义；新参数归 backend，不能放 Python 环境中。

## 9. 基线、负载和验收

### 9.1 可比性与新的评测轨道

每阶段记录新版本，采用同一源码包中开关 A/B、交错顺序至少3轮；上下文策略变更另设对照。冻结实际工作树源码、JAR、数据库模式、数据/查询摘要、身份/授权拓扑摘要、Redis/MQ 镜像与 SDK、冷热状态、硬件和 JMeter 计划 hash。不归档私有身份文件、正文、DB、模型权重、密钥。

默认 Fast，单 Java active32/queue16/per-user3/wait15s；rerank8、embedding workers4、query gate4、tool workers32/pending16、GPU stage scheduling off；Torch/设备/精度采用所选当前真实基线的显式配置并写 manifest。模型并发与缓存实验分开，不借本方案再调 GPU。旧 EMBED-PARALLEL 短测不等于本版会话/MQ 基线。

正式入口仍为 `scripts/performance/jmeter/run.py`。先扩展并版本化生成器/JMX/Groovy、manifest、分析器：

- chat-read 已存在，但当前全量详情的大小必须固定；1/12/100/1000轮桶分别报告，不能只对短 chat 展示高 QPS。
- **待实现** context-read：调用真实 Java 上下文组装抽象，返回计数/耗时/摘要，不输出文本；loopback performance profile + 正常 session/CSRF/ownership，不能成为生产旁路。
- **待实现** history-persist：受控英文明示测试记录的 journal→MQ→projection 对账，不调用模型、不插入模拟器答案；正确性夹具结果与真实知识库容量分开。
- 检索 track 继续真实已有文档/索引/模型+独立模拟生成，不做 streaming 性能测试、不调用真实生成或外部评分 API。

已有命令示例（本轮未执行；私有文件由现有身份工具在隔离数据库生成）：

```powershell
.\.venv\Scripts\python.exe scripts/performance/jmeter/run.py --identities-file .cache/CHAT-CACHE-PRIVATE/identities.json --queries .cache/CHAT-CACHE-PRIVATE/queries.en.txt --track chat-read --weight-mode fast --users 30 --model arrival --rate 4 --duration-seconds 600 --warmup 0 --environment-id chat-cache-single-v1 --output artifacts/performance/CHAT-CACHE-UNIQUE-A
```

`context-read/history-persist` 目前不能作为 CLI 参数使用，须在新工具版本实现后给出实际命令。现有 chat-read 不支持自动 `--baseline` 比较，另写数值报告，不能伪造现有工具能力。

### 9.2 负载矩阵与待验证目标

| 场景 | 协议 | 必须观察 |
| --- | --- | --- |
| 活跃多员工 | 30独立员工/session/chat，长短历史桶，30s预热另跑，10min稳态×3 | SQL rows/bytes、context P95/P99、每员工成功/拒绝、Redis/JVM/DB资源 |
| 热点击穿 | 80%命中20% key，独立员工保持授权；另测100并发同一失效key，冷/热分开 | 实际构建次数、锁等待/失败、DB/检索回源峰值；只对读取合并，不并行写同 chat |
| 穿透 | 50%随机不存在合法格式ID，另测重复不存在ID；非法参数另分组 | Bloom shadow对账、空缓存命中、存在性SQL率、负缓存基数/内存 |
| 权限/变更 | 命中后撤权、停用用户、public→private、删除/截断/收藏/分支 | 旧 key 不可达、旧builder不能覆盖、Memory/Reader与原规则一致 |
| 突发/热用户 | 固定开放到达曲线，峰值为已实测稳态的2倍，60s后回落，恢复5min | 拒绝仍计失败，成功/全部延迟、goodput、公平性、积压年龄和恢复时间 |
| 耐久/故障 | Redis flush/驱逐、Java kill、MQ断连60s、consumer提交后ACK前kill、乱序/重复/死信重放 | 已确认事件零缺失、无重复投影/复活、读己之写、积压有界 |
| 冷会话清理 | 受控缩短TTL + 真实TTL长测另做，持续活跃与冷 key 混合 | 冷key按期不可读，热key不误删、残留索引收敛、无持久数据删除 |

候选门槛（实施前写入冻结 manifest；均非实测成果）：

- 硬正确性：授权泄漏、已确认消息丢失、重复业务消息、乱序可见、删除复活、模拟答案持久化均为0；一次发生即停止切换。
- 语义不变对照：上下文 message_id/顺序/content/lineage/snapshot coverage 摘要完全匹配；N轮策略单独给定预期。
- Redis 热窗口命中 cohort 的历史大字段 SQL 返回量下降至少80%；窗口组装 P95 相对“有界 SQL”降低至少20%才认为值得保留；主端到端 P95 回退不超过5%，P99逐轮报告不隐去。没达到记录为无证据/不采用。
- 同一版本 key、无故障/lease有效的100并发冷热点回源构建<=1；锁超时可明确拒绝/有界降级，不能把拒绝算成功。Redis锁丢失时不承诺单builder，但陈旧发布必须为0。
- MQ 正常稳态 projection lag P95<=1s/P99<=5s；60s断连后恢复5min内追平；正确性零丢失优先，磁盘/积压全程不超过配置上限。
- 稳态业务未知错误0；过载合法拒绝仍在原始错误率中，恢复阶段无持续容量拒绝。三轮分别报告，不平均P95、不把排队接纳速度当已完成历史落库速度。
- 冷key在TTL到期后不可读；任务索引残留在TTL+两次调度周期内收敛。RSS可能不立即下降，不能将RSS不降直接视为key没清理，或将key消失视为归还了全部进程内存。

### 9.3 回归和结果解释

实施后的组件验证按改动范围运行 `backend/` 的 `mvn test`；涉及 Python 内部契约才从 `agent/` 运行 `python -m pytest`；涉及前端才运行 `pnpm test`、`pnpm exec vue-tsc -p tsconfig.app.json --noEmit`、`pnpm build`。用真实隔离 Redis/MQ 做故障集成，English fixtures/assertions；编译通过不能代替故障/性能验证。本轮未运行这些命令。

计时分开：context_load、db_rows/bytes、redis_roundtrips、pipeline_batch、cache_hit/miss/bypass、fill_wait/build、journal_commit、outbox_age、send_ack、projection_lag、checkpoint_gap、dedup、stale_worker、DLQ、cleanup。`durable_ack` 与 `history_projected` 分别计时；不拿不同请求的P95相加。只记录数值/匿名摘要，业务正文不进报告。

## 10. 回滚、迁移和归档

缓存阶段直接关闭新开关，保留有界 SQL；旧 namespace 等TTL/受限清理。Bloom出错关闭强过滤，RLock出错走受限回源。不能 FLUSHALL 或删除当前历史证据。

异步阶段**不能直接切旧二进制**：停止新异步接纳→drain outbox/消费并从journal修复缺口→逐chat核对连续checkpoint及所有关联引用→切 sync 写模式→验证读己之写→再考虑回退程序。无法追平则继续使用新reader/补偿程序，不能隐藏缺失；additive表和tombstone保留，待迁移策略另审，不做破坏性drop。

本版两份文档及静态源码指纹进入规划归档，HISTORY登记 `planning-only / PLANNED_UNIMPLEMENTED_UNMEASURED`，无运行样本。以后每阶段追加新ID、原始JTL/故障日志/命令/环境/配置摘要与结论；不改本版为“测试通过”。本机 `artifacts/performance/archives/` 不是临时缓存，跨机须复制并核对台账 SHA-256；本轮不提交、合并或推送。

## 11. 技术依据（2026-10-29 阅读）

- [Redis Pipeline](https://redis.io/docs/latest/develop/use/pipelining/)：批量发送减少往返，但服务端需要缓冲响应；本方案据此限制批次与字节数。不是原子性保证。
- [Redis Lua](https://redis.io/docs/latest/develop/programmability/eval-intro/)：脚本执行原子且阻塞其他活动，因此只放有界缓存操作，不放检索和模型。
- [Redisson Locks](https://redisson.pro/docs/data-and-services/locks-and-synchronizers/)：固定lease、watchdog和线程所有权有不同约束；本方案仍用版本/buildToken处理陈旧发布。
- [Redisson probabilistic structures](https://redisson.pro/docs/data-and-services/probabilistic-structures/)：Bloom是概率存在性结构；缓存授权与自然语言答案判断不属于其职责。
- [RocketMQ FAQ](https://rocketmq.apache.org/docs/faq/) 与 [consumer operations](https://github.com/apache/rocketmq/blob/develop/docs/en/Operations_Consumer.md)：至少一次投递要求业务去重；本方案的journal/outbox/inbox是工程设计选择，不是MQ自动提供的全链路exactly-once。
- [RocketMQ FIFO](https://rocketmq.apache.org/docs/featureBehavior/03fifomessage/)：同组生产与消费约束需配套，本方案额外使用不可回退offset和DB对账。

上述在线文档不是本项目已安装依赖的证明；实施时固定版本、保存兼容性验证与真实配置。
