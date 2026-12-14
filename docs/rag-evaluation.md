# 文档检索与租户并发验收 / Corpus and concurrency evaluation

## 数据与方法

[CorpusLoad](../modules/docindex-rag-adapters/src/test/java/dev/docindex/rag/adapters/CorpusLoad.java) 读取 docs/development 下除 handoff.md 之外的 Markdown。本次实测用 63c0528 的 12 篇项目文档，按结构切分为 293 段，每段最多 384 个代码点。14 个中文问题各有一个预期源文件和证据字符串。前十条中，来源和证据均符合才算命中。MRR@10 是首个命中排名倒数的均值，未命中记 0。

| 检索方式 | Hit@10 | MRR@10 |
| --- | ---: | ---: |
| BM25 | 11/14 | 0.589 |
| 本地 256 维字符二元组 | 4/14 | 0.187 |
| 等权 RRF | 11/14 | 0.392 |
| BM25 与本地向量权重 10 比 1 | 11/14 | 0.595 |
| BM25 与本地中英术语扩展 | 14/14 | 0.740 |

新增的 Bm25.glossary 使用 [可编辑技术词表](../benchmarks/evaluation/technical-terms.tsv) 扩展查询。词表只包含术语翻译，无文件名或答案路由。原问题 3、8、14 的证据排名为 2、5、4。它们参与了词表调优，结果只用于回归。调用 `var expand = Bm25.glossary(terms);`，再用 `index.search(expand.apply(query), 10, 50, 0, 1, List.of(), null)` 做本地词法查询。向量通道保留原查询。不要将扩展内容发送到外部服务。

原来的三种含 BM25 的配置均未在前十条找到导入来源键、复核批准的报告哈希、HTTP 健康检查地址的指定证据。查询使用自然语言，目标是命令参数或路径。实际检索应专门评估代码标识符和自然语言间的匹配。权重对比使用同一批问题，未使用独立留出集，不调整 SDK 的全局行为。

## 并发验证

Windows x64、JDK 25、768 MiB Java 堆上限、H2 2.4.240 文件库、连接池上限 32、真实回环 HTTP。128 个读客户端分别使用两个租户的令牌。每个租户有同名不同内容的授权文档和与查询完全匹配的禁读文档。两个独立写线程共执行 512 次修订。逐条检查状态、禁读来源、租户正文和修订号。

| 运行 | 请求 | 吞吐 | P50 | P95 | P99 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 18beab3 | 65,536 | 5,348.8 次/秒 | 19.12 ms | 52.84 ms | 87.48 ms |
| 历史基线 | 65,536 | 3,287.7 次/秒 | 21.81 ms | 111.24 ms | 165.85 ms |

延迟从客户端发出 HTTP 请求计至接收完整响应。无重试、无预热。初版测试混用 130 个线程，写线程结束后并发读超过 128 个许可，触发 429。现将写线程单列，不增加服务端许可。读写并发验证使用重复探针查询，不代表真实用户查询分布。该测试没有覆盖大规模库容量、跨机网络、云推理、长时间稳定性或凭据中心故障。

## Reproduction

From the checkout root, compile the adapter tests with JDK 25. H2 is a test dependency. Use the test runtime classpath including docindex-rag, docindex-rag-adapters, Jackson and H2. The example assumes a local Maven repository at the standard location and the release extracted in RELEASE_HOME.

```powershell
mvn -pl modules/docindex-rag-adapters -am test-compile
$cp = "modules/docindex-rag-adapters/target/test-classes;modules/docindex-rag-adapters/target/classes;modules/docindex-rag/target/classes;$env:RELEASE_HOME/lib/*;$HOME/.m2/repository/com/h2database/h2/2.4.240/h2-2.4.240.jar"
java -Xmx768m --enable-preview -cp $cp dev.docindex.rag.adapters.CorpusLoad 65536
```

The benchmark reports source-and-span hit rate and reciprocal rank for 14 hand-labeled cases. It separately verifies authorized HTTP retrieval under concurrent publication. All corpus data stays local. Do not extrapolate these figures to cloud models, larger collections or a service-level objective.
