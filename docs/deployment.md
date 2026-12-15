# 把 JDocIndex 部署成独立服务

[文档首页](README.md) · [English](deployment.en.md) · [HTTP 接口](../apps/docindex-server/src/main/resources/http/openapi.json)

应用通过 HTTP 提交文档和查询，后台 worker 负责解析和建索引。你可以把两者放在一个进程里，也可以单独运行 worker。

| 你的环境 | 选择 | 需要准备 |
| --- | --- | --- |
| H2 迁移失败 | 使用 `AUTO_SERVER=TRUE` 时检查本机主机名能否解析。断网容器可显式设置 `--hostname docs-test --add-host docs-test:127.0.0.1`。 |
| 一台电脑，想先接通自己的应用 | [单机版](#h2) | JDK 25 和 H2 发行包 |
| 希望同时启动数据库和模型 | [Docker Compose](#docker-compose) | 仓库源码、Linux x64 容器、Compose v2 |
| 已有数据库，或需要多个服务实例 | [PostgreSQL](#postgresql) | 标准包、PostgreSQL 17、pgvector、共享产物目录 |
| 目标机器不能联网 | [离线部署](development/offline-kit.md) | 先在联网机器上准备镜像和模型 |

只想提取文本和分块？[直接运行 process](quickstart.md#java-25) 即可，不需要启动服务。

## H2

下面在本机启动一个带 worker 的 HTTP 服务，再用随包提供的 Python 客户端完成一次提交、复核和检索。示例使用本地字符特征做匹配，无需 Ollama，适合验证流程。评估语义检索时请另选[嵌入模型](rag.md)。

### 1. 启动服务

从 [0.1.1 发行页](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1) 下载对应平台的 `-h2.zip`，校验后解压到可写的独立目录。进入包含 `bin` 的目录，确认 `java -version` 显示 25，且本机主机名可解析。建议使用全新的目录，避免读到已有数据。

准备两个不同的随机值，分别用作数据库密码和 HTTP 令牌。令牌可用 32 位随机十六进制字符串。妥善保存密码，重启时仍要使用。选下面一组命令逐行执行，若有报错先停止排查。

**Windows x64 · PowerShell 7.1+**

```powershell
$env:DOCINDEX_JDBC_USER = "docindex"
$env:DOCINDEX_JDBC_PASSWORD = Read-Host "H2 password" -MaskInput
$env:DOCINDEX_HTTP_TOKEN = Read-Host "HTTP token" -MaskInput
$env:DOCINDEX_JDBC_URL = "jdbc:h2:file:$PWD/store/tasks;AUTO_SERVER=TRUE"
$env:DOCINDEX_DATA_DIR = "$PWD/data"
$env:DOCINDEX_EMBEDDING_PROVIDER = "local"
.\bin\docindex.cmd migrate
.\bin\docindex.cmd collection create docs
.\bin\docindex.cmd serve --port 18081 --worker
```

**Linux x64 · Bash**

```bash
export DOCINDEX_JDBC_USER=docindex
read -rsp 'H2 password: ' DOCINDEX_JDBC_PASSWORD && echo
read -rsp 'HTTP token: ' DOCINDEX_HTTP_TOKEN && echo
export DOCINDEX_JDBC_PASSWORD DOCINDEX_HTTP_TOKEN
export DOCINDEX_JDBC_URL="jdbc:h2:file:$PWD/store/tasks;AUTO_SERVER=TRUE"
export DOCINDEX_DATA_DIR="$PWD/data"
export DOCINDEX_EMBEDDING_PROVIDER=local
./bin/docindex migrate
./bin/docindex collection create docs
./bin/docindex serve --port 18081 --worker
```

服务仅监听本机。保留这个终端，在浏览器打开 [健康检查](http://127.0.0.1:18081/health)。`{"status":"UP"}` 表示 HTTP 进程已启动，下一步才会验证索引能否正常发布。

### 2. 提交一份文档

在同一解压目录新建 `try_index.py`，复制下方代码。在另一个终端运行 `python try_index.py`（Python 3.9+，也可用 `python3`），输入刚才的 HTTP 令牌。脚本从本机读取待审产物，适用于这个单机示例。

```python
from getpass import getpass
from pathlib import Path
from time import sleep
from sdk.python.jdocindex import Client

api = Client("http://127.0.0.1:18081", getpass("HTTP token: "))
print(api.health())
sample = Path("examples/consumer/example.txt")
result = api.submit("docs", "pump", sample.name, sample.read_bytes(), "pump-v1")
job_id = result["jobId"]

def wait_for(status):
    for _ in range(120):
        job = api.get_job(job_id)
        if job["businessStatus"] == status:
            return job
        sleep(1)
    raise TimeoutError((job_id, job["businessStatus"]))

if job_id:
    job = api.get_job(job_id)
    if job["businessStatus"] != "PUBLISHED":
        job = wait_for("REVIEW_REQUIRED")
        folder = Path("data/artifacts") / job["artifactRef"]
        for name in ("document.md", "quality-report.json"):
            print((folder / name).read_text(encoding="utf-8"))
        if input("Publish this sample? [y/N] ").strip().lower() != "y":
            raise SystemExit("Review pending")
        api.review(job_id, "APPROVE", job["qualityReportSha256"], "demo", "approve-pump-v1")
        wait_for("PUBLISHED")

for hit in api.search("docs", "pump pressure"):
    print(hit["content"])
```

对照 `examples/consumer/example.txt` 检查正文和质量报告。确认压力值是 `001.50 bar`，且报告允许发布，再输入 `y`。看到包含该数值的命中片段就说明检索成功。输入其他内容会保留待审任务。

`pump` 标识这份文档，`pump-v1` 标识本次提交。网络重试沿用同一个请求键。更新文档时保留 `pump`，更换提交和复核的请求键。新版本发布前，查询仍返回上一个已发布版本。

### 3. 停止和重启

用 Ctrl+C 停止。重启时回到同一目录，重新设置环境变量，保持数据库密码和目录不变，只执行 `serve --port 18081 --worker` 那一行。`store/` 存放任务库，`data/` 存放文档和产物，停机后一起备份。升级前请先阅读[迁移说明](jdbc-jobs.md)。

## Docker Compose

如果 `docker compose version` 不可用，但 `docker-compose version` 显示 v2，请将以下命令中的 `docker compose` 换成 `docker-compose`。

在仓库根目录运行。首次启动需要联网构建镜像和下载模型。Compose 会创建 `docs` 集合，同时启动 PostgreSQL、Ollama 和带 worker 的服务。

```bash
docker compose -f compose.quickstart.yaml up -d --build --wait
curl http://127.0.0.1:8080/health
```

这里使用 **8080** 端口和自动生成的令牌。请按[容器内取令牌、复核与查询](development/compose-quickstart.md)操作。停止时执行 `docker compose -f compose.quickstart.yaml down`，保留数据卷。不要加 `-v`。

## PostgreSQL

选用标准包，按[数据库和模型配置](development/p4-release.md)准备连接，先执行 `migrate`，再创建集合并启动服务。多实例共用同一个数据库和产物目录，保持命名空间、模型和解析配置一致。不要通过网络文件系统共享 H2 文件。

对外提供服务前，请配置 TLS 和[访问控制](shared-authorization.md)、[并发限制与错误处理](operations.md)及[监控](../integrations/observability/README.md)。不要把示例中的管理员令牌交给最终用户。

## 常见问题

| 现象 | 先检查什么 |
| --- | --- |
| H2 迁移失败 | 使用 `AUTO_SERVER=TRUE` 时检查本机主机名能否解析。断网容器可显式设置 `--hostname docs-test --add-host docs-test:127.0.0.1`。 |
| 服务无法绑定端口 | 换一个未占用的端口，同时更新客户端地址。 |
| HTTP 401 或 403 | 核对令牌、集合及操作权限，数据库密码不能用作令牌。 |
| 任务一直是 `ACCEPTED` | 检查是否启动了 worker，及其数据库、产物目录是否与 API 一致。 |
| 搜不到刚提交的文档 | 看 `businessStatus`。`REVIEW_REQUIRED` 需要先复核，`PUBLISHED` 后才可检索。 |
| 复核脚本超时 | 用返回的任务 ID 查询 `GET /v1/jobs/{id}`，检查失败原因和[错误处理说明](operations.md)。 |

[Java 和 Spring Boot 客户端](../integrations/spring-boot-starter/README.md) · [Python](../clients/python/jdocindex.py) · [Go](../clients/go/client.go) · [OpenAPI](../apps/docindex-server/src/main/resources/http/openapi.json)
