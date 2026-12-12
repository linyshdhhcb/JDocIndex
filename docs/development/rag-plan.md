# ADR · 36–43 可组合索引 / Composable indexing

2026-12-13 · [基线 / Baseline](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md)

## 代码走查 / Source review

文件链接指向上游分支或标签，括号内为本次阅读的 Git blob 短哈希。Links identify files, hashes identify reviewed blobs.

| 项目 / Project | 源码 / Files | 采用的约束 / Decision |
| --- | --- | --- |
| Qdrant | [query.rs](https://github.com/qdrant/qdrant/blob/master/lib/collection/src/collection/query.rs) (d69bb31d2b), [reciprocal_rank_fusion.rs](https://github.com/qdrant/qdrant/blob/master/lib/segment/src/common/reciprocal_rank_fusion.rs) (9a07896848) | 分阶段召回与按名次计分，先按 ID 去重 / Deduplicate IDs before rank fusion |
| Milvus | [task_search.go](https://github.com/milvus-io/milvus/blob/v2.5.4/internal/proxy/task_search.go) (0632245877), [handler_v2.go](https://github.com/milvus-io/milvus/blob/master/internal/distributed/proxy/httpserver/handler_v2.go) (2d91788395) | 搜索窗口和回查分离，检查 HTTP 及业务码，显式一致性 / Check application codes and read consistency |
| Elasticsearch | [CompoundRetrieverBuilder.java](https://github.com/elastic/elasticsearch/blob/main/server/src/main/java/org/elasticsearch/search/retriever/CompoundRetrieverBuilder.java) (0cc8834c33) | 候选窗口与最终 K 分开，限制候选预算 / Bound candidates separately from final K |
| LlamaIndex | [hierarchical.py](https://github.com/run-llama/llama_index/blob/main/llama-index-core/llama_index/core/node_parser/relational/hierarchical.py) (45dd23db51), [semantic_splitter.py](https://github.com/run-llama/llama_index/blob/main/llama-index-core/llama_index/core/node_parser/text/semantic_splitter.py) (7fc10415e8) | 父子关系可回溯，语义断点基于上下文向量 / Preserve parent spans and compare context vectors |
| LangChain | [character.py](https://github.com/langchain-ai/langchain/blob/master/libs/text-splitters/langchain_text_splitters/character.py) (8d97aef76f), [base.py](https://github.com/langchain-ai/langchain/blob/master/libs/partners/openai/langchain_openai/embeddings/base.py) (22e397d4e8) | 按分隔符递归降级，独立管理批大小 / Recursive fallback and independent embedding batches |
| LangChain4j | [EmbeddingModel.java](https://github.com/langchain4j/langchain4j/blob/main/langchain4j-core/src/main/java/dev/langchain4j/model/embedding/EmbeddingModel.java) (d84cbc0933) | 以批为单位约束向量顺序和维度 / Batch shape and ordering are contractual |
| Spring AI | [VectorStore.java](https://github.com/spring-projects/spring-ai/blob/main/spring-ai-vector-store/src/main/java/org/springframework/ai/vectorstore/VectorStore.java) (31b49d4d47) | 检索和写删能力分开，宿主负责适配 / Host-owned search and mutation adapters |
| Haystack | [document_joiner.py](https://github.com/deepset-ai/haystack/blob/main/haystack/components/joiners/document_joiner.py) (27e05fa0a4) | 通道按权重合并，不混加原始距离 / Weight ranks across incomparable score scales |
| Dify | [retrieval_service.py](https://github.com/langgenius/dify/blob/main/api/core/rag/datasource/retrieval_service.py) (b80c2bd6ec) | 外部知识库按知识库 ID 路由，限制阈值和重排范围 / Limit dataset scope and threshold results |
| RAGFlow | [search.py](https://github.com/infiniflow/ragflow/blob/v0.20.5/rag/nlp/search.py) (b1617b9a7b) | 候选精排与召回拆分，限制重排成本 / Rerank only bounded candidates |

## 现状与边界 / Scope

process 能离线导出。任务链路通过 JobEmbeddings 绑定模型身份，支持 Ollama、本地字符向量、兼容 API 和自定义模型。PostgresIndexWork 负责任务租约、证据和发布。直接把数据库调用替换为向量库会丢失事务保障。保留原表、默认行为及复核链路。新 SDK 按能力组合，以已清洗文本为边界。宿主显式注入策略和资源，内核只用 JDK。网络协议与序列化归适配模块，框架依赖留在消费端。禁止隐式跨集合、模型或租户读写。

The existing PG workflow owns leases, evidence, review and atomic publication. Keep its schema and defaults. Compose the standalone path from clean text, independent model, splitter, vector projection and retrieval ports. Frameworks belong to consumers. Do not emulate outbox transactions in an ANN service.

## 2026-12-13 复核 / Architecture review

| 范围 | 使用边界与复核结果 |
| --- | --- |
| 36–37 | 单机目录和任务数据库共享嵌入契约。向量 SPI 用于独立目录，不替换任务库。RemoteLifecycle 实测三种远端服务。更新时先写新向量再删除旧向量，回滚或重放完成前阻止读取。客户端中断测试不涵盖服务端断电、复制或备份恢复。 |
| 38–39 | CLI 和 SDK 保留默认路径。RagPgIT 检查模型身份和激活结果。JsonEndpoint 在实例内限制并发、速率和重试。跨进程配额由部署环境统一实施。对外发送文档前需获得授权。 |
| 40、43 | 独立策略对清洗文本使用 UTF-16 范围，调用 ChunkStrategy.checked 验证覆盖和边界。原任务继续冻结有证据的分块。自定义文本范围不能据此推断页码或表格来源。 |
| 41 | 活动 ID 过滤先于精排。默认 BM25 写入后按需重建，内存随词项和候选数增长。目录串行调用模型与存储，慢请求会阻塞同目录操作。容量评测应包含冷启动、常见词和更新期间的尾延迟。 |
| 42 | 每个授权范围独立绑定目录、SearchPort 和密钥。Dify 测试使用已认证的控制台外部检索路由。宿主负责用户授权、租户映射、连接关闭和日志脱敏。不能用请求中的知识库 ID 代替权限校验。 |

The transactional worker and standalone index share embedding contracts. Only the worker owns publication leases and frozen evidence. Use the standalone index for a single writer with a bounded working set. Its monitor covers remote I/O, and its in-memory lexical index rebuilds after mutations. Keep deployment credentials, access control and resource ownership in the host. The live tests establish client recovery and interoperability for the listed versions. They do not measure distributed durability or concurrent production capacity.

## 实施与验收顺序 / Delivery gates

1. 38–39 模型契约、离线实现、HTTP 批处理、身份固定和错误处理。Verify ordered batches, dimension drift, retry bounds and real local endpoints.
2. 40、43 结构、递归、语义、父子和自定义分块，保留 UTF-16 范围。Test offsets, Unicode, bounds, export and composition.
3. 36 存储 SPI、内存、本地持久化和 pgvector。按来源版本防止旧写覆盖，先投影再激活，失败可重放。Exercise retries, concurrent writes, deletion, recovery and real PG.
4. 37 REST 适配独立验证，禁止将协议单测视为服务验收。Gate each backend on real insert, search, update and delete.
5. 41 BM25、向量、多路 RRF 和精排。Test language boundaries, tie breaks, candidate limits, isolation and latency.
6. 42 宿主适配与外部知识接口。Compile against real framework types, verify authentication and failure paths.
7. 回归和审查。Record actual runs separately from pending service checks, reconcile docs, keep deployment credentials out of source.

## 一致性与容量 / Consistency and capacity

本地目录对应单个写入所有者，保存活动来源和待恢复写入。新版本以稳定 ID 幂等写入，激活前失败不暴露半批数据，删除保留版本墓碑。向量检索只能返回活动 ID。模型或维度变化需新建集合，从源数据重建再切换读端，旧集合可用于回滚。目录含原文，部署方应隔离权限并备份。多节点任务仍使用事务型任务链路。

Use a single owner per local catalog. Project stable IDs, publish atomically, retain tombstones and replay incomplete writes. Never return inactive IDs. Rebuild into a fresh collection for model changes, then switch readers. Back up the protected catalog. Keep distributed job coordination in PostgreSQL.
