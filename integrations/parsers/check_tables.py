"""Real two-page geometry test with optional private corpus. No source content in logs."""
from pathlib import Path
import json
import os
import re
import subprocess
import sys
import tempfile

import pymupdf


def extract(source):
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(["java", "-cp", sys.argv[1], "dev.docindex.cli.DocIndexMain", "process",
                        str(source.resolve()), "--out", tmp], capture_output=True, check=True, timeout=310)
        folder, = Path(tmp).glob("document-*")
        report = json.loads((folder / "quality-report.json").read_bytes())
        chunks = [json.loads(row) for row in (folder / "chunks.jsonl").read_text("utf8").splitlines()]
        text = (folder / "document.md").read_text("utf8")
        return report, chunks, text


def sample(path, changed):
    with pymupdf.open() as pdf:
        for n, top in enumerate([660, 40]):
            page = pdf.new_page(width=600, height=800)
            for x in (60, 200, 340, 480):
                page.draw_line((x, top), (x, top + 90))
            for offset in (0, 30, 60, 90):
                page.draw_line((200 if offset == 60 else 60, top + offset), (480, top + offset))
            for i, label in enumerate(["Region", "Month", "Cost" if n and changed else "Sales"]):
                page.insert_text((70 + 140 * i, top + 20), label)
            page.insert_text((70, top + 50), "North")
            for row in range(2):
                page.insert_text((210, top + 50 + row * 30), str(n * 2 + row + 1))
                page.insert_text((350, top + 50 + row * 30), str(100 * (n + 1) + row))
        pdf.save(path)


if __name__ == "__main__":
    if not __debug__ or os.environ["DOCINDEX_PARSER"] != "pdf-tables":
        raise ValueError("Select pdf-tables and enable assertions")
    with tempfile.TemporaryDirectory() as tmp:
        for changed in (False, True):
            src = Path(tmp, str(changed) + ".pdf")
            sample(src, changed)
            report, chunks, text = extract(src)
            assert report["conclusion"] == "REVIEW_REQUIRED"
            assert text.count("R2C1:R3C1 [Region] = North") == 2
            assert ("continued from P1T1" in text) == (not changed)
            value = "P2T1 R3C3 [Cost] = 201" if changed else "P1T1 R3C3 [Sales] = 201"
            assert any(value in c["text"] and any(r["pdfPage"] == 2 for r in c["sourceRanges"]) for c in chunks)
            print("header changed", changed, "passed", flush=True)
    if len(sys.argv) > 2:
        for source in Path(sys.argv[2]).rglob("*.pdf"):
            with pymupdf.open(source) as pdf:
                if not any(page.find_tables().tables for page in pdf):
                    continue
            report, chunks, text = extract(source)
            spans = re.findall(r"R\d+C\d+:R\d+C\d+", text)
            print(report["conclusion"], len(chunks), "chunks", len(spans), "spans",
                  text.count("continued from"), "continuations", flush=True)
