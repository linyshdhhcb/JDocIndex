# JDocIndex 内网部署包

目标机需要 Python 3.9+、可用的 Docker Linux 引擎和 Compose v2（支持 `--wait`）。仅联网准备机需要 Buildx。目标机无需 JDK、Maven、pip、模型仓库或镜像仓库。请预留镜像归档、导入后镜像和数据卷的磁盘空间。此包用于单机运行服务，不含 Docker 安装程序、历史索引或用户文档。

## 1. 联网准备

在源码仓库根目录运行。Windows 可使用 Docker Desktop，Linux 服务器按目标 Docker 引擎架构选择平台。输出目录必须尚不存在。

```bash
python scripts/quickstart/prepare-offline.py --platform linux/amd64 --out .build/offline-amd64
```

ARM64 的 Linux 服务器或 Apple Silicon 上的 ARM64 Linux 容器改用 `--platform linux/arm64 --out .build/offline-arm64`。省略平台参数时使用当前 Docker 引擎架构。跨架构构建需要 Buildx 已配置对应仿真或原生构建节点。镜像适用于相应架构的 Linux 容器，macOS 原生 SDK 使用单独的 macOS 发行包。

默认启动临时 Ollama 下载 `all-minilm:22m`。可追加 `--models /path/to/models` 复用已有模型目录（包含 manifests 和 blobs）。只复制指定清单引用的 4 个文件并核验哈希。模型摘要不匹配时停止，不能在断网端自动替换。

| 文件 | 用途 |
| --- | --- |
| images.tar | 三个镜像。应用含 JDK 25、JDocIndex、Xberg、ONNX Runtime 和中英文 OCR 数据。其余镜像含 PostgreSQL 17 / pgvector 0.8.7、Ollama 0.5.7 和指定向量模型。 |
| compose.json | 固定镜像标签，禁用拉取和构建。仅向宿主机回环地址发布 HTTP 服务。 |
| manifest.json | 目标平台、文件 SHA-256、镜像层摘要和模型摘要。 |
| install.py 和 README.md | 仅使用 Python 标准库的安装程序和本手册。 |

将**整个输出目录**传入内网。通过独立可信渠道保存准备命令最后输出的 manifest.json 摘要。请勿转移源仓库的密码文件、真实数据目录或 Ollama 私钥。

没有目标架构的准备机时，可在仓库 Actions 中手动运行 **Offline kit**，勾选 `save_kit`。两个 Linux 任务分别准备和导入本架构镜像，完成业务验收后才上传对应整包，保存一天。下载后先解压，清单摘要在对应准备步骤的日志中。大型镜像归档会占用 Actions 存储。

## 2. 断网校验与启动

先在目标机进入传入目录，用 `sha256sum manifest.json` 或 PowerShell 的 `Get-FileHash manifest.json` 核对可信摘要。再用可信清单中 install.py 的摘要核对脚本，确认后执行。仅检查文件可加 `--verify-only`，此模式无需 Docker。

```bash
python install.py
```

Linux / macOS 按环境改用 `python3`。安装程序会校验文件、目标架构和配置，导入镜像、核对镜像层，使用 `--no-build --pull never` 启动独立项目。应用启动前执行迁移、依赖诊断与集合初始化。首次启动在目标机生成数据库密码与 API 令牌。健康检查为 `http://127.0.0.1:8080/health`，端口冲突时设置 `DOCINDEX_HTTP_PORT` 后再运行。内网断开外网时依然需要容器间局域网络，应用服务必须能访问数据库和 Ollama。

## 3. 运维

```bash
docker compose -p jdocindex-offline -f compose.json ps
docker compose -p jdocindex-offline -f compose.json logs --tail 80 app
docker compose -p jdocindex-offline -f compose.json exec -T app cat http-token
docker compose -p jdocindex-offline -f compose.json down
docker compose -p jdocindex-offline -f compose.json up -d --wait --no-build --pull never
```

第三条命令会显示令牌，只在私密终端执行。默认集合为 `docs`，保留人工复核。不要使用 `down -v`，它会删除数据和凭据。升级前同时备份数据库、凭据和文档卷。架构不匹配、文件损坏或模型缺失时，请重新准备对应版本的整包。

## 验收记录

2026-12-14 在 Docker Desktop Linux amd64、Compose 2.32.4、Buildx 0.20.1 上复用本地 all-minilm:22m。校验归档后删除本次构建的三个标签，运行 install.py 重新导入并校验层。内部网络下应用、PostgreSQL、Ollama 均健康。通过 HTTP 提交内置样例，校验原文、报告摘要并批准。保留卷重建全部容器后，pressure 检索返回原值 001.50 bar。未验证隔离物理网络或 ARM64。

可在一次性环境用 `python scripts/quickstart/check-quickstart.py --offline <包目录>` 重跑。该命令使用随机 Compose 项目并删除自己的数据卷。首次导入验收应使用没有该批标签的引擎，避免覆盖既有标签。
