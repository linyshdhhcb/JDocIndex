"""Turn Maven scale test output into comparable millisecond and quality metrics."""
import json
from pathlib import Path
import re
import sys

report = {}
latency = {}
raw = Path(sys.argv[1]).read_text(encoding="utf8", errors="replace")
for suite in ("ScaleTest", "TaskScaleTest"):
    sections = raw.split("Running dev.docindex.lucene." + suite)
    if len(sections) != 2:
        raise ValueError("Expected one run of " + suite)
    part = sections[1].split(" -- in dev.docindex.lucene." + suite)[0]
    if not re.search(r"Tests run: 1, Failures: 0, Errors: 0, Skipped: 0", part):
        raise ValueError("Incomplete " + suite)
    exact, ann = re.findall(r"p50 ([0-9.]+) p95 ([0-9.]+) ms", part.replace(",", "."))
    qps, concurrent = re.search(r"8 threads ([0-9.]+) qps p95 ([0-9.]+) ms", part.replace(",", ".")).groups()
    hits = int(re.search(r"recall (\d+)/300", part)[1])
    report[suite] = dict(hits=hits, requested=300, qps=float(qps))
    for key, value in zip(("exact_p50", "exact_p95", "ann_p50", "ann_p95", "concurrent_p95"),
                          (*exact, *ann, concurrent), strict=True):
        latency[suite + "." + key + "_ms"] = float(value)
prefix = Path(sys.argv[2])
prefix.parent.mkdir(parents=True, exist_ok=True)
for name, metrics in (("latency", latency), ("quality", report)):
    prefix.with_suffix("." + name + ".json").write_text(json.dumps(metrics, indent=2), encoding="utf8")
