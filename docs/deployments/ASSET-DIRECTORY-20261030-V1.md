# 本地资源目录改名与清理，2026-10-30

按用户要求，将根目录 data-persistence/ 原地改名为 local-assets/。没有复制模型、重新下载权重或生成旧目录兼容链接。目录当前仅保留 models/、data/、volumes/ 与 README.md；Java/MyBatis/MySQL 和 Java Milvus SDK 仍为权威持久层。

## 路径与清理

- agent/.env 中意图Embedding、查询Embedding、重排三个模型路径已更新；凭证及其他功能开关未改变。
- Embedding、重排、分词器、MiniCheck 的代码默认路径与当前示例/说明同步更新；Minicheck本次未新安装权重，不能将路径更新称为其模型验证。
- 删除启动/测试工具中将旧持久层目录加到PYTHONPATH的无效项；不将local-assets加到Python包路径。
- 删除仅含.pyc的data_persistence/、storage/、services/、tests/，以及.pytest_cache/和0字节db.sqlite，共80文件、1,004,194字节。清理前逐目录核对文件类型与reparse point，操作均限定在已解析的本项目资源目录。
- 旧data/与volumes/尚不能仅凭“不在当前业务路径”证明可丢弃，继续保留。模型18文件，旧输入510文件、旧卷546文件，共1074文件逐项SHA256与改名前一致。
- 更新.gitignore，模型、数据和卷继续忽略；原data-persistence/路径防止重新生成并误提交。旧日期验收与历史说明不全局替换，历史评测工具中的旧路径不代表当前运行配置。

## 验证结果

| 检查 | 结果 |
| --- | --- |
| Agent完整pytest（agent/执行） | 478通过，1跳过 |
| BM25/英文分析/共享索引/启动器相关pytest | 17通过 |
| Java编译与相关集成测试 | 9执行通过，30个Redis条件测试跳过；失败/错误0 |
| 离线真实CUDA模型加载 | 新路径Embedding输出1×384，重排分数有限，未下载模型 |
| 日常启动日志 | 从local-assets/models/bge-small-en-v1.5加载 |

Java/Python/Vite由同一工作区日常启动器重新启动。新日志目录由 D:/javaqa-runtime/javaQA-daily/latest-launch.txt 指向；模型探针、测试原始日志和目录改名前清单保存在 D:/javaqa-runtime/ASSET-DIRECTORY-20261030-V1/。没有调用外部生成或评分API，不属于QPS、P95、答案质量或全格式附件验收。没有重复执行未受影响的前端构建。

本次先修正了源码路径批量编辑中一个单元素tuple逗号和几种未匹配的旧PYTHONPATH表达式，再验证全部相关Python源码语法、执行上述测试；没有在错误中间版本启动日常系统。目录改名之前先停止本项目日常进程，模型探针退出后才重新启动；MySQL和索引存储未迁移/重置。
