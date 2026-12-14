# JDocIndex roadmap · 路线图

[Verification status · 本轮验收](docs/acceptance.md)

| Priority | Exit criterion | 验收标准 |
|---|---|---|
| Release | Independently resolve a signed, versioned SDK and verify the packaged clients | 正式签名、独立仓库解析及客户端验收 |
| Retrieval | Compare filtered exact search and Lucene on the same labelled corpus, including tail latency | 同语料比较召回、引用准确率与尾延迟 |
| Processing | Label multi-page tables and verify page recovery against original evidence | 跨页表格标注与缺页恢复 |
| Operations | Exercise shared quotas and failover across independent hosts | 跨主机限额与容灾实测 |

These are verification goals without promised dates. See [compatibility](docs/compatibility.md) and the [execution log](docs/development/roadmap/B01.md). Report regressions with a sanitized reproducer through [contributing](CONTRIBUTING.md).
