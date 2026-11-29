# 报告恢复元数据追加更正

最终HTML已由ENTERPRISE-SINGLE-20261026-V2-REPORT正确保护，与原report-zh-final.html字节相同。该报告内容SHA-256为a7a4a67127281072e92502d1b13c07733768b7b065312cd78f9989d5b05a7852。

先前复制HTML/JSON后，读取含中文的UTF-8历史记录时被Windows默认GBK解码中断，因此报告包中的HTML完整，但report-archive-supplement.md原本描述的report-supplement.json恢复元数据未生成。性能测试没有受影响，也没有数据或评分变化。

按不可覆盖规则，新增ENTERPRISE-SINGLE-20261026-V2-REPORT-METADATA，使用显式UTF-8生成恢复映射与主档案/报告档案SHA，并保留这次元数据生成失败的原因。此前档案和记录均未改写。

报告HTML在REPORT包的artifacts/performance/enterprise-single-20261026-v2-report-final/report-zh.html。恢复原运行目录时，将相同字节放到artifacts/performance/enterprise-single-20261026-v2/report-zh-final.html。新元数据包report-supplement.json提供该映射。迁移须同时保留主证据、报告包和元数据包，并校验历史记录中的SHA-256。
