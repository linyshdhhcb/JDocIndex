# JDocIndex 0.1.0 运行手册

## 先试一份文档 · Try a document

安装 JDK 25，解压后进入包含 `bin` 和 `lib` 的目录。选择与你的系统对应的命令。这个示例不需要数据库或模型服务。

Install JDK 25 and open the extracted directory containing `bin` and `lib`. Run the command for your platform. The sample works without a database or model server.

```powershell
.\bin\docindex.cmd process examples/consumer/example.txt --out output
```

```sh
./bin/docindex process examples/consumer/example.txt --out output
```

打开终端显示的目录，检查 `document.md`、`chunks.jsonl` 和 `quality-report.json`。正文应包含 `001.50 bar`。

Open the directory printed by the command. Check the text, chunks and quality report. The extracted text should include `001.50 bar`.

## 独立检索与 Dify / Standalone retrieval and Dify

在解压目录执行。Windows 使用分号分隔运行时 classpath。只用于允许自动索引的资料。同一文件若有变化需增加版本号。示例使用文件名作为来源键，请避免同名覆盖。

Run from the extracted package. Use a semicolon between classes and lib/* on Windows. The example processes approved files, indexes Markdown locally, and performs hybrid retrieval. Filenames are source keys. Increment the revision when changing content.

```sh
javac --release 25 -encoding UTF-8 -cp "lib/*" -d classes examples/consumer/RagConsumer.java
java --enable-native-access=ALL-UNNAMED -cp "classes:lib/*" RagConsumer examples/consumer/example.txt rag-work 1 bar
```

可选 Dify 模式使用环境变量 DIFY_KEY（至少 32 个随机字符），在最后追加端口 18081。服务只监听本机。用受控 HTTPS 代理转发 POST /retrieval，Dify 端登记代理根 URL、相同密钥和外部知识库 ID manual。仅在隔离测试环境下运行该示例。宿主应限制请求时长、请求频率和文档访问权限。

For the optional Dify mode set a random DIFY_KEY of at least 32 characters and append 18081 after bar. Forward POST /retrieval to the loopback listener through a protected HTTPS proxy. Configure its base URL, the same token and knowledge ID manual in Dify. This example is for isolated tests. Enforce deadlines, quotas and document access in the deployment.

## 按需运行一个阶段

只提取 Markdown 使用 `parse`。以下命令在解压目录运行，Windows 将 `./bin/docindex` 换为 `.\bin\docindex.cmd`。不需要 PostgreSQL、Ollama、HTTP 服务或 worker。扫描图片仍需 OCR 语言包。

```bash
./bin/docindex parse examples/consumer/example.txt --out preview
./bin/docindex clean examples/consumer/example.txt --out cleaning
./bin/docindex chunk examples/consumer/example.txt --out chunks
```

每条命令分别输出一个新目录路径，原文快照位于对应输出根目录的 `.work` 下。

| 命令 | 输入 | 主要结果 |
| --- | --- | --- |
| parse | 支持的文档格式 | 读取返回目录内的 `document.md`。同时保留解析证据和质量报告，跳过清洗、分块。 |
| clean | UTF-8 的 .md、.markdown 或 .txt，最多 8 MiB | `cleaned.json`，含原文、清洗后内容和变更记录。 |
| chunk | 同上 | `chunks.jsonl`，直接按原文分块，位置指向输入 Markdown。可用 `DOCINDEX_CHUNK_MAX_CODE_POINTS` 调整上限。 |
| process | 支持的文档格式 | 解析、清洗后再分块，输出完整本地产物。 |

已有 Markdown 时，直接将文件交给 clean 或 chunk。两者都不调用 Xberg。处理 PDF 等文档且需要保留原始页码时使用 process，避免中途仅传递纯文本。

Java 入口见 `examples/consumer/Stages.java`，每次任选一个阶段。Windows 将类路径中的冒号换为分号。

```bash
javac --release 25 -encoding UTF-8 -cp "lib/*" -d classes examples/consumer/Stages.java
java --enable-native-access=ALL-UNNAMED -cp "classes:lib/*" Stages parse examples/consumer/example.txt work
java -cp "classes:lib/*" Stages clean examples/consumer/example.txt work
java -cp "classes:lib/*" Stages chunk examples/consumer/example.txt work
```

## 解压后首次运行

在解压目录用 Python 3.9+ 运行 `python check-host.py --report host.json`（macOS / Linux 可用 `python3`）。该命令离线校验清单、JDK、架构和系统库，启动真实解析子进程并核对样例及原生库清理。成功退出码为 0，报告只代表当前机器。Linux 先按下文准备 ONNX Runtime。

Xberg 1.5.4 的 Apple Silicon 原生库要求 macOS 15 或更高版本，使用 ARM64 JDK，不能使用 Intel JDK。Linux x86-64 和 ARM64 要求 glibc 2.28+。国产服务器按实际 CPU、用户空间 ABI 和 JDK 架构判断，适配结果以目标机自检为准。当前没有 LoongArch、SW64 或 Intel Mac 版原生库。

使用与 CPU 架构匹配的 JDK 25。先查看 `platform.json`，`universal` 保留原始 JAR，精简版只适用于标注的系统和架构。不要混用两个发行包的 lib 目录。Windows 用 x64，macOS 用 Apple Silicon 和 ARM64 JDK，Linux 用 glibc x64 或 ARM64。精简版不含 musl。Docker 相关文件仅放在 Linux 版及完整版。

Linux 的 `bundledOnnx` 为 false 时，联网准备机先执行 `python3 prepare-onnx.py ./onnx`，再将整个目录复制到同架构目标机。CLI 自动读取 onnx 目录，直接使用 SDK 时需设置 `export LD_LIBRARY_PATH="$PWD/onnx${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"`。在 macOS 上无需此步骤。

Windows PowerShell 在解压目录执行以下命令。Linux 和 macOS 用 ./bin/docindex，类路径分隔符用冒号。如果解压工具忽略执行位，先执行 `chmod +x bin/docindex`。

```powershell
chcp 65001
java -version
.\bin\docindex.cmd process .\examples\consumer\example.txt --out .\preview
javac --release 25 -encoding UTF-8 -cp "lib/*" -d classes examples/consumer/Consumer.java
java --enable-native-access=ALL-UNNAMED -cp "classes;lib/*" Consumer examples/consumer/example.txt sdk-output
```

两条路径都不需要数据库、模型或网络。核对输出中的 document.md、parsed.json、chunks.jsonl 和 quality-report.json。输出目录建议每次新建。SDK 入口在 lib/docindex-app 普通 JAR，保留 lib 下原始文件，sdk/jdocindex-sources.jar 可以挂到 IDE。Source.open 返回的流由 SDK 在快照后关闭。

## 排查 Jackson 与 POI 冲突

宿主运行时的依赖可能和 SDK 编译时不同。先在宿主项目根目录查看 Maven 实际选择的版本，再检查最终运行类路径。若报错只在部署后出现，优先检查部署目录。

```bash
mvn dependency:tree -Dverbose "-Dincludes=com.fasterxml.jackson.core:*,com.fasterxml.jackson.datatype:*,org.apache.poi:*,org.apache.xmlbeans:*,commons-io:commons-io,org.apache.commons:commons-compress"
mvn org.apache.maven.plugins:maven-dependency-plugin:3.11.0:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/host.cp
python /path/to/JDocIndex/check-dependencies.py --classpath-file target/host.cp
```

最后一行替换为解压目录中的脚本路径。也可在发行包目录执行 `python check-dependencies.py --lib /path/to/host/lib --office`。脚本使用 Python 3.9+ 标准库，读取 JAR 的类名和 SHA-256，不执行宿主代码。自动检查 Jackson，检测到 `docindex-parser-office` 或指定 `--office` 时再检查 POI、XMLBeans 和相关 Commons 组件。

| 检查结果 | 处理方式 |
| --- | --- |
| `MISSING` | 检查排除项、运行时作用域和部署目录，补回所列依赖。 |
| `DUPLICATE` | 所列 JAR 提供同一个类。排除重复来源，清理旧部署目录后再构建。 |
| `DIFFERS` | 文件与验证过的版本或字节不同。核对实际版本、重打包和宿主 BOM。此提示本身不能证明一定不兼容。 |

退出码 0 表示所查组件匹配，1 表示有差异，2 表示输入无效。适用于平铺的 JAR 类路径，嵌套包请先解压实际依赖。类加载器隔离、重定位和其他库的兼容性仍需由宿主测试验证。

### 使用 Maven 对齐版本

在 JDocIndex 源码根目录执行 `./mvnw -Poffice,pdf-evidence -DskipTests install`，Windows 使用 `.\mvnw.cmd`。下列 `dev.docindex` 坐标用于源码构建，需安装到可访问的本地或内部仓库。只需要嵌入式 SDK 时，可直接从 Maven Central 引入 `io.github.linyshdhhcb:jdocindex-sdk:0.1.0`。解压包的 `sdk/docindex-bom.pom` 可供核对，单独安装 BOM 不会安装 SDK 模块。

将下列依赖管理项合并到宿主 POM，按需声明 `dev.docindex:docindex-app` 和 `dev.docindex:docindex-parser-office`。BOM 只管理版本，不会自动添加 POI。

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>dev.docindex</groupId>
            <artifactId>docindex-bom</artifactId>
            <version>0.1.0</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

检查宿主已有的直接版本、父 POM 和其他 BOM，移除或调整覆盖目标版本的声明，再生成类路径复查。确认宿主自己的 JSON 序列化、Excel 读写和其他依赖仍兼容。当前组合为 Jackson core、databind、datatype-jdk8 2.23.0，annotations 2.23，POI 三个组件 5.4.1，XMLBeans 5.3.0，Commons IO 2.18.0。完整清单见 `dependencies.tsv`。

| 实测替换单个组件，其余保持上述组合 | 复现的错误 |
| --- | --- |
| jackson-core 2.13.5 | `NoSuchMethodError: BufferRecycler.releaseToPool()` |
| poi 4.1.2 | `NoClassDefFoundError: org/apache/poi/logging/PoiLogManager` |
| commons-io 2.8.0 | `NoSuchMethodError: UnsynchronizedByteArrayOutputStream.builder()` |

在源码根目录验证独立 Maven 宿主，先安装上面的模块，再执行以下命令。示例会用宿主 Jackson 读写 SDK 配置，用宿主 POI 创建工作簿，并由 SDK 核对 A1 的内容和位置。

```bash
./mvnw -f examples/maven-host/pom.xml compile org.apache.maven.plugins:maven-dependency-plugin:3.11.0:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/host.cp
python scripts/check/check-maven-host.py
```

若宿主必须保留旧版本，可用发行包的 `bin/docindex` 或 `bin\docindex.cmd` 独立运行，或通过下文的 HTTP 服务提交和检索。让宿主与 JDocIndex 各自加载自己的依赖，不把发行包的 `lib/*` 混入宿主类路径。

## 复用宿主连接池和线程池

已有 `DataSource pool`、`HttpClient http` 和 `Executor jobs` 时，可直接传给 SDK。`ExecutorService` 也可使用。以下示例假设已显式执行 `JDocIndex.migrate(pool)`，且集合 `docs` 已创建。

```java
// 服务启动时
var worker = JDocIndex.worker(config, pool, http, jobs);
worker.start();

// 请求处理中，提交成功只表示已受理
try (var index = JDocIndex.open(config, pool, http)) {
    var id = index.submit("docs", sourceKey, requestId, file).jobId();
    System.out.println(index.getJob(id).status());
}

// 服务停机时
worker.close();
```

在长驻服务中，可在启动时调用 `examples/consumer/Consumer.java` 的 `startWorker`，保存返回值，停机时调用其 `close()`。不需要为每个请求启动一个 worker。只提交文档或查询时，用 `JDocIndex.open` 即可。

- 构造时不建表、不连接数据库、不提交任务。worker 只启动一次。先关闭 worker 和 index，再由宿主关闭线程池、HTTP 客户端和连接池。
- 索引作业使用传入的线程池，每个 worker 同时处理一个作业。调度心跳、派发和解析监控独立运行。原有三参数 `worker(config, pool, http)` 保留默认执行方式。同步提交、查询仍在调用线程执行。
- 为作业保留可用线程，避免让 HTTP 客户端的异步工作或等待作业完成的调用占用同一个单线程池。建议使用拒绝时抛出异常的策略。已关闭的 `ExecutorService` 无法启动 worker。运行中被拒绝或排队超过 30 秒还未开始的任务按原调度策略重试。30 秒不限制正文处理时长。

## 订阅索引进度

有任务 ID 后，可从同一命名空间的任意 `DocumentIndexer` 订阅，即使 worker 运行在别的进程。下面的代码打印当前状态和后续变化，最多等待两分钟。超时退出只停止订阅，任务可继续运行。常驻服务可参考 `examples/consumer/Consumer.java` 的 `observe` 方法保存订阅句柄。

```java
try (var watch = index.subscribe(jobId, progress -> {
    System.out.printf("%s %s%n", progress.status(), progress.stage());
    if (progress.chunkCount() > 0) {
        System.out.printf("分块进度 %d/%d%n", progress.completedChunks(), progress.chunkCount());
    }
    if (progress.errorCode() != null) System.err.println(progress.errorCode());
})) {
    watch.completion().toCompletableFuture().get(2, java.util.concurrent.TimeUnit.MINUTES);
}
```

- 首次读取在调用线程完成。任务不存在或不在当前命名空间时，`subscribe` 直接抛出 `IllegalArgumentException`。首次查询失败会抛出 `SQLException`。
- 每个订阅用独立虚拟线程串行回调。首次推送当前快照，之后只通知变化。默认每次回调或读取结束后等待 1 秒，也可使用 `index.subscribe(jobId, Duration.ofSeconds(2), listener)` 自定义间隔，最短 1 毫秒。每个订阅每轮查询一次数据库，回调期间不占用连接。大量订阅时请按连接池容量调大间隔。
- `JobProgress` 包含任务 ID、版本、派发序号、业务状态、阶段、已完成分块数、总分块数、错误码、质量报告哈希和当前生效标识。总数为零时不计算百分比。分块写完还需等待 `PUBLISHED` 才能认定发布成功。
- `REVIEW_REQUIRED` 会继续等待复核。请按下文核查报告和正文后再决定。收到 `PUBLISHED`、`FAILED`、`CANCELLED` 或 `SUPERSEDED` 时，`terminal()` 返回 true，回调后自动停止。对已结束任务订阅会收到一次最终快照。重试后需要重新订阅。
- `watch.close()` 只停止这项订阅，`index.close()` 停止其全部订阅。正在执行的查询或回调可能尚未返回。在回调外等待 `completion()` 可确认订阅已经结束。后续查询或回调抛错会使该订阅异常结束，不会修改任务或中断其他订阅。业务失败通过 `FAILED` 和 `errorCode()` 表达。
- 订阅读取数据库中已提交的进度，两次读取之间的短暂变化可能合并。不提供历史事件回放或逐条送达保证。重新连接时可直接再次订阅或用 `index.getJob(jobId)` 查询当前状态。

## 索引与复核

准备 PostgreSQL 17、pgvector 0.8.7、Ollama。配置模板 docindex.env.example 仅供对照，程序从环境读取，密码和 HTTP 令牌由部署环境注入。默认库 docindex，端口 15432，用户名 docindex。先在联网准备机执行 `ollama pull all-minilm:22m`，再在同版本离线主机恢复整个模型目录（含 manifests 和 blobs）。通过 OLLAMA_MODELS 指向该目录后启动 Ollama。提前准备 chi_sim.traineddata 和 eng.traineddata，记录哈希并随部署文件核验。模型、语言文件及数据库均由部署方单独提供。用独立终端运行 worker，两端使用相同的绝对路径、命名空间和解析配置。

```powershell
$env:DOCINDEX_DATA_DIR = Join-Path $PWD 'data'
$env:DOCINDEX_OLLAMA_MODEL = 'all-minilm:22m'
$env:DOCINDEX_OCR_TESSDATA_DIR = 'C:\models\tessdata'
$env:DOCINDEX_XLSX_CELLS = 'true'
$cli = '.\bin\docindex.cmd'
& $cli migrate
& $cli doctor
& $cli collection create docs
# 在另一个配置相同的终端执行 .\bin\docindex.cmd worker
& $cli ingest examples/consumer/example.txt --collection docs --source-key pump --idempotency-key pump-v1 --wait 90
& $cli job get $id
& $cli review approve $id --report-hash $hash
& $cli job get $id
& $cli search --collection docs --query pressure --limit 5
```

使用 --wait 时把返回的 submission.jobId 赋给 $id，未等待时使用 jobId。等待超时仍可继续查询。REVIEW_REQUIRED 时用 artifactRef 到 data/artifacts 下核对原件、Markdown 与质量报告，再将 qualityReportSha256 赋给 $hash。异常可执行 `review reject ID --report-hash HASH --reason TEXT`。PUBLISHED 后才能检索。重试使用 job retry，取消使用 job cancel，删除使用 source delete KEY --collection docs --idempotency-key NEW_KEY。使用新键提交更新。用 --help 显示完整命令。

## 迁移、诊断与隔离

升级前停止写入及所有 worker，备份 PostgreSQL 与共享数据目录，保留原版本和配置。先在空目标恢复演练，使用具备 schema 与扩展权限的迁移账号执行 migrate。Flyway 从 app JAR 加载 V1 至 V10，包内 migrations 仅供核对。再次 migrate 应无新增迁移。校验失败时停止升级，保留日志并核对版本，禁止修改已执行的 SQL 或跳过校验。回退时同时恢复旧库、旧产物和旧程序。在 doctor 验证模型摘要、维度、迁移和 parser 后再恢复流量。模型变化使用新 collection 并重建索引。

NATIVE_LOAD_FAILED 时检查 java -version、架构、lib/xberg-1.5.4.jar 的 SHA256、系统库、临时盘空间和执行权限。清除旧 XBERG_FFI_LIB_PATH 覆盖，确保从同一发行包加载 Java 和 native。只读镜像需要可写且允许动态加载的临时目录和数据卷。OCR 失败时另查语言文件及权限。可在完全断网环境先用 process 处理中文扫描件，再以同机回环地址运行 doctor、建集合、提交该样例、复核、检索并核对原页。不要在断网阶段执行 pull。限制出站时保留本地数据库与模型服务的访问。

## Linux 镜像与隔离验收

Linux glibc 上的 Xberg 1.5.4 需要 ONNX Runtime 1.24.2。Docker 构建阶段会自动下载、校验并复制原生库与许可文件。

准备阶段在解压目录运行 `docker build -t jdocindex:local .`。默认镜像基于 eclipse-temurin:25-jre-noble，正式打包可用 --build-arg BASE 传入审核过的摘要。事先准备 pgvector/pgvector:0.8.7-pg17-bookworm 和 ollama/ollama:0.5.7 镜像。用 docker save 和 docker load 将三者转入验收机。设置 OFFLINE_MODELS 为 Ollama 模型目录的独立可写副本，OFFLINE_TESSDATA 为只读语言目录，均为绝对路径。不要使用生产目录。Linux 需要 Docker Compose v2 和 Python 3.11+。

在解压目录执行 `python smoke-isolated.py`。脚本使用随机项目名、新库和独立卷。Compose 禁止拉取镜像，数据库使用 network_mode none，Ollama 和 CLI 共享它的回环接口。脚本只对内置中文扫描测试件核对哈希和关键值后自动审批，检索必须定位到第 1 页。退出时删除该临时项目的容器和卷，保留挂载的模型副本。当前 Windows 会话无法连接 Docker 管道，此项需在 Linux 验证后才能认定通过。

升级本版本前先排空旧版 OCR 任务。启用 OCR 的 PDF 会优先保留每页有可靠文字区间且未检测到图片的文字层，处理指纹已变。若使用外部 XBERG_FFI_LIB_PATH 或 xberg_ffi.library.path，需提供与发行包对应平台二进制逐字节一致的绝对路径。通常保留默认的内置库即可。


Linux CI 在临时 runner 中执行 scripts/release/linux-offline-check.py。联网准备阶段检查 tessdata_fast 4.1.0 文件哈希，离线运行时要求 all-minilm:22m 摘要为 1b226e2802dbb772b5fc32a58f103ca1804ef7501331012de126ab22f67475ef。镜像或模型缺失时应在准备阶段补齐并重新验收。

## 回环 HTTP 示例

设置随机的 DOCINDEX_HTTP_TOKEN（至少 16 字符），执行 `serve --port 8080 --worker`。省略 --worker 可独立运行受理端。默认绑定 127.0.0.1。容器内可显式设置 DOCINDEX_HTTP_BIND=0.0.0.0，并仅向宿主机 127.0.0.1 发布端口。健康检查和静态接口文档可匿名读取。所有 `/v1/` 请求都需要 Authorization Bearer 令牌。禁止直接公开到公网。

- [Swagger UI](http://127.0.0.1:8080/swagger-ui/) 随服务提供，使用本地静态资源。在 Authorize 中只输入令牌值。调试请求会操作当前实例的真实数据。请在测试集合中尝试上传、复核和删除。
- [OpenAPI 3.0.3](http://127.0.0.1:8080/openapi.json) 与发行包根目录的 `openapi.json` 内容相同。端口可按实际部署调整。

- POST /v1/collections 提交 `{"name":"docs"}`。
- POST /v1/index-jobs 使用二进制请求体，携带 X-Filename（ASCII 文件名）、X-Collection、X-Source-Key 和 Idempotency-Key，返回 jobId。
- GET /v1/jobs/{id} 查状态，POST 同一路径追加 /review、/retry 或 /cancel 执行操作。复核携带 Idempotency-Key 和 `{"decision":"APPROVE","actor":"operator","reportHash":"报告哈希"}`。拒绝时 decision 用 REJECT 并补 reason。
- POST /v1/search 提交 `{"collection":"docs","query":"pressure","limit":5}`。DELETE /v1/sources/{编码后的来源键} 携带 X-Collection 和 Idempotency-Key。

## Python 和 Go 客户端

两套客户端均覆盖以上 9 个接口，只依赖标准库。它们调用已启动的 HTTP 服务，客户端机器无需安装 JDK、PostgreSQL 或模型。使用可信服务地址，令牌从环境变量读取。示例查询已发布的 `docs` 集合。上传时用可打印的 ASCII 文件名和请求头，文件正文可含中文。

### Python 3.9 及以上

源码中的客户端位于 clients/，解压后的发行包保留 sdk/。将发行包中的 `sdk/python/jdocindex.py` 与调用脚本放在同一目录。HTTP 非成功响应抛出 `APIError`，可读取 `status` 和 `code`。

```python
import os
from jdocindex import Client

client = Client("http://127.0.0.1:8080", os.environ["DOCINDEX_HTTP_TOKEN"])
for hit in client.search("docs", "pressure"):
    print(hit["sourceKey"], hit["content"])
```

### Go 1.20 及以上

在宿主 Go 模块中使用本地替换，路径改成解压后的实际位置。当前示例无需从远程仓库下载模块。

```bash
go mod edit -require=github.com/linyshdhhcb/JDocIndex/clients/go@v0.0.0
go mod edit -replace=github.com/linyshdhhcb/JDocIndex/clients/go=./JDocIndex/sdk/go
```

```go
package main

import (
    "context"
    "fmt"
    "log"
    "os"

    sdk "github.com/linyshdhhcb/JDocIndex/clients/go"
)

func main() {
    client, err := sdk.New("http://127.0.0.1:8080", os.Getenv("DOCINDEX_HTTP_TOKEN"))
    if err != nil { log.Fatal(err) }
    hits, err := client.Search(context.Background(), "docs", "pressure", 5)
    if err != nil { log.Fatal(err) }
    for _, hit := range hits { fmt.Println(hit.SourceKey, hit.Content) }
}
```

Go 调用的第一个参数是 `context.Context`。通过 `errors.As` 可提取 `*sdk.APIError` 的 `Status` 和 `Code`。

| 操作 | Python | Go |
| --- | --- | --- |
| 健康检查 | `health` | `Health` |
| 建集合 | `create_collection` | `CreateCollection` |
| 提交原始文件字节 | `submit` | `Submit` |
| 查询进度 | `get_job` | `GetJob` |
| 复核 | `review` | `Review` |
| 取消 | `cancel` | `Cancel` |
| 重试 | `retry` | `Retry` |
| 检索 | `search` | `Search` |
| 删除来源 | `delete_source` | `DeleteSource` |

提交、复核、重试和删除时由调用者提供幂等键。每次新操作用新键，同一请求重放时复用原键。来源键传原始字符串，客户端在删除时编码路径。提交返回 `ACCEPTED` 时根据 `jobId` 查询进度。返回 `UNCHANGED` 时任务 ID 为空，无需轮询。进入 `REVIEW_REQUIRED` 后须先核对文档和质量报告，再决定是否通过，发布完成后才能检索。

## 验证独立下载的发行包

在同一源码版本完成依赖准备后，用可信渠道取得 ZIP、同名 .sha256 文件及独立确认的 SHA-256 摘要，在对应系统执行：

```sh
python scripts/release/check-platform.py windows-x64 --archive "$ZIP" --sha256 "$TRUSTED_DIGEST"
```

摘要不匹配时在解压之前退出。不可从待验证文件本身生成信任依据。该检查会执行包内代码，只用于可信来源的发行包。
