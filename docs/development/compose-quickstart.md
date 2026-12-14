# Docker Compose 本地启动

在 JDocIndex 仓库根目录运行。需要支持 BuildKit 和 `up --wait` 的 Docker Compose v2，目标环境为 Linux x86-64。Windows 使用 Docker Desktop 的 Linux 容器模式。无需预先构建 ZIP、安装 Java 或创建密码文件。若安装的是独立版 Compose v2，以下命令中的 `docker compose` 需换成 `docker-compose`。

```bash
docker compose -f compose.quickstart.yaml up -d --build --wait
```

访问 [GET /health](http://127.0.0.1:8080/health)，预期返回 `{"status":"UP"}`。此接口只表示 HTTP 进程存活。首次启动还会执行迁移、`doctor` 依赖检查、创建或核对 `docs` 集合，随后启动 API 与 worker。默认要求人工复核。

[启动配置](../../compose.quickstart.yaml)使用独立项目 `jdocindex-quickstart`。只有 HTTP 映射到宿主机回环地址。PostgreSQL 17 / pgvector 0.8.7 和 Ollama 在项目网络中通信，不占用宿主机数据库或模型端口。保持原有的 [开发数据库](../../compose.yaml) 与 [断网验收](../../distribution/compose.offline.yaml) 独立。

## 第一次使用

首次需要访问 Docker 镜像仓库、Ubuntu 软件源、Maven Central、PyPI、GitHub 原始文件和 Ollama 模型仓库。构建在容器内使用 Maven 3.9.6、JDK 25，核对运行依赖锁，校验 ONNX Runtime 和中英文 OCR 语言文件的 SHA-256，再运行原生解析样例。模型初始化容器下载 `all-minilm:22m` 后正常退出，后续启动优先使用缓存。这个小模型用于快速体验，不代表中文检索质量基准。

如 8080 已占用，PowerShell 中先执行 `$env:DOCINDEX_HTTP_PORT='18080'`，Bash 中执行 `export DOCINDEX_HTTP_PORT=18080`，随后重新运行启动命令，访问地址相应改为 18080。

### 用 PowerShell 提交示例文档

数据库密码与 API 令牌首次启动自动随机生成，分别保存在独立凭据卷和应用数据卷。以下命令将令牌读入变量。不要把令牌、请求头和原文贴到公开 Issue。

```powershell
$port = if ($env:DOCINDEX_HTTP_PORT) { $env:DOCINDEX_HTTP_PORT } else { '8080' }
$base = "http://127.0.0.1:$port"
$token = docker compose -f compose.quickstart.yaml exec -T app cat http-token
$auth = @{ Authorization = "Bearer $token" }
$headers = $auth.Clone()
$headers['X-Filename'] = 'example.txt'
$headers['X-Collection'] = 'docs'
$headers['X-Source-Key'] = 'quickstart/pump'
$headers['Idempotency-Key'] = 'quickstart-pump-v1'
$result = Invoke-RestMethod "$base/v1/index-jobs" -Method Post -Headers $headers -InFile ./examples/consumer/example.txt -ContentType 'application/octet-stream'
$jobUrl = "$base/v1/jobs/$($result.jobId)"
$job = Invoke-RestMethod $jobUrl -Headers $auth
$job.businessStatus
```

如果任务还在处理，重复最后两行。状态为 `REVIEW_REQUIRED` 时，先核对报告、正文和原始文件。

```powershell
$dir = "/var/lib/docindex/data/artifacts/$($job.artifactRef)"
docker compose -f compose.quickstart.yaml exec -T app cat "$dir/quality-report.json"
docker compose -f compose.quickstart.yaml exec -T app cat "$dir/document.md"
```

确认样例中的压力值为 `001.50 bar`，且质量报告允许批准后，执行以下命令。

```powershell
$review = $auth.Clone()
$review['Idempotency-Key'] = "approve-$($job.id)"
$body = @{ decision='APPROVE'; actor='local-reviewer'; reportHash=$job.qualityReportSha256 } | ConvertTo-Json
Invoke-RestMethod "$jobUrl/review" -Method Post -Headers $review -ContentType 'application/json' -Body $body
(Invoke-RestMethod $jobUrl -Headers $auth).businessStatus
```

等到状态为 `PUBLISHED`，查询已发布的文档。

```powershell
Invoke-RestMethod "$base/v1/search" -Method Post -Headers $auth -ContentType 'application/json' -Body '{"collection":"docs","query":"pump pressure","limit":5}'
```

### 停止、恢复和排查

```bash
docker compose -f compose.quickstart.yaml ps -a
docker compose -f compose.quickstart.yaml logs --tail 80 app db model-init ollama
docker compose -f compose.quickstart.yaml down
docker compose -f compose.quickstart.yaml up -d --wait
```

`down` 默认保留卷。不要加 `-v`，否则会删除数据库、凭据、模型和文档。备份和恢复时要同时保留数据库、凭据及应用数据。更新源码后重新执行带 `--build` 的启动命令。

| 现象 | 处理 |
| --- | --- |
| `docker version` 没有 Server 或出现 Access is denied | 在当前终端确认 Docker Desktop 已启动且当前账号可访问 Linux 引擎。 |
| 镜像或文件下载超时 | 按构建日志定位失败的仓库，检查 Docker Desktop 或构建器代理。修复后重跑启动命令。 |
| `model-init` 退出 | 退出码 0 表示模型已就绪。非零时检查 Ollama 日志、网络与磁盘空间。 |
| HTTP 401 | 从当前项目的 app 容器重新获取令牌，确认 Authorization 使用 Bearer。 |
| API 可访问但无法检索 | 核对 worker 日志和任务状态。只有已发布的版本能参与检索。 |

此配置用于单机开发体验。远程部署需要另行配置访问控制和传输加密。维护者可运行 `python scripts/quickstart/check-quickstart.py`，在随机项目和端口上验证启动、鉴权、发布、重建、检索，并清理该测试项目。
