"""Compare latency measurements with matching units and workload identifiers."""
import json
import math
import sys
from pathlib import Path


def regressions(reference, current, tolerance):
    if not reference or not 0 <= tolerance <= 10:
        raise ValueError("missing baseline or invalid tolerance")
    failures = []
    for key, baseline in reference.items():
        measured = current[key]
        if not all(math.isfinite(x) and x > 0 for x in (baseline, measured)):
            raise ValueError(key)
        if measured > baseline * (1 + tolerance):
            failures.append(key)
    return failures


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        if regressions({"p95": 100}, {"p95": 121}, .2) != ["p95"] or regressions({"p95": 100}, {"p95": 120}, .2):
            sys.exit("regression detector failed")
    elif sys.argv[1:2] == ["--lucene"]:
        prefix = Path(sys.argv[2])
        ref = json.loads(Path("docs/development/roadmap/lucene-local.json").read_bytes())["postfix"]
        current = json.loads(prefix.with_suffix(".latency.json").read_bytes())
        quality = json.loads(prefix.with_suffix(".quality.json").read_bytes())
        # Cross-host historical guardrail. Use the positional interface for tighter same-host comparisons.
        failures = regressions(ref["latency"], current, 1.0)
        for suite, baseline in ref["quality"].items():
            run = quality[suite]
            if run["requested"] != baseline["requested"] or run["hits"] < baseline["hits"] - 15:
                failures.append(suite + ".recall")
            if not math.isfinite(run["qps"]) or run["qps"] < baseline["qps"] / 2:
                failures.append(suite + ".throughput")
        if failures:
            sys.exit("Lucene regressions: " + str(failures))
        print("Lucene 64d historical comparison passed")
    else:
        before, after, margin = sys.argv[1:]
        failed = regressions(json.loads(Path(before).read_bytes()), json.loads(Path(after).read_bytes()), float(margin))
        if failed:
            sys.exit("Regressions: " + str(failed))
