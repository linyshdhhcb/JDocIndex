# Java HTTP client · JDK 17+

Successful responses are limited to 16 MiB. Reduce the search limit if returned evidence exceeds this budget.

Use `io.github.linyshdhhcb:jdocindex-client:0.1.0-preview.2` with the [GitHub preview repository](../../examples/spring-boot/pom.xml). Replace the starter artifact ID with `jdocindex-client`. No Spring dependencies are required.

使用[预览仓库](../../examples/spring-boot/pom.xml)时，只需把示例中的依赖名改成 `jdocindex-client`。以下本地安装命令仅供源码开发使用。

For local development, run `mvn -f clients/java/pom.xml install`, then depend on `dev.docindex:docindex-http-client:0.1.0-SNAPSHOT` in the same local Maven repository. The backend still uses JDK 25. This client needs Jackson 2 and no native libraries. No Central release has been published by this build.

在 JDK 17 或 21 项目中调用独立 JDK 25 服务。服务地址只填 HTTPS 站点根地址，本机也可以使用回环 HTTP。集合名和请求头使用可打印 ASCII，文档内容和查询支持 UTF-8。复用同一客户端，提交和复核重试时复用同一幂等键。请先检查质量报告再决定是否批准。

```java
var client = new dev.docindex.client.DocIndexClient(
    java.net.URI.create("http://127.0.0.1:8080"), System.getenv("DOCINDEX_HTTP_TOKEN"), "docs");
var hits = client.search("泵的额定压力", 5);
```

[LiveClient.java](LiveClient.java) exercises a known synthetic sample only. Run `python clients/java/check.py "<server classpath including H2>" "<client jar and Jackson classpath>" <java17> <java21>` with JDK 25 on PATH. Each run creates a temporary database and random credentials.

## Local publication check

Run `mvn -f clients/java/pom.xml -Ppublication verify` from the repository root to build the binary, sources and Javadoc JARs in `clients/java/target`. This profile does not sign or upload artifacts. Before publishing, verify namespace ownership, select a release version, and follow the [Central requirements](https://central.sonatype.org/publish/requirements/).

该配置仅做本地构建，不会签名或上传。公开坐标的打包与签名步骤见 [Central 发布指南](../../docs/development/central.md)。
