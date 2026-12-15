# JDocIndex · Spring Boot 3.5

[中文文档](../../docs/README.md) · [English docs](../../docs/README.en.md) · [示例 POM / Sample POM](../../examples/spring-boot/pom.xml)

在 `pom.xml` 的 `<dependencies>` 中添加下面的依赖。示例适用于 JDK 25 和 Spring Boot 3.5。其他用法只需按表替换 `artifactId`，无需添加额外仓库。

Add this dependency to `<dependencies>` in your `pom.xml` for Spring Boot 3.5 on JDK 25. For other setups, change only the `artifactId` using the table below. Maven resolves it from Central.

```xml
<dependency>
    <groupId>io.github.linyshdhhcb</groupId>
    <artifactId>jdocindex-spring-boot-starter</artifactId>
    <version>0.1.1</version>
</dependency>
```

| 用途 · Use | JDK | `io.github.linyshdhhcb` · `0.1.1` |
| --- | --- | --- |
| Spring Boot 本地或远程 · embedded or HTTP | 25 | `jdocindex-spring-boot-starter` |
| Spring Boot 仅远程 · HTTP only | 17+ | `jdocindex-http-spring-boot-starter` |
| Java 本地 · embedded | 25 | `jdocindex-sdk` |
| Java 仅远程 · HTTP only | 17+ | `jdocindex-client` |

从预览版升级时，把依赖版本改为 `0.1.1`，移除 `jdocindex-preview` 仓库。请勿混用源码构建的 `dev.docindex` 模块。

To upgrade from the preview, set the version to `0.1.1` and remove the `jdocindex-preview` repository. Avoid mixing public artifacts and local `dev.docindex` builds.

## 本地处理 · Embedded

自动配置默认关闭。将下列内容放入 `application.properties`。只需解析文件时，省略目录配置即可。Linux 上 Xberg 需要可加载的 ONNX Runtime，见下方示例。

Auto-configuration is off by default. Add the following to `application.properties`. Omit the directory if you only need parsing. On Linux make ONNX Runtime available to Xberg as shown in the example below.

```properties
jdocindex.enabled=true
jdocindex.mode=embedded
jdocindex.directory=./data/index
```

构造器注入 `dev.docindex.app.JDocIndex.DocumentProcessor`，调用 `processor.process(input, outputRoot)`，两个参数均为 `Path`。返回目录包含 `document.md` 和 `quality-report.json`。审核后才调用 `dev.docindex.sdk.LocalIndex.put`。同一来源更新时递增版本号。每个目录只允许一个写入实例，活动索引保存在内存中。多副本应用请使用远程模式。

Inject `dev.docindex.app.JDocIndex.DocumentProcessor` and pass two paths to `processor.process(input, outputRoot)`. Review `document.md` and `quality-report.json` in the returned directory before calling `dev.docindex.sdk.LocalIndex.put`. Increase the revision for each source update. The active index lives in memory with a single writer per directory. Use HTTP for multiple replicas.

Spring 管理处理器与索引的生命周期。可以自行提供 Options、处理器或索引 Bean。Spring closes the processor and index on shutdown. Your own options, processor or index bean takes precedence.

## 远程服务 · HTTP

以下配置使用 [Compose](../../docs/deployment.md#docker-compose) 的默认端口。使用 [H2 单机示例](../../docs/deployment.md#h2)时，将端口改为 `18081`。

The configuration below uses the [Compose](../../docs/deployment.en.md#docker-compose) port. For the [standalone H2 example](../../docs/deployment.en.md#h2), change it to `18081`.

已启用但未指定模式时默认使用 `remote`。启动独立的 JDK 25 服务，准备好集合并设置令牌环境变量。仅回环地址允许使用明文 HTTP。轻量 Starter 不包含本地解析器。

When enabled, the default mode is `remote`. Start a separate JDK 25 server, provision the collection and set the token through the environment. Use HTTPS outside loopback. The HTTP-only starter omits the native parser.

```properties
jdocindex.enabled=true
jdocindex.mode=remote
jdocindex.endpoint=http://127.0.0.1:8080
jdocindex.collection=docs
jdocindex.token=${DOCINDEX_HTTP_TOKEN}
```

注入 `dev.docindex.client.DocIndexClient` 后调用 `client.search("pressure", 5)`。已有自定义客户端时自动配置会让出该 Bean。完整流程见 [LiveSpring.java](LiveSpring.java)。

Inject `dev.docindex.client.DocIndexClient` and call `client.search("pressure", 5)`. A custom client bean takes precedence. [LiveSpring.java](LiveSpring.java) covers submission, approval, publication, search and deletion with a real server.

## Java

无需 Spring。用 `jdocindex-sdk` 运行[文档解析示例](../../examples/consumer/Consumer.java)，或在可抛出异常的方法中索引已审核文本。只调用远程服务时使用 [Java 客户端](../../clients/java/README.md)。

Without Spring, use `jdocindex-sdk` for the [parser example](../../examples/consumer/Consumer.java) or run this snippet inside a method that can throw exceptions. For HTTP alone use the [Java client](../../clients/java/README.md).

```java
try (var index = dev.docindex.sdk.LocalIndex.open(java.nio.file.Path.of("data/index"), "docs")) {
    index.put("pump", 1, "Pump pressure is 001.50 bar.");
    for (var hit : index.search("pressure", 5)) {
        System.out.println(hit.passage().text());
    }
}
```

## 运行示例 · Run the example

以下命令从仓库根目录运行。Linux 用户先运行下列两行，其他平台跳过。Run from the repository root. The first block prepares the native runtime on Linux only.

```sh
python distribution/prepare-onnx.py .build/example-onnx
export LD_LIBRARY_PATH="$PWD/.build/example-onnx${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
```

```sh
mvn -f examples/spring-boot/pom.xml package
java -jar examples/spring-boot/target/jdocindex-demo-1.jar examples/consumer/example.txt
java -jar examples/spring-boot/target/jdocindex-demo-1.jar examples/consumer/example.txt pump 1 pressure
```

第一次只生成待审核文件。第二次将已核对的样例写入 `demo-index` 并检索，结果应包含 `001.50 bar`。请勿对尚未审核的文件传入后面三个参数。

The first invocation only exports files for review. The second writes the reviewed fixture into `demo-index` and searches it. Expect `001.50 bar`. Omit the last three arguments for unreviewed files.

[Demo.java](../../examples/spring-boot/src/main/java/example/Demo.java) 也支持远程模式。设置 `JDOCINDEX_MODE=remote`、`JDOCINDEX_ENDPOINT`、`JDOCINDEX_COLLECTION` 和 `JDOCINDEX_TOKEN` 后，无参运行同一个 JAR 即可查询。For a remote query, set those four environment variables and run the same JAR without arguments.

## 源码开发 · Local development

仅在修改 Starter 源码时需要本地安装。Use these reactor coordinates only for local development.

```sh
mvn -pl modules/jdocindex-sdk -am install
mvn -f clients/java/pom.xml install
mvn -f integrations/spring-boot-starter/pom.xml install
mvn -f integrations/spring-boot-embedded/pom.xml install
```
