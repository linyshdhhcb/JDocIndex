# Run JDocIndex as a service

[Documentation](README.en.md) · [中文](deployment.md) · [HTTP API](../apps/docindex-server/src/main/resources/http/openapi.json)

Applications submit documents and search over HTTP. A worker parses and indexes them in the background. You can run the API and worker in the same process or start workers separately.

| Where are you deploying? | Start here | Requirements |
| --- | --- | --- |
| H2 migration fails | Check hostname resolution for `AUTO_SERVER=TRUE`. In isolated containers try `--hostname docs-test --add-host docs-test:127.0.0.1`. |
| One machine | [H2](#h2) | JDK 25 and the H2 archive |
| A local stack including a database and model | [Docker Compose](#docker-compose) | Source checkout, Linux x64 containers, Compose v2 |
| Multiple instances or an existing database | [PostgreSQL](#postgresql) | Standard archive, PostgreSQL 17, pgvector and shared artifact storage |
| An isolated network | [Offline installation](development/offline-kit.md) | Prepare images and models on a connected machine first |

Only need text and chunks? [Run process](quickstart.en.md#java-25) without starting a server.

## H2

Start the API and worker, then use the bundled Python client to submit, review and search a document. This example uses local character features for lexical matching. It runs without Ollama. For semantic retrieval, choose an [embedding model](rag.md).

### 1. Start the service

Download the `-h2.zip` for your platform from [release 0.1.1](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1), verify its checksum and extract it into a fresh, writable directory. Open the directory containing `bin`. Check that `java -version` reports 25 and the machine can resolve its own hostname.

Generate two different random secrets for the database password and HTTP token. A 32-character random hex string works for the token. Keep the password for restarts. Pick one shell below and run each line in order. Stop if any command fails.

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

The service listens on loopback. Leave this terminal open and visit [the health endpoint](http://127.0.0.1:18081/health). `{"status":"UP"}` checks the HTTP process. The next step tests publication and search.

### 2. Submit a document

Save this example as `try_index.py` in the extracted directory. In a second terminal there, run `python try_index.py` with Python 3.9+ (or use `python3`). Enter the same HTTP token. This example reads the review files on the server machine.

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

Compare the text and quality report with `examples/consumer/example.txt`. If the pressure is `001.50 bar` and the report permits publication, type `y`. A search hit containing that value confirms success. Any other answer leaves the job pending review.

`pump` identifies the document and `pump-v1` identifies this submission. Reuse the same request key for network retries. When updating the document, keep `pump` and change both the submission and review keys. Until publication, searches still return the previous version.

### 3. Stop and restart

Press Ctrl+C. To restart, return to the same directory, set the same environment variables including the original password, and run only the `serve --port 18081 --worker` command. Back up `store/` (database) and `data/` (documents and artifacts) together while stopped. Read the [migration notes](jdbc-jobs.md) before upgrading.

## Docker Compose

If `docker compose version` is unavailable but `docker-compose version` reports v2, replace `docker compose` with `docker-compose` in the commands below.

Run from the repository root. The first run requires network access to build images and download a model. Compose creates the `docs` collection and starts PostgreSQL, Ollama, the API and a worker.

```bash
docker compose -f compose.quickstart.yaml up -d --build --wait
curl http://127.0.0.1:8080/health
```

This stack uses port **8080** and generates its own token. Follow the [token, review and search walkthrough](development/compose-quickstart.md). Stop with `docker compose -f compose.quickstart.yaml down`. Omit `-v` to keep your data.

## PostgreSQL

Use the standard archive. [Configure database and model access](development/p4-release.md), run `migrate`, then create the collection and start the service. All replicas need the same database, artifact directory, namespace, model and parser settings. Do not share H2 files over a network filesystem.

Before exposing the API, set up TLS, [access control](shared-authorization.md), [request limits](operations.en.md) and [monitoring](../integrations/observability/README.md). Keep the example administrator token out of end-user applications.

## Troubleshooting

| Symptom | First check |
| --- | --- |
| H2 migration fails | Check hostname resolution for `AUTO_SERVER=TRUE`. In isolated containers try `--hostname docs-test --add-host docs-test:127.0.0.1`. |
| Cannot bind the port | Pick a free port and update the client URL too. |
| HTTP 401 or 403 | Check the token, collection and permissions. The database password is separate. |
| Job stays `ACCEPTED` | Check that a worker is running against the same database and artifact directory. |
| Missing search result | Check `businessStatus`. Review `REVIEW_REQUIRED` jobs and wait for `PUBLISHED`. |
| Review script times out | Use the job ID with `GET /v1/jobs/{id}` and check the [error reference](operations.en.md). |

[Java and Spring Boot](../integrations/spring-boot-starter/README.md) · [Python](../clients/python/jdocindex.py) · [Go](../clients/go/client.go) · [OpenAPI](../apps/docindex-server/src/main/resources/http/openapi.json)
