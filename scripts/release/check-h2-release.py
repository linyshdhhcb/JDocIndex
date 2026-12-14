"""Exercise an H2 ZIP without any reactor classes or PostgreSQL services."""
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import time
from urllib.request import Request, urlopen
from urllib.error import HTTPError
from zipfile import ZipFile


def check(archive, root):
    with ZipFile(archive) as z:
        z.extractall(root)
    home, = root.iterdir()
    for line in (home / "SHA256SUMS").read_text(encoding="utf8").splitlines():
        digest, name = line.split("  ", 1)
        with (home / name).open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
                raise ValueError(name)
    env = {k: v for k, v in os.environ.items() if not k.startswith("DOCINDEX_")}
    if (home / "onnx/libonnxruntime.so.1").is_file():
        env["LD_LIBRARY_PATH"] = str(home / "onnx") + os.pathsep + env.get("LD_LIBRARY_PATH", "")
    env.update(DOCINDEX_JDBC_PASSWORD=secrets.token_hex(24), DOCINDEX_JDBC_USER="docindex",
               DOCINDEX_JDBC_URL=f"jdbc:h2:file:{root / 'tasks'};AUTO_SERVER=TRUE",
               DOCINDEX_DATA_DIR=str(root / "data"), DOCINDEX_EMBEDDING_PROVIDER="local",
               DOCINDEX_HTTP_AUTH="jdbc")
    java = ["java", "--enable-native-access=ALL-UNNAMED",
            "-cp", os.pathsep.join(["lib/*", "classes"])]
    cli = java + ["dev.docindex.cli.DocIndexMain"]
    if "--module-path" in sys.argv:
        java = ["java", "--enable-native-access=ALL-UNNAMED,xberg",
                "--module-path", "lib", "--add-modules", "ALL-MODULE-PATH", "-cp", "classes"]
        cli = java + ["-m", "docindex.cli/dev.docindex.cli.DocIndexMain"]
        subprocess.run(java + ["--validate-modules"], cwd=home, env=env, check=True, timeout=60)

    def run(*args):
        return subprocess.run(args, cwd=home, env=env, stdout=subprocess.PIPE, text=True,
                              encoding="utf8", check=True, timeout=90).stdout.strip()

    run("javac", "--release", "25", "-encoding", "UTF-8", "-cp", "lib/*",
        "-d", "classes", str(Path(__file__).resolve().with_name("UnifiedConsumer.java")),
        "examples/consumer/Consumer.java")
    if "--pdf" in sys.argv:
        tessdata = Path(os.environ["DOCINDEX_OCR_TESSDATA_DIR"]).resolve(strict=True)
        if not (tessdata / "eng.traineddata").is_file():
            raise ValueError("English OCR data required")
        pdf_env = {k: v for k, v in env.items() if not k.startswith(("DOCINDEX_", "JDI_"))}
        pdf_env.update(DOCINDEX_OCR_TESSDATA_DIR=str(tessdata), DOCINDEX_OCR_LANGUAGES="eng",
                       DOCINDEX_REVIEW_POLICY="MANUAL", JDI_CHECK_PAGE_CACHE="1")
        probe = Path(__file__).resolve().parents[2] / "integrations/parsers/check_recovery.py"
        subprocess.run([sys.executable, str(probe), str(home / "lib" / "*")],
                       cwd=home, check=True, env=pdf_env, timeout=750)
    run(*cli, "migrate")
    run(*cli, "collection", "create", "docs")
    text = root / "doc.txt"
    text.write_text("Operating pressure 2.47 bar.", encoding="utf8")
    job, grant, token = run(*java, "UnifiedConsumer", str(text)).split()
    with (root / "worker.log").open("w", encoding="utf8") as log:
        proc = subprocess.Popen(cli + ["serve", "--port", "0", "--worker"], cwd=home, env=env, stderr=log)
        try:
            deadline = time.monotonic() + 80
            while time.monotonic() < deadline:
                output = (root / "worker.log").read_text(encoding="utf8", errors="replace")
                if proc.poll() is not None:
                    raise RuntimeError(output)
                match = re.search(r"127[.]0[.]0[.]1:(\d+), worker=true", output)
                if match:
                    base = "http://127.0.0.1:" + match.group(1) + "/v1/"
                    headers = {"Authorization": "Bearer " + token, "X-Collection": "docs",
                               "Content-Type": "application/json", "Idempotency-Key": "permission-check"}

                    def request(path, data=None):
                        req = Request(base + path, headers=headers, data=data)
                        with urlopen(req, timeout=15) as response:
                            return json.load(response)

                    result = request("jobs/" + job)
                    if result["status"] == "REVIEW_REQUIRED":
                        run(*cli, "review", "approve", job, "--report-hash", result["qualityReportSha256"])
                    if result["active"]:
                        break
                time.sleep(0.4)
            else:
                raise TimeoutError("no publication")
            hits = request("search", b'{"collection":"docs","query":"pressure"}')
            if "2.47" not in hits[0]["content"]:
                raise AssertionError("wrong evidence")
            metadata = hits[0]["provenance"]
            if (metadata["inputSha256"] != hashlib.sha256(text.read_bytes()).hexdigest()
                    or not metadata["sourceRanges"] or not metadata["qualityConclusion"]):
                raise AssertionError("incomplete evidence")
            try:
                request("jobs/" + job + "/cancel", b'{}')
                raise AssertionError("query grant allowed cancellation")
            except HTTPError as failure:
                if failure.code != 403:
                    raise
            run(*java, "UnifiedConsumer", "revoke", grant)
            try:
                request("jobs/" + job)
                raise AssertionError("revoked token accepted")
            except HTTPError as failure:
                if failure.code != 401:
                    raise
        finally:
            proc.terminate()
            proc.wait(timeout=20)
    backup = str(root / "backup")
    run(*cli, "backup", "--out", backup)
    env.update(DOCINDEX_JDBC_URL=f"jdbc:h2:file:{root / 'copy'}", DOCINDEX_DATA_DIR=str(root / "copy-data"))
    run(*cli, "restore", "--from", backup)
    if hits != json.loads(run(*cli, "search", "--collection", "docs", "--query", "pressure")):
        raise AssertionError("restore changed results")
    print("PASS: isolated SDK, CLI, HTTP worker, shared grants, backup and restore")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="JDI H2 ") as tmp:
        check(Path(sys.argv[1]), Path(tmp))
