# 从源码构建 JDocIndex

[开发资料](README.md) · [贡献指南](../../CONTRIBUTING.md) · [发行包下载](../quickstart.md#java-25)

以下命令都在仓库根目录执行。修改 SDK 时先运行 `./mvnw -pl modules/docindex-task-sdk -am verify`。需要制作发行包时，选择 [Maven Wrapper](#构建独立发行包) 或[本机 Maven](#本机-maven-构建)。

## 开发环境

在仓库根目录打开终端，检查本地环境与开发配置。PowerShell 7、Python 3.11+ 和 Node.js 用于这些准备工具。Java 运行只需遵循蓝图中的运行环境要求。

```powershell
pwsh -NoProfile -File scripts/dev/doctor.ps1
python scripts/check/check-harness.py
```

选择 JDK 25 后，在仓库根目录运行 `pwsh -NoProfile -File scripts/dev/verify-p0a.ps1`，也可以传入 `-JdkHome` 指定安装路径。验收脚本运行 Maven `verify`，并记录实际工具链、构建日志、有效 POM 及依赖树。

启用 PostgreSQL 集成测试时，DOCINDEX_TEST_JDBC_URL 指向管理连接。测试账号需要 CREATEDB 权限，每个测试 JVM 创建随机数据库，测试计划正常结束时只删除本轮创建的库，避免不同 worker 消费彼此的调度任务。

## 构建独立发行包

在 JDK 25 和 Python 3.11+ 下运行，Windows 将 ./mvnw 换成 .\mvnw.cmd，并在 PowerShell 中用单引号括起每个 -D 参数及含逗号的 -P 参数。

```bash
./mvnw -B -ntp -Poffice,pdf-evidence -DskipTests package org.apache.maven.plugins:maven-dependency-plugin:3.11.0:list -DincludeScope=runtime -DoutputFile=target/runtime.list -DoutputAbsoluteArtifactFilename=true
python scripts/release/package-release.py
```

默认只生成保留原始依赖的完整版。完成 Maven 构建后，可运行下列命令，输出到 `.build/release/`。

```bash
python scripts/release/package-release.py --platform all
python scripts/release/check-platform.py windows-x64
```

第一条命令一次生成完整版和四个精简版，各附 `.sha256`。也可以将 `all` 换成表中的单个平台。第二条命令在目标系统上运行 CLI 和 SDK，验证解析结果与异常处理。跨系统检查可在末尾加 `--inspect-only`，只核对 ZIP、依赖、许可证、原生库及 Java 类的字节内容。

| 平台参数 | 适用环境 | 本地 ZIP 大小 |
| --- | --- | ---: |
| `windows-x64` | Windows x64 | 80.7 MB |
| `macos-arm64` | Apple Silicon，ARM64 JDK | 77.2 MB |
| `linux-x64` | glibc，x86-64 | 76.8 MB |
| `linux-arm64` | glibc，AArch64 | 73.3 MB |
| `universal` | 保留 Xberg 原始多平台 JAR | 311.2 MB |

表中是 0.1.0-SNAPSHOT 的本地构建参考值，不含 JDK 和 Linux ONNX Runtime。[正式版 0.1.1](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1) 提供 Windows x64 与 Linux x64 的标准包和 H2 包，大小分别约为 81.3 MB 和 85.9 MB。Linux 正式包包含 ONNX Runtime。制作可离线运行的 Linux 包时，在联网构建机执行 `python scripts/release/package-release.py --platform all --bundle-onnx`。脚本下载对应架构的 ONNX Runtime 1.24.2，校验 SHA-256，连同许可证一起打包。已生成的 Linux 包可按[运行手册](p4-release.md)补齐依赖。当前精简包不覆盖 Intel Mac 或 musl Linux。

解压后可用 `python check-host.py --report host.json` 做离线自检。Apple Silicon 需要 macOS 15+ 和原生 ARM64 JDK 25，Linux 需要 glibc 2.28+ 和 ONNX Runtime。国产服务器先核对实际架构，详见[运行手册](p4-release.md)。自检包含真实解析，无需数据库。

[Platform packages](../../.github/workflows/platform-packages.yml) 由维护者手动触发，默认构建 Windows x64、Linux x64 和 Linux ARM64，可选 macOS ARM64。在目标系统启动 CLI 和 SDK，通过后保存各自的 ZIP 和校验文件。Linux 任务带 `--bundle-onnx`，因此比表中稍大。精简版只裁剪 Xberg 的其他平台原生库，`platform.json` 记录原 JAR、派生 JAR 及保留原生库的哈希。使用时解压到新目录，不要覆盖旧版 lib。

解压 .build/release 下的 ZIP。脚本校验 [运行依赖锁](../../distribution/runtime.lock) 和 Spring 类，在包内生成 dependencies.tsv、许可证文本、运行 JAR、源码、SHA256SUMS 和操作手册。仅在审核过新增依赖的许可和哈希后使用 --update-lock。Linux x64 在干净的解压目录执行 `docker build -t jdocindex:local .`，可用 --build-arg BASE 指定已审核的 glibc JRE 25 镜像摘要。默认基础镜像标签可变。用 `docker run --rm --network none -v "$PWD/examples:/samples:ro" jdocindex:local process /samples/consumer/example.txt --out preview` 冒烟验证。正式运行要持久化 /var/lib/docindex，允许 UID 10001 写入，并为模型和数据库配置可达的内网地址。HTTP 默认监听回环地址。容器端口转发需要显式设置 `DOCINDEX_HTTP_BIND=0.0.0.0` 和随机的 `DOCINDEX_HTTP_TOKEN`，并限制宿主机发布地址为 `127.0.0.1`。

## 本机 Maven 构建

Wrapper 首次下载失败时，先运行 `mvn -version`，核对 Maven 3.9.6 和 Java 25。以下命令直接使用本机 Maven，不下载 Wrapper。PowerShell 与 Bash 都应为含逗号的 profile 参数加引号。

```bash
mvn -B -ntp "-Poffice,pdf-evidence" -DskipTests package org.apache.maven.plugins:maven-dependency-plugin:3.11.0:list "-DincludeScope=runtime" "-DoutputFile=target/runtime.list" "-DoutputAbsoluteArtifactFilename=true"
python scripts/release/package-release.py --platform windows-x64
```

Linux x64 改为 `--platform linux-x64 --bundle-onnx`。产物在 `.build/release/`。上述命令跳过测试，单独运行 `mvn -pl modules/docindex-task-sdk -am verify` 验证独立 SDK。缓存完整时在 `mvn` 后加 `-o`。如果提示离线缺少插件或依赖，先在联网环境用相同的 settings 和仓库标识完成一次在线构建。指定镜像用 `-s /path/to/settings.xml`，不要把凭据提交到仓库。Linux ONNX 下载不受 Maven 离线选项控制。
