"""Run Python and Go against the same disposable local release and its bundled SDKs."""
import argparse
import os
from pathlib import Path
import re
import subprocess
import sys
import time

import demo


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("release", type=Path, help="Trusted, extracted platform release")
    home = parser.parse_args().release.resolve()
    sdk = home / "sdk"
    sys.path.insert(0, str(sdk / "python"))
    from jdocindex import APIError, Client

    def check(port, token, read_artifact):
        origin = f"http://127.0.0.1:{port}"
        client = Client(origin, token)
        if client.health()["status"] != "UP":
            raise RuntimeError("Health check failed")
        try:
            Client(origin, "incorrect-token").search("docs", "pressure")
        except APIError as failure:
            if (failure.status, failure.code) != (401, "UNAUTHORIZED"):
                raise
        else:
            raise RuntimeError("Missing authentication check")

        def await_status(job_id, expected):
            deadline = time.monotonic() + 90
            while time.monotonic() < deadline:
                job = client.get_job(job_id)
                if job["businessStatus"] == expected:
                    return job
                if job["businessStatus"] in ("FAILED", "CANCELLED", "SUPERSEDED"):
                    raise RuntimeError(job["businessStatus"])
                time.sleep(.25)
            raise TimeoutError(expected)

        name = "sdk"
        client.create_collection(name)
        args = (name, "pump/manual+1", "pump.txt", demo.SAMPLE, "sdk-create")
        job_id = client.submit(*args)["jobId"]
        if not job_id or client.submit(*args)["jobId"] != job_id:
            raise RuntimeError("Submission was not idempotent")
        job = await_status(job_id, "REVIEW_REQUIRED")
        ref = job["artifactRef"]
        if not re.fullmatch(r"document-[0-9a-f-]{36}", ref):
            raise RuntimeError("Invalid artifact reference")
        demo.verify_sample(job, read_artifact(ref, "quality-report.json"), read_artifact(ref, "document.md"))
        client.review(job_id, "APPROVE", job["qualityReportSha256"], "sdk-test", "sdk-approve")
        await_status(job_id, "PUBLISHED")
        if not any("001.50 bar" in hit["content"] for hit in client.search(name, "pressure")):
            raise RuntimeError("Python search missed the sample")
        print("Python SDK: auth, idempotency, verified review, publication and search passed", flush=True)
        env = {k: v for k, v in os.environ.items() if not k.startswith(("PG", "DOCINDEX_"))}
        env.update(GOPROXY="off", GOTOOLCHAIN="local", GOWORK="off", DOCINDEX_HTTP_TOKEN=token)
        subprocess.run(["go", "run", str(demo.ROOT / "scripts/quickstart/check-http-go.go"), str(port), job_id],
                       cwd=sdk / "go", env=env, timeout=150, check=True)
        if client.search(name, "pressure"):
            raise RuntimeError("Python still sees the deleted sample")
        print("Cross-client deletion verified")

    demo.local_demo(home, verify=check)


if __name__ == "__main__":
    main()
