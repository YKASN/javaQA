# V3-A 单机容量校准实施计划

执行前冻结：2026-10-27。父计划：../ENTERPRISE-OPT-20261026-V3/plan.md。本版只增加评测协议，不修改 Java/Python 服务策略，不引入 Redis/MQ，不修改默认环境。

## 问题与固定条件

V2 的 35 秒恢复负载虽全部完成，但前五轮成功 P95 约 20 秒；不能由此认定 1 RPS 可持续。本版先测短期稳定档，供后续分阶段准入选择对照负载。保留单 Java + 单 Python、本机真实 85 文档/771 向量、既有 embedding/reranker、30 个独立员工与显式开发空间授权、Fast。只用独立 3–4 秒模拟生成，真实生成 HTTP 禁用，不持久化模拟答案。

## 顺序与冻结门槛

1. 启动本项目既有 Milvus/etcd/MinIO；不启动旧项目容器，不复制替代语料。核对语料、模型、索引、JAR 指纹。
2. 构造新隔离 H2 和独立身份；使用真实签名 SSO/CSRF/聊天归属/来源检查。Java 保持 8 执行、16 等位、单员工 3、等位 15 秒，SQL 观测开启。
3. JMeter 固定种子开放随机到达，均匀分配 30 人：0.25、0.5、0.75、1 RPS，各注入 180 秒，尾部容许 60 秒用于收集失败；不是容许门槛延长到 60 秒。
4. 每档必须同时满足：全部请求成功且既有工具门禁通过；成功 P95 ≤15 秒；准入等待 P95 ≤2 秒；停流排空 ≤10 秒；末分钟平均服务端排队数不超过第 60–120 秒平均值 +1；结束 active/queued 均为 0。每个 60 秒窗口的 2 秒采样至少 24 个，否则观测不完整，不能通过。
5. 第一档失败立即停止升档；选择已通过的最高档做 300 秒 ×3 复测。所有复测都必须通过，否则只报告探索数据，不声明稳定档。若首档失败则不强行产生稳定容量结论。本版确认轮失败仍收集剩余轮次。
6. 服务同一生命周期，未显式请求预热；首轮可能包含模型首请求效应，后续热态。每档单独保存，不计算跨档收益；记录 CPU/RSS/SQL、实际到达/每员工完成、成功与拒绝分位、阶段耗时、队列采样和排空。随机到达并非每秒固定个数。

## 命令、回归与证据

根目录：

```powershell
.\.venv\Scripts\python.exe -m pytest scripts/performance/jmeter/tests scripts/performance/tests infrastructure/model_simulator/tests -q
.\.venv\Scripts\python.exe scripts/performance/real_kb.py --existing-runtime .cache/reranker-20261025 --private-runtime .cache/capacity-20261027-v3a-v1/runtime --output artifacts/performance/capacity-20261027-v3a-v1 --admission on --employees 30 --sql-observation on --workload capacity
```

新建目录且禁止覆盖。JMeter 原始 JTL/manifest/summary、runtime 数值、源码快照、capacity.json 与中文 report-zh.html 归档；私有身份/数据库/业务日志留在 .cache。容量边界失败是正常诊断，保留其原始失败门禁，不能改写成成功。工具退出码 0 仅表示三轮确认通过，需读取 capacity.json 判断各档；边界失败不删除。

正式测试前验证新增门禁的负例，测试后核对无模拟 assistant/Memory 落库、语料/索引不变和自启动服务已停止。服务代码未改，使用上一版已验收 JAR；本版回归重点是工具，不用重复全部前端构建冒充服务新增验证。

本阶段只完成 A0，换序突发 A1、受控重试 A2 和 B/C/D 各自建立子版本后执行。最高档是本机短期结果，不是生产 SLA、长稳或真实答案质量。

## 回滚

不改服务默认配置，停止本轮自己的应用进程即可。新增 capacity 协议为显式选项，旧 normal/overload/enterprise 保持原行为。历史输出与归档保留；不回滚或删除既有数据库。
