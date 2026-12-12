"""Run from an unpacked release. All three images and both model directories must exist."""
import hashlib
import json
import os
from pathlib import Path
import secrets
import subprocess
import time
import uuid

HOME = Path(__file__).resolve().parent
SAMPLE = "3f92865a995d62606dc0db0227114c3b12c3ecf7771c760cfdd697e2ef85cd9f"


def main():
    env = os.environ.copy()
    env["DOCINDEX_JDBC_PASSWORD"] = secrets.token_hex(24)
    for name, files in (("OFFLINE_MODELS", ["blobs", "manifests"]),
                        ("OFFLINE_TESSDATA", ["chi_sim.traineddata", "eng.traineddata"])):
        folder = Path(env[name])
        if not folder.is_absolute() or not all((folder / file).exists() for file in files):
            raise ValueError(f"Check {name} and {files}")
    if hashlib.sha256((HOME / "examples/zh.pdf").read_bytes()).hexdigest() != SAMPLE:
        raise ValueError("Only the original test scan may be approved")
    project = "jdi-test-" + uuid.uuid4().hex
    compose = ["docker", "compose", "-p", project, "-f", "compose.offline.yaml"]

    def run(*command, timeout=120):
        return subprocess.run(command, cwd=HOME, env=env, check=True, timeout=timeout,
                              stdout=subprocess.PIPE, encoding="utf8").stdout.strip()

    def cli(*command):
        return run(*compose, "run", "--rm", "-T", "cli", *command)

    run(*compose, "config", "--quiet")
    worker = None
    try:
        run(*compose, "up", "--wait", "-d", "db", "model", timeout=180)
        print(cli("migrate"))
        doctor = json.loads(cli("doctor"))
        if not doctor["ready"] or doctor["ollama"]["profile"]["digest"] != (
            "1b226e2802dbb772b5fc32a58f103ca1804ef7501331012de126ab22f67475ef"
        ):
            raise RuntimeError("Check offline services and the pinned all-minilm:22m digest")
        cli("collection", "create", "docs")
        worker = run(*compose, "run", "--rm", "-d", "--name", project + "-worker", "cli", "worker")
        submission = json.loads(cli("ingest", "/examples/zh.pdf", "--collection", "docs",
                                    "--source-key", "scan", "--idempotency-key", "test", "--wait", "90"))
        job = submission["job"]
        if job["status"] != "REVIEW_REQUIRED":
            raise RuntimeError(job["status"])
        folder = "/var/lib/docindex/data/artifacts/" + job["artifactRef"]

        def artifact(name):
            return run(*compose, "run", "--rm", "-T", "--entrypoint", "cat", "cli", folder + "/" + name)

        if json.loads(artifact("quality-report.json"))["inputSha256"] != SAMPLE or "001.50 bar" not in artifact("document.md"):
            raise RuntimeError("Unverified synthetic evidence")
        cli("review", "approve", job["id"], "--report-hash", job["qualityReportSha256"], "--actor", "offline-test")
        deadline = time.monotonic() + 90
        while json.loads(cli("job", "get", job["id"]))["status"] != "PUBLISHED":
            if time.monotonic() > deadline:
                raise TimeoutError("Publication timed out")
            time.sleep(1)
        hits = json.loads(cli("search", "--collection", "docs", "--query", "额定压力", "--limit", "5"))
        if not any(hit["sourceKey"] == "scan" and "001.50 bar" in hit["content"]
                   and any(r["pdfPage"] == 1 for r in hit["provenance"]["sourceRanges"]) for hit in hits):
            raise RuntimeError("Missing evidence on page 1")
        print("Offline OCR, publication and retrieval passed.")
    finally:
        try:
            if worker:
                subprocess.run(["docker", "stop", project + "-worker"], cwd=HOME, env=env, check=False, timeout=45)
        finally:
            # Only the randomly named test project owns these disposable volumes.
            run(*compose, "down", "--volumes")


if __name__ == "__main__":
    main()
