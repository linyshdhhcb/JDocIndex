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
        if os.getenv("JDI_WPS_CHECK") == "1":
            raw = source.read_bytes()
            if not all(any(marker.encode(enc) in raw for enc in ("utf-16le", "utf8"))
                       for marker in ("WPS Office", "WpsCustomData")):
                raise ValueError("Missing WPS metadata")
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp, "result")
            result = legacy.process(source, dest, cp, image)
            if result["format"] != "wps" or result["conclusion"] != "REVIEW_REQUIRED":
                raise AssertionError("Missing review gate")
            raw = source.read_bytes()
            chunks = dest / result["artifact"] / "chunks.jsonl"
            evidence = [json.loads(row) for row in chunks.read_text("utf8").splitlines()]
            if not any(chunk["sourceRanges"] and any(
                    phrase.encode(enc) in raw for phrase in re.findall(r"[A-Za-z ]{24,}|[一-龥]{6,}", chunk["text"])
                    for enc in ("utf-8", "utf-16le")) for chunk in evidence):
                raise AssertionError("Missing binary text anchor")
            if os.getenv("JDI_WPS_CHECK") == "1":
                import subprocess
                phrase = next(s for c in evidence if c["sourceRanges"]
                              for s in re.findall(r"[一-龥]{6,}", c["text"]) if s.encode("utf-16le") in raw)
                env = dict(os.environ, JDI_WPS_DOCX=str(dest / "converted.docx"), JDI_WPS_TEXT=phrase)
                script = Path(__file__).resolve().parents[2] / "clients/java/check.py"
                subprocess.run([sys.executable, str(script), cp, env["JDI_CLIENT_CP"], "java"],
                               env=env, timeout=240, check=True)
            print("PASS OLE .wps original anchor, provenance and review", flush=True)
