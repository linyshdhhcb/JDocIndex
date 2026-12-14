"""One-command indexing demo. Only the fixed sample in this file may be approved."""
import argparse
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import tempfile
import sys
import time
import uuid

from install_offline import DIGEST, compose_command

ROOT = Path(__file__).resolve().parents[2]
SAMPLE = b"Pump pressure is 001.50 bar."


def verify_sample(job, report, markdown):
    if (hashlib.sha256(report).hexdigest() != job["qualityReportSha256"]
            or json.loads(report)["inputSha256"] != hashlib.sha256(SAMPLE).hexdigest()
            or markdown.strip() != SAMPLE):
        raise RuntimeError("Refusing to approve unverified test data")


def check_api(port, token, read_artifact, restart=None):
    def request(method, path, expected, body=b"", authenticated=True, **headers):
        if authenticated:
            headers["Authorization"] = "Bearer " + token
        if isinstance(body, dict):
            body = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=30)
        try:
            conn.request(method, path, body=body, headers=headers)
            response = conn.getresponse()
            if response.status != expected:
                raise RuntimeError(f"{path}: expected {expected}, got {response.status}")
            return json.load(response)
        finally:
            conn.close()

    def wait_for(status):
        deadline = time.monotonic() + 100
        while time.monotonic() < deadline:
            job = request("GET", path, 200)
            if job["businessStatus"] == status:
                return job
            if job["businessStatus"] in ("FAILED", "CANCELLED"):
                raise RuntimeError(job["businessStatus"])
            time.sleep(1)
        raise TimeoutError(status)

    if request("GET", "/health", 200, authenticated=False)["status"] != "UP":
        raise RuntimeError("API unavailable")
    request("POST", "/v1/search", 401, {}, authenticated=False)
    print("[1/4] API ready. Submitting pump.txt:", SAMPLE.decode(), flush=True)
    result = request("POST", "/v1/index-jobs", 202, SAMPLE, **{
        "X-Collection": "docs", "X-Filename": "pump.txt", "X-Source-Key": "pump",
        "Idempotency-Key": "sample",
    })
    path = "/v1/jobs/" + result["jobId"]
    print("[2/4] Job", result["jobId"], "accepted. Waiting for the worker.", flush=True)
    job = wait_for("REVIEW_REQUIRED")
    if not re.fullmatch(r"document-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", job["artifactRef"]):
        raise RuntimeError("Invalid sample artifact reference")
    report = read_artifact(job["artifactRef"], "quality-report.json")
    verify_sample(job, report, read_artifact(job["artifactRef"], "document.md"))
    print("[3/4] REVIEW_REQUIRED. Verified source, report hash and Markdown. Approving sample.", flush=True)
    request("POST", path + "/review", 200, {
        "decision": "APPROVE", "actor": "compose-smoke", "reportHash": job["qualityReportSha256"],
    }, **{"Idempotency-Key": "approval"})
    wait_for("PUBLISHED")
    if restart:
        port = restart()
    hits = request("POST", "/v1/search", 200, {"collection": "docs", "query": "pressure"})
    hit = next((h for h in hits if h["sourceKey"] == "pump" and "001.50 bar" in h["content"]), None)
    if hit is None:
        raise RuntimeError("Missing published sample")
    if report != read_artifact(job["artifactRef"], "quality-report.json"):
        raise RuntimeError("Missing stored report")
    print("[4/4] PUBLISHED. Search: pressure ->", hit["sourceKey"], "->", hit["content"], flush=True)
    if restart:
        print("Verified publication and retrieval after restart.")


def local_demo(release, verify=check_api):
    """Use preinstalled loopback services. The temporary database owns its entire worker queue."""
    if not (release / "lib").is_dir() or not (release / "platform.json").is_file():
        raise ValueError("--local requires an extracted JDocIndex release directory")
    password = os.getenv("PGPASSWORD")
    if not password:
        password_file = ROOT / ".local/postgres-password"
        if not password_file.is_file():
            raise ValueError("Set PGPASSWORD or use the password file from scripts/dev/start-postgres.ps1")
        password = password_file.read_text(encoding="utf8").strip()
    user = os.getenv("PGUSER", "docindex")
    port = int(os.getenv("PGPORT", "15432"))
    ollama = int(os.getenv("DOCINDEX_DEMO_OLLAMA_PORT", "11434"))
    database = "jdi_demo_" + uuid.uuid4().hex
    clean = {k: v for k, v in os.environ.items() if not k.startswith(("DOCINDEX_", "PG"))}
    pg = dict(clean, PGHOST="127.0.0.1", PGPORT=str(port), PGUSER=user, PGPASSWORD=password, PGCONNECT_TIMEOUT="5")
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if os.getenv("JAVA_HOME") else "java"
    cmd = [java, "--enable-native-access=ALL-UNNAMED", "-cp",
           str(release / "lib/*"), "dev.docindex.cli.DocIndexMain"]
    token = secrets.token_hex(32)
    if (release / "onnx/libonnxruntime.so.1").is_file():
        clean["LD_LIBRARY_PATH"] = str(release / "onnx")
    with tempfile.TemporaryDirectory(prefix="jdi-demo-") as temp:
        root = Path(temp)
        env = dict(clean, DOCINDEX_HTTP_TOKEN=token, DOCINDEX_DATA_DIR=str(root),
                   DOCINDEX_JDBC_URL=f"jdbc:postgresql://127.0.0.1:{port}/{database}",
                   DOCINDEX_JDBC_USER=user, DOCINDEX_JDBC_PASSWORD=password,
                   DOCINDEX_OLLAMA_URL=f"http://127.0.0.1:{ollama}", DOCINDEX_OLLAMA_MODEL="all-minilm:22m")

        def run(*args, client=False):
            subprocess.run(args, check=True, cwd=root, timeout=60, env=pg if client else env,
                           stdout=subprocess.DEVNULL, stdin=subprocess.DEVNULL)

        def read_artifact(ref, name):
            return (root / "artifacts" / ref / name).read_bytes()

        run("createdb", "-w", database, client=True)
        try:
            run("psql", "-X", "-w", "-d", database, "-v", "ON_ERROR_STOP=1",
                "-c", "CREATE EXTENSION IF NOT EXISTS vector", client=True)
            run(*cmd, "migrate")
            run(*cmd, "collection", "create", "docs")
            log = root / "server.log"
            with log.open("wb") as stream:
                process = subprocess.Popen([*cmd, "serve", "--port", "0", "--worker"], cwd=root, env=env,
                                           stdout=subprocess.DEVNULL, stderr=stream)
                try:
                    for _ in range(300):
                        if process.poll() is not None:
                            raise RuntimeError("Demo server exited before startup")
                        match = re.search(rb"127\.0\.0\.1:(\d+), worker=true", log.read_bytes())
                        if match:
                            verify(int(match[1]), token, read_artifact)
                            break
                        time.sleep(.1)
                    else:
                        raise TimeoutError("Demo server did not start")
                finally:
                    if process.poll() is None:
                        process.terminate()
                        try:
                            process.wait(30)
                        except subprocess.TimeoutExpired:
                            process.kill()
                            process.wait(10)
        finally:
            # The name is generated here, and only reached after successful CREATE DATABASE.
            run("dropdb", "-w", "--force", database, client=True)


def main(verify_restart=False):
    parser = argparse.ArgumentParser(description="Index and search a built-in sample in a disposable Compose project by default.")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--cached-models", type=Path, help="Use local images and read-only all-minilm cache")
    modes.add_argument("--offline", type=Path, help="Use a prepared transfer kit with Docker")
    if not verify_restart:
        modes.add_argument("--local", type=Path, help="Use an extracted release, PostgreSQL and Ollama on localhost")
    args = parser.parse_args()
    start = time.monotonic()
    if getattr(args, "local", None):
        print("Preparing an isolated database and starting the demo worker.", flush=True)
        local_demo(args.local.resolve())
        print(f"Total including local startup and cleanup: {time.monotonic()-start:.2f} s")
        return
    kit = args.offline
    project = "jdi-quick-" + uuid.uuid4().hex
    config = str(kit.resolve() / "compose.json") if kit else "compose.quickstart.yaml"
    command = [*compose_command(), "-p", project, "-f", config]

    env = dict(os.environ, DOCINDEX_HTTP_PORT="0")
    if args.cached_models:
        cache = args.cached_models.resolve(strict=True)
        manifest = cache / "manifests/registry.ollama.ai/library/all-minilm/22m"
        if hashlib.sha256(manifest.read_bytes()).hexdigest() != DIGEST:
            raise ValueError("Unexpected all-minilm:22m manifest")
        command.extend(["-f", "docker/quickstart/cached.yaml"])
        env["JDI_CACHED_MODELS"] = str(cache)

    def run(*args, timeout=120):
        # Stream build progress and diagnostics. Keep command results (including the token) private.
        output = None if args[0] == "up" else subprocess.PIPE
        return subprocess.run([*command, *args], check=True, timeout=timeout, cwd=ROOT,
                              env=env, stdout=output).stdout

    def port():
        address = run("port", "app", "8080").decode().strip()
        if not re.fullmatch(r"127\.0\.0\.1:\d+", address):
            raise RuntimeError("Unexpected published address: " + address)
        return int(address.split(":")[1])

    def read_artifact(ref, name):
        return run("exec", "-T", "app", "cat", f"/var/lib/docindex/data/artifacts/{ref}/{name}")

    def restart():
        run("down")
        run("up", "-d", "--wait", "--no-build", "--pull", "never", timeout=240)
        return port()

    print("Starting an isolated Compose project.", flush=True)
    run("config", "--quiet")
    try:
        if kit:
            subprocess.run([sys.executable, str(kit.resolve() / "install.py"), "--project", project],
                           cwd=kit, check=True, timeout=2250, env=dict(os.environ, DOCINDEX_HTTP_PORT="0"))
        elif args.cached_models:
            run("up", "-d", "--wait", "--no-build", "--pull", "never", timeout=240)
        else:
            run("up", "-d", "--build", "--wait", timeout=1200)
        token = run("exec", "-T", "app", "cat", "http-token").decode().strip()
        if not re.fullmatch("[0-9a-f]{64}", token):
            raise RuntimeError("Invalid generated credential")
        ready = time.monotonic()
        print(f"Preparation: {ready-start:.2f} s", flush=True)
        check_api(port(), token, read_artifact, restart if verify_restart else None)
        print(f"Index and search: {time.monotonic()-ready:.2f} s", flush=True)
    except Exception:
        try:
            logs = run("logs", "--tail", "50").decode("utf8", errors="replace")
            encoding = sys.stderr.encoding or "utf8"
            print(logs.encode(encoding, errors="backslashreplace").decode(encoding), file=sys.stderr)
        except (OSError, subprocess.SubprocessError) as log_error:
            print(f"Compose logs unavailable: {log_error}", file=sys.stderr)
        raise
    finally:
        # Only disposable resources under the UUID project name.
        run("down", "--volumes", *([] if kit or args.cached_models else ["--rmi", "local"]))
    print(f"Total including startup and cleanup: {time.monotonic()-start:.2f} s")


if __name__ == "__main__":
    main()
