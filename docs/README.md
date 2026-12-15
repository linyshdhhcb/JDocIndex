# JDocIndex 文档

[项目首页](../README.md) · [English](README.en.md) · [下载 0.1.1](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1) · [更新记录](../CHANGELOG.md)

**第一次用？** 从[处理一份文档](quickstart.md#java-25)开始。已经有服务在运行，可以直接看[客户端接入](#调用服务)。

## 选择运行方式

| 我想… | 推荐方式 | 下一步 |
| --- | --- | --- |
| 把自己的文件转成 Markdown 和分块 | CLI，JDK 25，无需数据库和模型 | [下载并运行](quickstart.md#java-25) |
| 体验一次从导入到查询的流程 | 临时 Docker 环境，结束后清理 | [运行检索演示](quickstart.md#docker-compose) |
| 给多个应用提供统一的文档服务 | 常驻 HTTP 服务，保留文档和索引 | [单机 H2](deployment.md#h2) · [Compose](deployment.md#docker-compose) · [PostgreSQL](deployment.md#postgresql) |
| 在 Java 应用里处理文档 | JDK 25，嵌入式 SDK 或 Spring Boot Starter | [选择 Maven 依赖](../integrations/spring-boot-starter/README.md) · [运行示例](../examples/README.md) |

## 调用服务

[HTTP 接口定义](../apps/docindex-server/src/main/resources/http/openapi.json) · [Java 17+](../clients/java/README.md) · [Spring Boot 3.5](../integrations/spring-boot-starter/README.md#远程服务--http) · [Python](../clients/python/jdocindex.py) · [Go](../clients/go/client.go)

提交成功表示任务已保存。默认需要人工复核，发布后才能检索。跟着[提交、复核和检索示例](deployment.md#2-提交一份文档)走一遍，再接入自己的应用。

## 处理文档与检索

| 要解决的问题 | 参考 |
| --- | --- |
| 如何只执行一个处理步骤？ | [解析、清洗和分块](guide.md#只提取-markdown或单独清洗分块) · [Java 示例](../examples/consumer/Stages.java) |
| PDF 缺页，Excel 位置不准？ | [扫描件与局部 OCR](guide.md#混合-pdf-与扫描件) · [表头和原始坐标](guide.md#多行表头) · [替换解析器](../integrations/parsers/README.md) |
| 如何更新索引并保留旧版本？ | [任务与复核](guide.md#提交复核与发布) · [版本、备份与迁移](jdbc-jobs.md) |
| 如何选择模型、向量库和排序策略？ | [检索方案](guide.md#选择检索方式) · [RAG SDK](development/rag.md) · [Lucene 加速](../integrations/lucene/README.md) |
| 已有问答框架怎样接入？ | [LangChain4j / Spring AI](development/rag.md#42-应用接入--application-integration) · [Dify](development/rag.md#42-应用接入--application-integration) |

## 部署与运维

- **安装和升级** · [独立部署](deployment.md) · [离线环境](development/offline-kit.md) · [兼容性](compatibility.md)
- **权限和容量** · [多实例授权](shared-authorization.md) · [并发与内存](guide.md#并发与资源限制) · [输入大小](guide.md#输入大小与解析预算)
- **故障处理** · [启动排查](deployment.md#常见问题) · [HTTP 错误与恢复](operations.md) · [指标和追踪](../integrations/observability/README.md)

## 了解项目与参与开发

[架构与源码](architecture.md) · [性能测试](benchmarks.md) · [检索质量](rag-evaluation.md) · [已知问题](ISSUES.md) · [贡献指南](../CONTRIBUTING.md) · [开发与验收资料](development/README.md)
