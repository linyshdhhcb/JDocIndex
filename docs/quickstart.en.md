# Quickstart

[Documentation](README.en.md) · [中文](quickstart.md)

Choose either example. They are independent.

- **Inspect a document** → [Download an archive](#java-25). All you need is JDK 25.
- **Try ingestion, review and search** → [Run the Docker demo](#docker-compose). The script cleans up after itself.

To keep your data, [deploy a service](deployment.en.md). To call JDocIndex from an application, see [Java and Spring Boot](../integrations/spring-boot-starter/README.md).

## Java 25

Check `java -version` for JDK 25. Download the ZIP and checksum for your platform from [release 0.1.1](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1). Either archive processes files locally. Choose H2 if you also want to persist jobs on this machine.

| Platform | Standard · PostgreSQL | Standalone · H2 |
| --- | --- | --- |
| Windows x64 | [ZIP](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-windows-x64.zip) · [SHA-256](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-windows-x64.zip.sha256) | [ZIP](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-windows-x64-h2.zip) · [SHA-256](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-windows-x64-h2.zip.sha256) |
| Linux x64 · glibc 2.28+ | [ZIP](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-linux-x64.zip) · [SHA-256](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-linux-x64.zip.sha256) | [ZIP](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-linux-x64-h2.zip) · [SHA-256](https://github.com/linyshdhhcb/JDocIndex/releases/download/v0.1.1/JDocIndex-0.1.1-linux-x64-h2.zip.sha256) |

Compare the SHA-256 of the ZIP with the checksum file using `Get-FileHash` in PowerShell or `sha256sum` on Linux. Extract the archive, open the directory containing `bin` and run the command for your platform.

**Windows x64 · PowerShell**

```powershell
.\bin\docindex.cmd process examples/consumer/example.txt --out output
```

**Linux x64 · Bash**

```bash
./bin/docindex process examples/consumer/example.txt --out output
```

Open the printed `output/document-…` directory. In `document.md`, look for `001.50 bar` with its leading zeros, precision and unit intact. Each line in `chunks.jsonl` is a passage with its source. Check `quality-report.json` before publishing.

Replace the sample path with your own file. Quote paths containing spaces. To run individual stages, see the [Java example](../examples/consumer/Stages.java).

### Run the same example from Java

**Windows x64 · PowerShell**

```powershell
javac -encoding UTF-8 -cp "lib/*" examples/consumer/Consumer.java
java -cp "examples/consumer;lib/*" Consumer examples/consumer/example.txt output
```

**Linux x64 · glibc**

The Linux x64 release bundles ONNX Runtime. Set the library path as shown below when running Java directly. The CLI launcher sets it automatically.

```bash
export LD_LIBRARY_PATH="$PWD/onnx${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
javac -encoding UTF-8 -cp "lib/*" examples/consumer/Consumer.java
java -cp "examples/consumer:lib/*" Consumer examples/consumer/example.txt output
```

## Docker Compose

Use Linux x64 containers, Docker Compose v2 with `--wait` and Python 3.9+. The first run downloads images, dependencies and a model. No host JDK is required. If you already have a checkout, run just the last line from its root.

```bash
git clone https://github.com/linyshdhhcb/JDocIndex.git
cd JDocIndex
python scripts/quickstart/demo.py
```

Use `python3` if required by your system. The demo uses an isolated project and a random loopback port. It checks the sample and approves publication. Cleanup removes the temporary containers and volumes, including the model cache.

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

`pump` is the source key. The service exits after the demo. To keep searching or submit your own documents, [start a persistent stack](deployment.en.md#docker-compose).

### Reuse local images and models

Set `DOCINDEX_APP_IMAGE` to the cached quickstart image. Make sure PostgreSQL and Ollama images are available locally. Run `python scripts/quickstart/demo.py --cached-models /path/to/ollama/models` with a directory containing the pinned `all-minilm:22m` manifest and blobs. Only share a model directory permitted for read-only container access. This skips image builds, pulls and model downloads. Use `scripts/quickstart/check-quickstart.py` instead to test retrieval after recreating containers.

## PostgreSQL + Ollama

From the source root, use the full platform package, JDK 25, PostgreSQL 17 with pgvector, PostgreSQL client tools and Ollama. Set `PGUSER`, `PGPORT` and `PGPASSWORD` for a test account that can create a temporary database and enable the extension.

```powershell
ollama show all-minilm:22m
python scripts/quickstart/demo.py --local .\JDocIndex-0.1.1-windows-x64
```

If the catalog is empty, check the server's `OLLAMA_MODELS` directory and the demo's `DOCINDEX_DEMO_OLLAMA_PORT`. Run `ollama pull all-minilm:22m` only if missing. Expect the same search hit as above. See [local setup](development/demo.md) for defaults.
