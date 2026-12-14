# HTTP 监控验收

在仓库根目录使用 Python 3.11+、requests、Docker Compose 和可信的 Linux x64 H2 发行包及同名 .sha256 文件。先缓存 compose.yaml 中的四个镜像。

```sh
python integrations/observability/check.py .build/release/JDocIndex-0.1.0-SNAPSHOT-linux-x64-h2.zip
```

每次运行新建临时项目，随机凭据和本机回环端口。测试检查独立鉴权、Prometheus 抓取、Grafana 三个面板与数据源代理，以及 Jaeger 中的父子关系，退出时清理测试项目和卷。

部署时设置独立的 DOCINDEX_METRICS_TOKEN，使用 Bearer 请求 GET /metrics。默认关闭。DOCINDEX_OTLP_TRACES_URL 指向可信的 OTLP HTTP JSON /v1/traces 接收端。生产网络请配置 TLS 和访问控制。指标按操作和状态码组聚合，重启清零。追踪范围为 HTTP 请求，支持 traceparent，未覆盖异步任务内部阶段。导出超时或队列满时检查 jdocindex_spans_dropped_total。示例中的临时 H2、明文容器网络和 Jaeger 内存存储只适合本机测试。
