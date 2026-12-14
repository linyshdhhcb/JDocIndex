"""Real two-page geometry test with optional private corpus. No source content in logs."""
from pathlib import Path
import hashlib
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
    from worker import grid_evidence
    from types import SimpleNamespace
    layout = (3, 2, [(0, 0, (0, 0, 100, 10), "Amount"),
                     (1, 0, (0, 10, 50, 20), "USD"), (1, 1, (50, 10, 100, 20), "CNY"),
                     (2, 0, (0, 20, 50, 30), "20"), (2, 1, (50, 20, 100, 30), "120")])
    rows, _ = grid_evidence(None, 1, 1, SimpleNamespace(height=30), None, layout)
    assert rows[-1].endswith("[Amount / CNY] = 120")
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
    if len(sys.argv) > 3:
        # The California WARN report starts a different nine-column summary on page 16.
        source = Path(sys.argv[3])
        assert hashlib.sha256(source.read_bytes()).hexdigest() == "f52f80bd057313c8abec2e854c65c4d96658e72744c836e81d3048d8a5861046"
        report, chunks, text = extract(source)
        assert report["conclusion"] == "REVIEW_REQUIRED"
        assert text.count("continued from P1T1") == 14
        assert "Table P16T1 (8 x 9) continued" not in text
        pairs = [(65, 78), (202, 100), (63, 143), (18, 37), (23, 109), (70, 106), (35, 101),
                 (44, 265), (76, 102), (218, 125), (34, 15), (25, 111), (326, 4), (193, 2)]
        for page, pair in enumerate(pairs, 2):
            for row, number in zip((1, 38 if page == 15 else 43), pair):
                value = f"P1T1 R{row}C6 [No Of .] = {number}"
                assert any(re.search(re.escape(value) + r"(?!\d)", c["text"])
                           and any(r["pdfPage"] == page for r in c["sourceRanges"]) for c in chunks), (page, row)
        print("WARN 14 continuations, 28 values and page 16 boundary passed", flush=True)
    if len(sys.argv) > 2:
        for source in Path(sys.argv[2]).rglob("*.pdf"):
            with pymupdf.open(source) as pdf:
                if not any(page.find_tables().tables for page in pdf):
                    continue
            report, chunks, text = extract(source)
            if hashlib.sha256(source.read_bytes()).hexdigest() == "8e32c87a55c183266ccfa994b6f227158a1bee6407e9f9893bb38d8e54e4f3d1":
                for row, pair in enumerate([(32000, 9900), (68000, 52000), (48000, 36000),
                                            (90000, 66000), (180000, 148000)], 2):
                    for col, label, amount in zip((5, 6), ("标准金额（元）", "活动金额（元）"), pair):
                        expected = f"R{row}C{col} [{label}] = {amount}"
                        assert expected in text, (row, col)
                print("GDPval 10 amount and unit labels passed", flush=True)
            spans = re.findall(r"R\d+C\d+:R\d+C\d+", text)
            print(report["conclusion"], len(chunks), "chunks", len(spans), "spans",
                  text.count("continued from"), "continuations", flush=True)
