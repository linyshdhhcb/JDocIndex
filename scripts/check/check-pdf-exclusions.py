"""Check PDF exclusion behavior on private local files. Print counts only."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

import pymupdf


def token(doc, b, reason):
    key = ":".join(map(str, (doc["input"]["sha256"], b["pdfPage"], b["ordinal"],
                             b["markdownStart"], b["markdownEnd"], b["rawContent"])))
    return reason + ":" + hashlib.sha256(key.encode()).hexdigest()


def process(source, ids=""):
    with tempfile.TemporaryDirectory() as tmp:
        result = subprocess.run(["java", "-cp", sys.argv[1], "dev.docindex.app.DocIndexMain",
                                 "process", str(source.resolve()), "--out", tmp],
                                env=dict(os.environ, DOCINDEX_PDF_EXCLUSIONS=ids), capture_output=True, timeout=310)
        if result.returncode:
            raise RuntimeError("CLI processing failed")
        folder, = Path(tmp).glob("document-*")
        doc = json.loads((folder / "parsed.json").read_bytes())
        report = json.loads((folder / "quality-report.json").read_bytes())
        cleaned = json.loads((folder / "cleaned.json").read_bytes())
        chunks = [json.loads(s) for s in (folder / "chunks.jsonl").read_text("utf8").splitlines()]
        return doc, report, cleaned, chunks


def evidence(chunks):
    return {(r["blockOrdinal"], r["markdownStart"], r["markdownEnd"])
            for c in chunks for r in c["sourceRanges"]}


def check(source):
    before, _, clean, chunks = process(source)
    after, _, clean2, chunks2 = process(source, "TOC:" + "0" * 64)
    assert before["blocks"] == after["blocks"] and clean == clean2
    assert evidence(chunks) == evidence(chunks2) and chunks
    print("Unchanged", len(before["blocks"]), "blocks", len(evidence(chunks)), "ranges", flush=True)


def augmented(source):
    with tempfile.TemporaryDirectory() as tmp:
        copy = Path(tmp, "decorated.pdf")
        reasons = ["HEADER", "TOC", "WATERMARK", "FOOTER"]
        with pymupdf.open(source) as pdf:
            for _ in range(3):
                page = pdf.new_page()
                for i, label in enumerate(reasons + ["HEADER"]):
                    page.insert_text((60, 50 + i * 160), "Audit marker " + label, fontsize=12)
            pdf.save(copy)
        doc, _, _, chunks = process(copy)
        targets = {}
        for b in doc["blocks"]:
            raw = b["rawContent"].lstrip("# ").strip()
            if raw.startswith("Audit marker "):
                label = raw.split()[-1]
                targets.setdefault((b["pdfPage"], label), b)
        assert len(targets) == 12, len(targets)
        ids = ",".join(token(doc, b, reason) for (_, reason), b in targets.items())
        parsed = Path(tmp, "parsed.json")
        parsed.write_text(json.dumps(doc), encoding="utf8")
        selected = [f"{reason}:{b['ordinal']}" for (_, reason), b in targets.items()]
        generated = subprocess.check_output([sys.executable, str(Path(__file__).with_name("pdf-exclusions.py")),
                                             str(parsed), *selected], text=True).strip()
        assert ids == generated
        _, report, cleaned, remaining = process(copy, generated)
        assert "REVIEW_PDF_EXCLUSIONS" in report["warnings"]
        assert report["conclusion"] == "REVIEW_REQUIRED"
        removed = {b["ordinal"] for b in targets.values()}
        assert {i for i, b in enumerate(cleaned["blocks"]) if any(
            c["action"] == "EXCLUDE" for c in b["changes"])} == removed
        assert {r[0] for r in evidence(chunks)} - removed == {r[0] for r in evidence(remaining)}
        assert sum(c["text"].count("Audit marker HEADER") for c in remaining) == 3
        assert sum(c["embeddingInput"].count("Audit marker HEADER") for c in remaining) == 3
        print("12 approved exclusions, no unrelated blocks removed", flush=True)


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Assertions must be enabled")
    files = sorted(Path(sys.argv[2]).rglob("*.pdf"))
    assert files
    augmented(min(files, key=lambda p: p.stat().st_size))
    for file in files:
        check(file)
