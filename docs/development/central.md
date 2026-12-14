# Maven Central 发布指南

用户接入请看 [Maven 与 Spring Boot](../../integrations/spring-boot-starter/README.md)。GitHub 的 `maven-repo` 分支已经提供 `0.1.0-preview.2`。该分支只保存 Maven 文件和校验值，未使用正式签名。源码构建仍用 `dev.docindex` 和 `0.1.0-SNAPSHOT`。以下步骤仅供维护者使用。

## 先离线演练签名

准备 Git 工作区、JDK 25、Maven 3.9、Python 3.11+ 和 GnuPG（含 gpgconf）。在仓库根目录执行，首次构建需要下载依赖。每次选用新目录及未缓存的版本，防止 Maven 命中旧包。Linux 需准备 [ONNX Runtime](../../integrations/spring-boot-starter/README.md)。

```sh
python scripts/release/central.py 0.1.0-rc.1 .build/central-rc
python scripts/release/central-bundle.py .build/central-rc/repository --rehearse
```

[构建脚本](../../scripts/release/central.py)读取 Git 跟踪的生产源码与当前 POM，在独立目录构建 4 个入口以及它们依赖的项目模块。每个模块都包含独立 POM、主包、源码和 Javadoc。内部依赖必须指向同一发行版本。签名演练用独立临时密钥，逐文件验签并清理临时目录，不支持上传。

## 从外部工程验收

在 Bash 下运行以下命令。PowerShell 可以用 `([uri]::new((Resolve-Path .build/central-rc/repository).Path)).AbsoluteUri` 取得相同的文件 URI，作为第一个参数。

```sh
python scripts/release/check-maven.py "file://$PWD/.build/central-rc/repository" 0.1.0-rc.1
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

去掉 `--upload` 只生成 `.build/central-release/central-bundle.zip`。带上该参数会按 [Central Portal API](https://central.sonatype.org/publish/publish-portal-api/) 的 `USER_MANAGED` 模式提交验证。记录返回的部署 ID，在 Portal 检查验证结果和全部坐标。只有维护者确认后才点击 Publish。验证未通过时先修正构建，勿覆盖已经公开的版本。

发布后使用空缓存、移除预览仓库的外部项目重新解析四个入口。确认 Maven Central 可下载后再更新两个 README、示例 POM、验收脚本的仓库选择和变更记录。保留已经公开的 GitHub 预览路径，避免破坏旧构建。
