# 完成交付补充记录

本机普通启动配置已采用去重开启、CPU8、batch8；代码和示例保留跨硬件可移植的CPU4默认值，推荐实测配置另存runtime-profile.json。普通Agent和Java的PERFORMANCE_TEST_ENABLED均仍显式为false。

落盘时第一版辅助脚本仅用正则识别 `PERFORMANCE_TEST_ENABLED=false`，未识别环境文件中合法的 `PERFORMANCE_TEST_ENABLED='false'`，因此校验失败并在写文件前退出。它不是运行时性能或授权失败，也没有开启性能模式。原日志保留，修正版使用dotenv解析、确认原文件与私有备份完全一致后，只更新已验证的三个reranker参数；再次核验两端性能模式仍关闭。失败和修正分别见adopt-local-profile.log、adopt-local-profile-v2.log及adoption-correction.json，未覆盖第一次尝试。

正式结果、排序回归及四项动态安全负例均在此落盘步骤之前完成。配置解析修正未改被测Python/Java源码，不改变既有JMeter结果。专用Java/Python/模拟器和本项目压测Docker容器在完成后停止，语料、索引、数据库及证据档案保留。
