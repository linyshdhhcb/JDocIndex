# 实测结果 · Benchmarks

[中文首页](../README.md) · [English home](../README.en.md) · [检索评测](rag-evaluation.md) · [验收记录](development/handoff.md)

以下结果来自不同测试。检索速度用合成向量衡量，检索质量用有答案的项目文档衡量，附件验收检查出处和发布条件。各项没有共同的分母。

These are separate workloads. Synthetic vectors measure speed, labeled questions measure evidence retrieval, and file checks measure provenance and review behavior. Results are single-machine observations.

## 检索延迟 / Search latency

![十万分块下，精确检索与 Lucene 的 P50、P95 延迟和 Top 10 重合率](assets/benchmark-latency.svg)

2026-12-14 · Windows x64 · JDK 25 · H2 · [TaskScaleTest](../integrations/lucene/src/test/java/dev/docindex/lucene/TaskScaleTest.java)

在任务库预置 100 份文档、100,000 个分块和 64 维合成向量。建图耗时 75.13 秒。对相同的 30 条查询依次执行精确检索和 Lucene HNSW，各取前 10 条。P95 从 136.72 ms 降到 16.18 ms，300 个结果位置中有 297 个候选与精确检索集合重合。另一次 8 线程、240 次查询测得 869.5 次/秒，P95 为 11.64 ms。

The task store was seeded directly. Building the graph took 75.13 s. The two methods shared 297 of 300 top-ten results across 30 queries. A separate eight-thread run reached 869.5 queries/s over 240 searches. These timings exclude document parsing, network calls and remote inference. The overlap measures approximation, not relevance.

```sh
mvn -Plucene -pl integrations/lucene -am verify
```

[启用加速与增量更新 / Enable live indexing](../integrations/lucene/README.md)

## Retrieval quality

![中文问题回归集，BM25 命中 11 题，术语扩展后命中 14 题](assets/benchmark-quality.svg)

[语料与评测程序](rag-evaluation.md)使用提交 `63c0528` 的 12 篇项目文档。每题必须同时命中预期文件和指定原文。MRR@10 是首个正确结果排名倒数的均值，前十未命中记零。

本地向量使用 256 维字符二元组。等权融合与 10:1 加权融合都没有提高命中数。检查遗漏后发现，问题使用自然语言，证据却写成命令参数、报告哈希字段或 HTTP 路径。用[中英技术词表](../benchmarks/evaluation/technical-terms.tsv)扩展 BM25 查询后，三题分别排在第 2、5、4 位。

The glossary helped match Chinese questions to English identifiers. All three missed questions were used to tune it. The 14/14 score is a regression result on the same set, with no held-out evaluation. The vector baseline uses character bigrams, not a neural embedding model.

## 写入、恢复与隔离 / Ingestion and isolation

| 场景 / Workload | 观测值 / Observed | 测试范围 / Scope |
| --- | --- | --- |
| [写入与重放 / Ingest and replay](development/document-benchmark.md) | 100,000 份文本 · 299,990 块 · 164.834 s | 单写线程，含重放，排除文件解析和 JVM 启停 / Single writer, including replay, excluding file parsing and JVM startup |
| [进程中止 / Abrupt JVM exit](../scripts/benchmark/DocumentIngestBenchmark.java) | 默认延迟写入恢复 49,776/50,000，同步写入恢复 50,000/50,000 | H2 文件库，未模拟断电 / H2 file store, no physical power loss |
| [租户隔离 / Tenant isolation](rag-evaluation.md) | 65,536 HTTP 请求 · 512 次修订 · P95 52.84 ms | 128 个读客户端、2 个租户、2 个写线程，重复探针 / Loopback probes, two tenants, concurrent revisions |

## 附件与质量门禁 / File checks

| 输入 / Input | 核对结果 / Observed behavior |
| --- | --- |
| GDPval-CN · [PPTX](../integrations/parsers/check_slides.py) | 4 份，15 + 67 + 23 + 13 页。118 页均可定位到分块。图表、SmartArt 和非空备注另用受控样例核对。 / All slides mapped to chunks. This measures coverage, not OCR accuracy. |
| GDPval-CN · [PDF](../scripts/check/check-pdf-exclusions.py) | 6 份原件，无匹配规则时 283 个块与 277 处来源保持不变。受控副本排除指定块 12/12，保留同名正文 3/3。 / Reviewed exclusions on a modified copy, not automatic watermark detection. |
| GDPval-CN · [DOCX](../integrations/office/word_pages.py) | 12 份中 2 份被拒绝，10 份完成分页，其中 9 份进入复核，1 份因覆盖不足失败。 / Two rejected, nine sent to review, one failed coverage. |
| GDPval-CN · XLSX | 原件未发现公式。在副本中注入两个过期缓存，均检出，重算后分别为 20 和 30。 / Two stale formula caches detected on a controlled copy. |
| [ChartQA](https://huggingface.co/datasets/HuggingFaceM4/ChartQA) · [中文流程图](https://huggingface.co/datasets/Kingsoft-LLM/QZhou-Flowchart-QA-Benchmark) | 4 道图表题、3 道流程图题可用提取证据复算。[测试代码](../integrations/parsers/check_diagrams.py)负责计算和选项映射。 / Seven evidence checks, not general visual QA. |
| [手机弯曲页](https://github.com/mzucker/page_dewarp) · [阴影图](https://github.com/seungjun45/Water-Filling) | 2 张手机照片命中标题和页码。2 张阴影图与参考图 OCR 文本的相似度由 18.64、85.88 升至 79.71、91.22。 / OCR agreement with reference images, without manual transcripts. |
| [WPS Office](../integrations/office/README.md) | 两份公开中文 OLE 原件核对正文，派生 DOCX 通过审核、检索和删除。 / Two converted documents verified through HTTP. |

## 回归与复现 / Verification

2026-12-14 的 Maven 全模块回归启用了 `office,pdf-evidence,lucene`。181 项中 147 项通过，34 项跳过。另启 PostgreSQL 17 + pgvector、Qdrant 1.13.4、Ollama 0.5.7 和本地 OCR 补测，60 项通过，其中有重复用例。两次均无失败。详见[交接记录](development/handoff.md)。

The two suites overlap. Do not add their counts. See the [test workflow](development/workflow.md) for prerequisites. Charts are versioned snapshots. Regenerate them with `python scripts/benchmark/benchmark-charts.py` and check for drift with `python scripts/benchmark/benchmark-charts.py --check`.

### 对比两次 Lucene 验收

使用相同主机、JDK、内存限制和工作负载。分别保留两次包含 ScaleTest 和 TaskScaleTest 的完整 Maven 日志。以下示例允许各延迟指标比基线高 20%，该阈值由维护者按环境选择。

```sh
python scripts/benchmark/lucene-report.py before.log .build/before
python scripts/benchmark/lucene-report.py after.log .build/after
python scripts/check/regression.py .build/before.latency.json .build/after.latency.json 0.20
```

另看两个 quality.json 的命中数和并发 QPS。命中数表示与精确检索的重合程度，不能推断真实问答准确率。不同机器的 CI 报告只用于留证。
