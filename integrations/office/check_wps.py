"""Check long text anchors against the original OLE bytes, without logging document contents."""
import json
import os
from pathlib import Path
import re
import sys
import tempfile

import legacy


if __name__ == "__main__":
    cp, image, *samples = sys.argv[1:]
    if not samples:
        raise SystemExit("Pass classpath, image and OLE .wps paths")
    os.environ["DOCINDEX_PARSER"] = "xberg"
    for sample in samples:
        source = Path(sample)
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp, "result")
            result = legacy.process(source, dest, cp, image)
            if result["format"] != "wps" or result["conclusion"] != "REVIEW_REQUIRED":
                raise AssertionError("Missing review gate")
            raw = source.read_bytes()
            chunks = dest / result["artifact"] / "chunks.jsonl"
            evidence = [json.loads(row) for row in chunks.read_text("utf8").splitlines()]
            if not any(chunk["sourceRanges"] and any(
                    phrase.encode(enc) in raw for phrase in re.findall(r"[A-Za-z ]{24,}", chunk["text"])
                    for enc in ("ascii", "utf-16le")) for chunk in evidence):
                raise AssertionError("Missing binary text anchor")
            print("PASS OLE .wps original anchor, provenance and review", flush=True)
