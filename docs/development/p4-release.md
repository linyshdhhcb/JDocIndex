# JDocIndex 0.1.0-SNAPSHOT 运行手册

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
javac --enable-preview --release 25 -encoding UTF-8 -cp "lib/*" -d classes examples/consumer/Stages.java
java --enable-preview --enable-native-access=ALL-UNNAMED -cp "classes:lib/*" Stages parse examples/consumer/example.txt work
java --enable-preview -cp "classes:lib/*" Stages clean examples/consumer/example.txt work
java --enable-preview -cp "classes:lib/*" Stages chunk examples/consumer/example.txt work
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
javac --enable-preview --release 25 -encoding UTF-8 -cp "lib/*" -d classes examples/consumer/Consumer.java
java --enable-preview --enable-native-access=ALL-UNNAMED -cp "classes;lib/*" Consumer examples/consumer/example.txt sdk-output
```

两条路径都不需要数据库、模型或网络。核对输出中的 document.md、parsed.json、chunks.jsonl 和 quality-report.json。输出目录建议每次新建。SDK 入口在 lib/docindex-app 普通 JAR，保留 lib 下原始文件，sdk/jdocindex-sources.jar 可以挂到 IDE。Source.open 返回的流由 SDK 在快照后关闭。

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


Linux CI 在临时 runner 中执行 scripts/linux-offline-check.py。联网准备阶段检查 tessdata_fast 4.1.0 文件哈希，离线运行时要求 all-minilm:22m 摘要为 1b226e2802dbb772b5fc32a58f103ca1804ef7501331012de126ab22f67475ef。镜像或模型缺失时应在准备阶段补齐并重新验收。

## 回环 HTTP 示例

设置随机的 DOCINDEX_HTTP_TOKEN（至少 16 字符），执行 `serve --port 8080 --worker`。省略 --worker 可独立运行受理端。默认绑定 127.0.0.1。容器内可显式设置 DOCINDEX_HTTP_BIND=0.0.0.0，并仅向宿主机 127.0.0.1 发布端口。GET /health 可匿名访问。其余请求使用 Authorization Bearer 令牌。禁止直接公开到公网。

- POST /v1/collections 提交 `{"name":"docs"}`。
- POST /v1/index-jobs 使用二进制请求体，携带 X-Filename（ASCII 文件名）、X-Collection、X-Source-Key 和 Idempotency-Key，返回 jobId。
- GET /v1/jobs/{id} 查状态，POST 同一路径追加 /review、/retry 或 /cancel 执行操作。复核携带 Idempotency-Key 和 `{"decision":"APPROVE","actor":"operator","reportHash":"报告哈希"}`。拒绝时 decision 用 REJECT 并补 reason。
- POST /v1/search 提交 `{"collection":"docs","query":"pressure","limit":5}`。DELETE /v1/sources/{编码后的来源键} 携带 X-Collection 和 Idempotency-Key。
