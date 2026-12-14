# 10 万份文本的写入与恢复

Windows 11 x64，JDK 25，H2 2.4.240 文件模式，WRITE_DELAY=0，单写线程，1 GiB JVM 堆。每份约 160 字符的英文操作记录包含不同的 source key，revision 为 1。JdbcRagIndex 使用 recursive(96) 和 characterNgrams(128)。每份调用真实 put，包括幂等校验、分块、本地向量计算和数据库事务。为独立核对最终分块数，计时也包含一次额外的分块。不包含文件解析、调度、人工复核或远程模型。

在仓库根目录，以 docindex-rag、docindex-rag-adapters 及 H2 驱动所在的 classpath 运行。脚本创建独立临时库，子 JVM 写完 5 万份后强制退出，第二个子 JVM 重开并从第一份幂等重放。结束时删除该临时库。至少预留 10 GiB 可用临时盘空间。

```powershell
javac -cp "$cp" -d .build/bench45 scripts/benchmark/DocumentIngestBenchmark.java
java -cp "$cp;.build/bench45" DocumentIngestBenchmark
```

| 2026-12-14 单次测量 | 结果 |
| --- | ---: |
| 首次开库 | 0.427 s |
| 写入前 50,000 份 | 62.441 s |
| 进程退出后重新开库和计数 | 19.578 s |
| 重放前 50,000 份，新增 0 份 | 1.997 s |
| 全部重放含后半段新增 | 82.388 s |
| 最终 | 100,000 份、299,990 块 |
| 两阶段堆内存池峰值之和 | 327 / 357 MiB |
| 完成时数据库文件 | 6,332,219,392 字节 |

开库和处理共 164.834 秒，不含启动 JVM 和关库清理。内存池峰值并非同时采样，也不等于 RSS。磁盘占用包含 H2 尚未回收空间。首次对照使用默认写入延迟，强制退出后仅恢复 49,776 份，重放补写 224 份；首次断言误设每份固定两块，已改为按实际切分独立统计。不能将上述进程重启测试视作断电验收。

通过 DOCINDEX_JDBC_URL 配置的 jdbc:h2:file: 任务库未显式配置 WRITE_DELAY 时使用 0。慢盘上事务延迟和数据库文件体积可能明显增加。显式指定非零值会重新引入进程故障时最近写入丢失的风险。SDK 调用方传入的 DataSource 由宿主负责配置。
