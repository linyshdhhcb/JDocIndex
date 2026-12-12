"""Exercise a fresh Compose project and its persisted state using only a synthetic document."""
import argparse
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
SAMPLE = b"Pump pressure is 001.50 bar."


def check_api(port, token, read_artifact, restart):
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
    result = request("POST", "/v1/index-jobs", 202, SAMPLE, **{
        "X-Collection": "docs", "X-Filename": "pump.txt", "X-Source-Key": "pump",
        "Idempotency-Key": "sample",
    })
    path = "/v1/jobs/" + result["jobId"]
    job = wait_for("REVIEW_REQUIRED")
    report = read_artifact(job["artifactRef"], "quality-report.json")
    if (hashlib.sha256(report).hexdigest() != job["qualityReportSha256"]
            or json.loads(report)["inputSha256"] != hashlib.sha256(SAMPLE).hexdigest()
            or SAMPLE not in read_artifact(job["artifactRef"], "document.md")):
        raise RuntimeError("Refusing to approve unverified test data")
    request("POST", path + "/review", 200, {
        "decision": "APPROVE", "actor": "compose-smoke", "reportHash": job["qualityReportSha256"],
    }, **{"Idempotency-Key": "approval"})
    wait_for("PUBLISHED")
    port = restart()
    hits = request("POST", "/v1/search", 200, {"collection": "docs", "query": "pressure"})
    if not any(h["sourceKey"] == "pump" and "001.50 bar" in h["content"] for h in hits):
        raise RuntimeError("Missing published sample after restart")
    if report != read_artifact(job["artifactRef"], "quality-report.json"):
        raise RuntimeError("Missing stored report after restart")
    print("HTTP auth, manual review, publication, restart and retrieval passed.")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--offline", type=Path, help="Prepared transfer directory to exercise instead of a source build")
    kit = parser.parse_args().offline
    project = "jdi-quick-" + uuid.uuid4().hex
    config = str(kit.resolve() / "compose.json") if kit else "compose.quickstart.yaml"
    command = ["docker", "compose", "-p", project, "-f", config]

    def run(*args, timeout=120):
        return subprocess.run([*command, *args], check=True, timeout=timeout, cwd=ROOT,
                              env=dict(os.environ, DOCINDEX_HTTP_PORT="0"), stdout=subprocess.PIPE).stdout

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

    run("config", "--quiet")
    try:
        if kit:
            subprocess.run([sys.executable, str(kit.resolve() / "install.py"), "--project", project],
                           cwd=kit, check=True, timeout=2250, env=dict(os.environ, DOCINDEX_HTTP_PORT="0"))
        else:
            run("up", "-d", "--build", "--wait", timeout=1200)
        token = run("exec", "-T", "app", "cat", "http-token").decode().strip()
        if not re.fullmatch("[0-9a-f]{64}", token):
            raise RuntimeError("Invalid generated credential")
        check_api(port(), token, read_artifact, restart)
    except Exception:
        print(run("logs", "--tail", "50").decode(errors="replace"))
        raise
    finally:
        # Only disposable resources under the UUID project name.
        run("down", "--volumes", *([] if kit else ["--rmi", "local"]))


if __name__ == "__main__":
    main()
