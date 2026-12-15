# 快速入门

[文档首页](README.md) · [English](quickstart.en.md)

第一次使用，选一个目标就好。下面两种方式互相独立。

- **看一份文档能解析出什么** → [下载发行包](#java-25)，只需 JDK 25。
- **试一次从导入到检索的完整流程** → [运行 Docker 演示](#docker-compose)，脚本会在结束时清理环境。

需要保留数据时，请直接[部署独立服务](deployment.md)。要在应用里调用，请看 [Java 和 Spring Boot](../integrations/spring-boot-starter/README.md)。

## Java 25

先运行 `java -version` 确认使用 JDK 25。从下表下载 [0.1.1](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1) 对应的 ZIP 和校验文件。只处理文件时两个版本都能用，想继续在本机保存索引任务就选 H2。

| 平台 | 标准版 · PostgreSQL | 单机版 · H2 |
| --- | --- | --- |
| Windows x64 | [ZIP](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-windows-x64.zip) · [SHA-256](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-windows-x64.zip.sha256) | [ZIP](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-windows-x64-h2.zip) · [SHA-256](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-windows-x64-h2.zip.sha256) |
| Linux x64 · glibc 2.28+ | [ZIP](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-linux-x64.zip) · [SHA-256](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-linux-x64.zip.sha256) | [ZIP](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-linux-x64-h2.zip) · [SHA-256](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-linux-x64-h2.zip.sha256) |

用 PowerShell 的 `Get-FileHash` 或 Linux 的 `sha256sum` 计算 ZIP 的 SHA-256，与下载的校验文件比对。解压后进入包含 `bin` 的目录，运行对应平台的命令。

**Windows x64 · PowerShell**

```powershell
.\bin\docindex.cmd process examples/consumer/example.txt --out output
```

**Linux x64 · Bash**

```bash
./bin/docindex process examples/consumer/example.txt --out output
```

打开命令打印的 `output/document-…` 目录，先看 `document.md`。示例中的 `001.50 bar` 应保留前导零、小数位和单位。`chunks.jsonl` 每行是一个带出处的片段，`quality-report.json` 记录了需要复核的内容。

把输入路径换成自己的文件即可。路径含空格时请加双引号。想单独执行某个步骤，见[解析、清洗和分块](guide.md#只提取-markdown或单独清洗分块)。

### 用 Java 调用同一个示例

**Windows x64 · PowerShell**

```powershell
javac -encoding UTF-8 -cp "lib/*" examples/consumer/Consumer.java
java -cp "examples/consumer;lib/*" Consumer examples/consumer/example.txt output
```

**Linux x64 · glibc**

Linux x64 正式包已包含 ONNX Runtime。直接用 Java 调用 SDK 时，按下方示例设置库路径。命令行启动器会自动设置。

```bash
export LD_LIBRARY_PATH="$PWD/onnx${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
javac -encoding UTF-8 -cp "lib/*" examples/consumer/Consumer.java
java -cp "examples/consumer:lib/*" Consumer examples/consumer/example.txt output
```

## Docker Compose

准备 Linux x64 容器、支持 `--wait` 的 Docker Compose v2 和 Python 3.9+。无需在宿主机安装 JDK。首次运行会下载镜像、依赖和模型。如果已克隆项目，直接在仓库根目录执行最后一行。

```bash
git clone https://github.com/linyshdhhcb/JDocIndex.git
cd JDocIndex
python scripts/quickstart/demo.py
```

如果 Python 3 的命令名是 `python3`，请相应替换。脚本创建独立项目，随机分配回环端口，提交内置样例，检查质量报告并批准发布。正常结束时清理临时容器和卷，包括模型缓存。

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

`pump` 是样例的来源标识。脚本退出后不保留服务。希望继续查询或提交自己的文件，请按[常驻服务指南](deployment.md#docker-compose)启动。

### 复用本地镜像与模型

设置 DOCINDEX_APP_IMAGE 为本地已有的 Quickstart 应用镜像标签。确认 Compose 中 PostgreSQL 与 Ollama 镜像已在本机。运行 `python scripts/quickstart/demo.py --cached-models /path/to/ollama/models`。目录需含 all-minilm:22m 的锁定清单和 blobs。脚本只读挂载该目录，禁止构建、拉取镜像和模型下载。仅挂载可授权给该容器的模型目录。可用 `scripts/quickstart/check-quickstart.py` 替换上述脚本来验证重建容器后仍能检索。

## PostgreSQL + Ollama

从仓库根目录运行。需要完整平台包、JDK 25、PostgreSQL 17 和 pgvector、PostgreSQL 客户端工具及 Ollama。使用允许创建临时库并启用扩展的测试账号。通过环境传入 `PGUSER`、`PGPORT` 和 `PGPASSWORD`，请勿提交密码。

```powershell
ollama show all-minilm:22m
python scripts/quickstart/demo.py --local .\JDocIndex-0.1.1-windows-x64
```

若找不到模型，检查 Ollama 服务进程的 `OLLAMA_MODELS` 目录和 `DOCINDEX_DEMO_OLLAMA_PORT`。模型确实缺失时执行 `ollama pull all-minilm:22m`。预期命中与 Compose 示例相同。
