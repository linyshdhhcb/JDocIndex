# 五分钟索引 Demo

从仓库根目录运行，使用 Python 3.9+，无需安装第三方 Python 包。三种方式任选一种。计时包括启动、索引、查询和清理。首次拉取镜像、构建和下载模型可能超过五分钟。

## 使用 Docker Compose

准备好 Linux 容器引擎和支持 `--wait` 的 Compose v2 或更高版本。在线方式使用 x86-64，宿主机无需安装 Java 或 Maven。

```bash
python scripts/quickstart/demo.py
```

脚本依次检查 `docker compose` 和 `docker-compose`，创建独立的随机项目，绑定本机随机端口。结束时清理本次容器和卷，包括本次下载的模型。需要保留数据时，请使用[常驻服务](compose-quickstart.md)。

若已有与目标架构匹配的[内网部署包](offline-kit.md)，可改用下列命令。请先核对部署包来源和清单摘要。此方式导入镜像，不从外网拉取，退出后保留导入的镜像。

```bash
python scripts/quickstart/demo.py --offline .build/offline-amd64
```

## 使用本机服务和已解压的发行包

Windows x64 实测从解压到清理用时 11.61 秒。计时开始前已安装 JDK 25、准备好数据库和模型。每次新建空库，运行迁移，创建集合，启动只监听本机的 API 和 worker。无需先启动 JDocIndex。

- 安装与平台匹配的 [JDK 25 和发行包](p4-release.md)，确保 `JAVA_HOME` 或 `PATH` 指向该 JDK。
- 在本机运行 PostgreSQL 17，安装 pgvector。将 `createdb`、`psql`、`dropdb` 加入 `PATH`。用户需能新建数据库并在其中启用 `vector` 扩展。默认使用本机端口 `15432`、用户 `docindex` 和 `.local/postgres-password`，可用 `PGPORT`、`PGUSER`、`PGPASSWORD` 覆盖。
- 在本机启动 Ollama，提前执行 `ollama pull all-minilm:22m`。默认端口 `11434`，可用 `DOCINDEX_DEMO_OLLAMA_PORT` 覆盖。

将最后一个参数换成解压后包含 `platform.json` 和 `lib` 的目录。

```powershell
python scripts/quickstart/demo.py --local .\JDocIndex-0.1.0-SNAPSHOT-windows-x64
```

脚本退出时关闭临时服务，删除本次创建的 `jdi_demo_<随机标识>` 数据库和临时文件，保留原有数据库和 Ollama 服务。

## 如何判断成功

脚本先验证健康状态和匿名访问限制，然后提交内置的 `pump.txt`。后台任务进入 `REVIEW_REQUIRED` 后，脚本核对原文 SHA-256、质量报告哈希和 Markdown 正文。全部匹配才批准这份固定样例。此逻辑只用于演示，不处理用户文件，也不改变服务的复核策略。

发布后用 `pressure` 查询。终端应显示以下命中内容、总耗时，并以退出码 0 结束。

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

如果还需验证容器重建后仍能检索，可运行 `python scripts/quickstart/check-quickstart.py` 或加上 `--offline <部署包目录>`。
