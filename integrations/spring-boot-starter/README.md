
# JDocIndex Spring Boot Starter

Optional Spring Boot 3.5 HTTP integration. No changes to the server or parser dependencies. Install locally from the project root.

```bash
mvn -f clients/java/pom.xml install
mvn -f integrations/spring-boot-starter/pom.xml install
```

在应用中引入 `dev.docindex:docindex-spring-boot-starter:0.1.0-SNAPSHOT` 并配置以下属性。需要独立运行 JDK 25 服务。令牌通过环境注入，避免写入配置文件。

```properties
jdocindex.enabled=true
jdocindex.endpoint=http://127.0.0.1:8080
jdocindex.collection=docs
jdocindex.token=${DOCINDEX_HTTP_TOKEN}
```

Inject `dev.docindex.client.DocIndexClient` through a constructor and call `client.search("pressure", 5)`. Auto-configuration is disabled by default and backs off when the application provides a client. [LiveSpring.java](LiveSpring.java) exercises collection creation and search with a real service. To run it set JDI_LIVE_SOURCE to its absolute path and use the [client harness](../../clients/java/README.md) with the starter and Boot dependencies on the client classpath.
