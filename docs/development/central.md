# Maven Central 发布指南

应用接入请看 [Maven 与 Spring Boot](../../integrations/spring-boot-starter/README.md)。公开坐标使用 `io.github.linyshdhhcb`，源码构建使用 `dev.docindex` 和 `0.1.1`。GitHub 的 `maven-repo` 分支保留 `0.1.0-preview.2`，供仍在使用预览版的项目下载。以下步骤仅供维护者使用。

## 0.1.1 发布记录

- 2026-12-15 发布。[源码 60c1286](https://github.com/linyshdhhcb/JDocIndex/tree/60c1286420b984c72504a76689e696440f559536) 与 [GitHub 发行包](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1) 使用同一版本。[Central 部署](https://central.sonatype.com/publishing)编号为 `5e8e744c-e515-4f8d-85b2-9239fed5567c`。
- [公共仓库](https://repo.maven.apache.org/maven2/io/github/linyshdhhcb/)的 14 个模块均将 0.1.1 列为最新正式版。已下载 56 份文件及对应签名，逐字节核对发布包，并使用 0.1.0 的公开签名密钥独立验签。
- 以独立项目缓存运行 `check-maven.py central 0.1.1`，四个入口从 Central 解析了 13 对 POM 和 JAR，可选的 Ollama 模块另行下载核验。JDK 17、21 的 HTTP 客户端和轻量 Starter、JDK 25 的双模式 Starter 通过真实 HTTP 测试，Spring Boot 可执行 JAR 处理了文本和 PDF。
- 同步期间曾短暂出现 JAR 可下载、POM 返回 404 的情况。遇到这类问题，先核对 [SDK POM](https://repo.maven.apache.org/maven2/io/github/linyshdhhcb/jdocindex-sdk/0.1.1/jdocindex-sdk-0.1.1.pom)，再用 `mvn -U` 重新执行原构建目标，避免沿用缓存中的下载失败记录。

## 0.1.0 发布记录

- 发布源码为 [4691cb6](https://github.com/linyshdhhcb/JDocIndex/tree/4691cb649778fd0abf4a7ecc6df5b966bfdbedb2)。[Central 部署](https://central.sonatype.com/publishing)编号为 `22b31838-5c20-4083-a6d1-79eaa62ae897`。
- [签名公钥](https://keyserver.ubuntu.com/pks/lookup?op=get&search=0x27E839AD5EC8D5011B23DBFE0663B715FF5E1E09)指纹为 `27E839AD5EC8D5011B23DBFE0663B715FF5E1E09`。请在 2028-12-14 到期前安排续期或轮换。
- 14 个模块的 56 份文件及 56 份分离签名已从 Central 下载，与签名包逐字节一致。使用公钥独立验签全部通过。

## 先离线演练签名

准备 Git 工作区、JDK 25、Maven 3.9、Python 3.11+ 和 GnuPG（含 gpgconf）。在仓库根目录执行，首次构建需要下载依赖。每次选用新目录及未缓存的版本，防止 Maven 命中旧包。Linux 需准备 [ONNX Runtime](../../integrations/spring-boot-starter/README.md)。

```sh
python scripts/release/central.py 0.1.1-rc.1 .build/central-rc
python scripts/release/central-bundle.py .build/central-rc/repository --rehearse
```

[构建脚本](../../scripts/release/central.py)读取 Git 跟踪的生产源码与当前 POM，在独立目录构建 4 个入口以及它们依赖的项目模块。每个模块都包含独立 POM、主包、源码和 Javadoc。内部依赖必须指向同一发行版本。签名演练用独立临时密钥，逐文件验签并清理临时目录，不支持上传。

## 从外部工程验收

在 Bash 下运行以下命令。PowerShell 可以用 `([uri]::new((Resolve-Path .build/central-rc/repository).Path)).AbsoluteUri` 取得相同的文件 URI，作为第一个参数。

```sh
python scripts/release/check-maven.py "file://$PWD/.build/central-rc/repository" 0.1.1-rc.1
```

[验收脚本](../../scripts/release/check-maven.py)在临时项目里依次只声明一个公共依赖，检查纯 Java 入口无 Spring、远程入口无 Xberg，并启动打包后的 Spring Boot JAR 处理文本和 PDF。附加 `--server-cp` 和绝对路径形式的 H2 发行包类路径（如 `/path/to/release/lib/*`，保留引号），可以验证真实 HTTP 请求。可多次指定 `--client-java` 测试不同客户端 JDK。这些选项放在仓库 URI 前面。隔离仓库的 Maven 参数可放在版本号后的 `--` 后面。完整示例见[手动验收工作流](../../.github/workflows/contracts.yml)。

## 首次准备发布身份

1. 用项目所有者的 GitHub 账号登录 [Central Portal](https://central.sonatype.com/)，在 Namespaces 确认 `io.github.linyshdhhcb` 已验证且账号有发布权限。缺失时按 [Sonatype 命名空间指南](https://central.sonatype.org/register/namespace/)完成验证。
2. 按[官方 GPG 指南](https://central.sonatype.org/publish/requirements/gpg/)选择或创建长期签名密钥。备份私钥并妥善保管口令。发布公钥前确认名称和邮箱允许公开。使用 `gpg --list-secret-keys --keyid-format long` 确认完整指纹，向受支持的密钥服务器发布公钥并确认可检索。
3. 如果使用 API 上传，在 [User Tokens](https://central.sonatype.com/usertoken) 生成有截止日期的令牌，将生成的用户名和密码分别注入上传进程的 `CENTRAL_USERNAME` 和 `CENTRAL_PASSWORD`。仅本地签名不需要令牌。不要把令牌、私钥或口令放入 Git、命令行、日志或聊天。

## 提交验证与公开发布

从已审核的干净提交重新构建，使用未占用的正式版本。以下 Bash 示例假定已用上面的步骤生成并测试 `.build/central-release/repository`，且 `SIGNING_FINGERPRINT` 指向正式密钥。先核对[发布要求](https://central.sonatype.org/publish/requirements/)、许可证、源码、依赖清单和版本号。

```sh
python scripts/release/central-bundle.py .build/central-release/repository --fingerprint "$SIGNING_FINGERPRINT" --upload
```

去掉 `--upload` 只生成 `.build/central-release/central-bundle.zip`，可登录 [Central Portal](https://central.sonatype.com/publishing) 后选择 Publish Component [手动上传](https://central.sonatype.org/publish/publish-portal-upload/)，无需另设 API 令牌。带上该参数会按 [Central Portal API](https://central.sonatype.org/publish/publish-portal-api/) 的 `USER_MANAGED` 模式提交验证。记录返回的部署 ID，在 Portal 检查验证结果和全部坐标。只有维护者确认后才点击 Publish。验证未通过时先修正构建，勿覆盖已经公开的版本。

## 下载验收

待 Portal 显示 `PUBLISHED`，再从默认仓库验收四个入口。在 Bash 中可使用下列命令。版本号替换为本次发布版本。若用户或全局 Maven 配置包含镜像，验收时通过 `-s` 和 `-gs` 指定仅含 `<settings/>` 的文件。

```sh
cache=$(mktemp -d)
python scripts/release/check-maven.py central 0.1.1 -- -C -U "-Dmaven.repo.local=$cache"
```

检查 `$cache/io/github/linyshdhhcb` 下各版本目录中的 `_remote.repositories`。来自默认仓库的记录包含 `>central=`。对照签名包逐项核验 [Central 文件目录](https://repo.maven.apache.org/maven2/io/github/linyshdhhcb/) 中的 POM、主包、源码、Javadoc 和分离签名，覆盖可选依赖。确认实际可下载后再更新两个 README、示例 POM 和变更记录。
