"""Run only against a disposable local release instance sharing DOCINDEX_DATA_DIR."""
import argparse
import hashlib
import json
import os
from pathlib import Path
from threading import Event, Thread
import time
import urllib.error
import urllib.request
import uuid

import psutil

ROOT = Path(__file__).resolve().parents[2]
CASES = json.loads((ROOT / "benchmarks/evaluation/cases.json").read_text(encoding="utf8"))
DATA = Path(os.environ["DOCINDEX_DATA_DIR"]).resolve()
TOKEN = os.environ["DOCINDEX_HTTP_TOKEN"]
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
COLLECTION = "bench-" + uuid.uuid4().hex[:16]


def call(route, body=None, headers=None):
    if isinstance(body, dict):
        body = json.dumps(body).encode()
    request = urllib.request.Request(f"http://127.0.0.1:{args.port}/v1/" + route, body, headers={
        "Authorization": "Bearer " + TOKEN, "Idempotency-Key": str(uuid.uuid4()),
        "Content-Type": "application/json", **(headers or {})})
    with OPENER.open(request, timeout=60) as response:
        return json.load(response)


def sample(pid, stop, measurements):
    process = psutil.Process(pid)
    while not stop.is_set():
        try:
            rss = sum(p.memory_info().rss for p in [process] + process.children(recursive=True))
            measurements["rssBytes"] = max(measurements["rssBytes"], rss)
            size = sum(p.stat().st_size for p in DATA.rglob("*") if p.is_file())
            measurements["dataBytes"] = max(measurements["dataBytes"], size)
            size = sum(p.stat().st_size for root in (args.temp, DATA / "attempts")
                       for p in root.rglob("*") if p.is_file())
            measurements["tempBytes"] = max(measurements["tempBytes"], size)
        except (psutil.Error, OSError):
            pass
        stop.wait(0.2)


def ingest(case):
    name = Path(case["file"]).name
    start = time.perf_counter()
    job = call("index-jobs", (ROOT / case["file"]).read_bytes(), {
        "Content-Type": "application/octet-stream", "X-Collection": COLLECTION,
        "X-Filename": name, "X-Source-Key": name})
    route = "jobs/" + job["jobId"]
    reviewed = False
    while time.perf_counter() - start < 180:
        state = call(route)
        status = state["businessStatus"]
        if status == "REVIEW_REQUIRED" and not reviewed and case["group"] != "reject":
            folder = DATA / "artifacts" / state["artifactRef"]
            raw = (folder / "quality-report.json").read_bytes()
            if hashlib.sha256(raw).hexdigest() != state["qualityReportSha256"]:
                raise ValueError("Report checksum mismatch")
            if json.loads(raw)["inputSha256"] != case["sha256"]:
                raise ValueError("Unexpected input")
            try:
                call(route + "/review", {"decision": "APPROVE", "actor": "fixture-runner",
                                         "reportHash": state["qualityReportSha256"]})
            except urllib.error.HTTPError as error:
                if error.code not in (400, 409, 422):
                    raise
                break
            reviewed = True
        elif status not in ("ACCEPTED", "RUNNING", "REVIEW_REQUIRED") or case["group"] == "reject" and status == "REVIEW_REQUIRED":
            break
        time.sleep(.2)
    return dict(name=name, status=status, error=state["errorCode"], artifact=state["artifactRef"],
                elapsedMs=round(1000 * (time.perf_counter() - start)))


def run():
    for case in CASES:
        if hashlib.sha256((ROOT / case["file"]).read_bytes()).hexdigest() != case["sha256"]:
            raise ValueError("Sample hash mismatch: " + case["file"])
    args.output.mkdir(parents=True, exist_ok=False)
    profile = call("collections", {"name": COLLECTION})
    print("Collection created", list(profile), flush=True)
    peaks = {"rssBytes": 0, "dataBytes": 0, "tempBytes": 0}
    model = {key: profile[key] for key in ("modelId", "modelDigest", "dimensions")}
    (args.output / "model.json").write_text(json.dumps(model), encoding="utf8")
    stop = Event()
    thread = Thread(target=sample, args=(args.pid, stop, peaks), daemon=True)
    thread.start()
    rows = []
    try:
        for case in CASES:
            result = ingest(case)
            rows.append(result)
            print(result["name"], result["status"], result["error"], result["elapsedMs"], flush=True)
            (args.output / "jobs.json").write_text(json.dumps(rows), encoding="utf8")
        for case, row in zip(CASES, rows):
            if row["status"] == "PUBLISHED":
                hits = call("search", {"collection": COLLECTION, "query": case["query"], "limit": 5})
                (args.output / (row["name"] + ".json")).write_text(json.dumps(hits), encoding="utf8")
    finally:
        stop.set()
        thread.join()
        (args.output / "peak.json").write_text(json.dumps(peaks), encoding="utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8080)
    parser.add_argument("--pid", type=int, required=True, help="Local serve --worker JVM PID")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--temp", type=Path, required=True, help="Dedicated JVM java.io.tmpdir")
    args = parser.parse_args()
    run()
