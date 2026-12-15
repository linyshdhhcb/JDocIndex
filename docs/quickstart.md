# 快速入门 · Quickstart

[中文首页](../README.md) · [English home](../README.en.md) · [Architecture](architecture.md)

| 目标 · Goal | 选择 · Route |
| --- | --- |
| 在已有应用中接入 · Add to an application | [Maven & Spring Boot](../integrations/spring-boot-starter/README.md) |
| 完成一次检索 · Search a sample | [Docker Compose](#docker-compose) |
| 只提取文本和分块 · Process files locally | [Java 25](#java-25) |
| 复用已有服务 · Reuse local services | [PostgreSQL + Ollama](#postgresql--ollama) |

## Docker Compose

脚本自动识别 `docker compose` 或 `docker-compose`。如果只有后者，请将本页手动命令中的 `docker compose` 替换为 `docker-compose`。

The demo detects both Compose command names. If only `docker-compose` is installed, use it in place of `docker compose` in the manual commands below.

准备 x86-64 Linux 容器环境、支持 `--wait` 的 Docker Compose v2 和 Python 3.9+。首次构建需要联网下载镜像、依赖和模型。宿主机无需安装 Java。

Use Linux containers on x86-64, Docker Compose v2 with `--wait` and Python 3.9+. The first run downloads images, dependencies and a model. No host JDK is required.

```bash
git clone https://github.com/linyshdhhcb/JDocIndex.git
cd JDocIndex
python scripts/quickstart/demo.py
```

如果 Python 3 的命令名是 `python3`，请相应替换。脚本创建独立项目，随机分配回环端口，提交内置样例，检查质量报告并批准发布。正常结束时清理临时容器和卷，包括模型缓存。

Use `python3` if required by your system. The demo uses an isolated project and a random loopback port. It checks the sample and approves publication. Cleanup removes the temporary containers and volumes, including the model cache.

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

`pump` 是来源标识。要保留自己的文档，请在仓库根目录单独启动常驻服务。
The source key is `pump`. For persistent storage, start a separate service from the repository root.

```bash
docker compose -f compose.quickstart.yaml up -d --build --wait
curl http://127.0.0.1:8080/health
```

健康检查应返回 `{"status":"UP"}`。按[常驻服务指南](development/compose-quickstart.md)获取令牌，使用 [OpenAPI](../apps/docindex-server/src/main/resources/http/openapi.json) 提交文档。停止时执行以下命令，保留数据卷。

Expect `{"status":"UP"}`. Follow the [service guide](development/compose-quickstart.md) for the token and use the API to submit documents. Stop without removing the volumes.

```bash
docker compose -f compose.quickstart.yaml down
```

## Java 25

[正式版 0.1.0](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.0) 需要 JDK 25。只提取正文和分块时任选一种包即可。需要保存索引任务时，已有 PostgreSQL 和 pgvector 的项目请选择标准版，单机使用可选 H2。解压后进入包含 `lib` 和 `examples` 的目录。也可以[从源码构建](guide.md#构建独立发行包)。

Use JDK 25 with [release 0.1.0](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.0). Either archive can process documents without a database or model service. For persistent jobs, choose the standard archive for PostgreSQL with pgvector or the H2 archive for a standalone installation. Open the extracted directory containing `lib` and `examples`, or [build from source](guide.md#构建独立发行包).

| 平台 · Platform | 标准版 · PostgreSQL | 单机版 · H2 |
| --- | --- | --- |
| Windows x64 | [ZIP](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.0/JDocIndex-0.1.0-windows-x64.zip) · [SHA-256](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.0/JDocIndex-0.1.0-windows-x64.zip.sha256) | [ZIP](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.0/JDocIndex-0.1.0-windows-x64-h2.zip) · [SHA-256](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.0/JDocIndex-0.1.0-windows-x64-h2.zip.sha256) |
| Linux x64 · glibc 2.28+ | [ZIP](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.0/JDocIndex-0.1.0-linux-x64.zip) · [SHA-256](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.0/JDocIndex-0.1.0-linux-x64.zip.sha256) | [ZIP](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.0/JDocIndex-0.1.0-linux-x64-h2.zip) · [SHA-256](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.0/JDocIndex-0.1.0-linux-x64-h2.zip.sha256) |

解压前请核对同名校验文件。H2 在 `AUTO_SERVER=TRUE` 下需要能够解析本机主机名，离线容器也要配置本地主机名映射。

Verify the matching checksum before extracting. H2 with `AUTO_SERVER=TRUE` requires a resolvable local hostname, including in offline containers.

**Windows x64 · PowerShell**

```powershell
javac -encoding UTF-8 -cp "lib/*" examples/consumer/Consumer.java
java -cp "examples/consumer;lib/*" Consumer examples/consumer/example.txt output
```

**Linux x64 · glibc**

Linux x64 正式包已包含 ONNX Runtime。直接用 Java 调用 SDK 时，按下方示例设置库路径。命令行启动器会自动设置。

The Linux x64 release bundles ONNX Runtime. Set the library path as shown below when running Java directly. The CLI launcher sets it automatically.

```bash
export LD_LIBRARY_PATH="$PWD/onnx${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
javac -encoding UTF-8 -cp "lib/*" examples/consumer/Consumer.java
java -cp "examples/consumer:lib/*" Consumer examples/consumer/example.txt output
```

打开程序打印的目录。`document.md` 包含原文，`chunks.jsonl` 每行一个分块。将 `examples/consumer/example.txt` 换成本地文档即可处理自己的文件。

Open the printed directory. Look for `001.50 bar` in `document.md` and one JSON object per line in `chunks.jsonl`. Replace the input path to process your own file.

## PostgreSQL + Ollama

从仓库根目录运行。需要完整平台包、JDK 25、PostgreSQL 17 和 pgvector、PostgreSQL 客户端工具及 Ollama。使用允许创建临时库并启用扩展的测试账号。通过环境传入 `PGUSER`、`PGPORT` 和 `PGPASSWORD`，请勿提交密码。

From the source root, use the full platform package, JDK 25, PostgreSQL 17 with pgvector, PostgreSQL client tools and Ollama. Set `PGUSER`, `PGPORT` and `PGPASSWORD` for a test account that can create a temporary database and enable the extension.

```powershell
ollama show all-minilm:22m
python scripts/quickstart/demo.py --local .\JDocIndex-0.1.0-windows-x64
```

若找不到模型，检查 Ollama 服务进程的 `OLLAMA_MODELS` 目录和 `DOCINDEX_DEMO_OLLAMA_PORT`。模型确实缺失时执行 `ollama pull all-minilm:22m`。预期命中与 Compose 示例相同。

If the catalog is empty, check the server's `OLLAMA_MODELS` directory and the demo's `DOCINDEX_DEMO_OLLAMA_PORT`. Run `ollama pull all-minilm:22m` only if missing. Expect the same search hit as above. See [local setup](development/demo.md) for defaults.

## 复用本地镜像与模型

设置 DOCINDEX_APP_IMAGE 为本地已有的 Quickstart 应用镜像标签。确认 Compose 中 PostgreSQL 与 Ollama 镜像已在本机。运行 `python scripts/quickstart/demo.py --cached-models /path/to/ollama/models`。目录需含 all-minilm:22m 的锁定清单和 blobs。脚本只读挂载该目录，禁止构建、拉取镜像和模型下载。仅挂载可授权给该容器的模型目录。可用 `scripts/quickstart/check-quickstart.py` 替换上述脚本来验证重建容器后仍能检索。
