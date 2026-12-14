"""Exercise staggered two- and three-column layouts using the real Java CLI."""
import os
from pathlib import Path
import tempfile

import pymupdf
from check_tables import extract


if __name__ == "__main__":
    if not __debug__ or os.environ["DOCINDEX_PARSER"] != "pdf-tables":
        raise ValueError("Select pdf-tables and enable assertions")
    with tempfile.TemporaryDirectory() as tmp:
        source = Path(tmp, "sections.pdf")
        expected = []
        with pymupdf.open() as pdf:
            for n in range(2):
                page = pdf.new_page(width=600, height=800)
                for offset, columns in [(50, 2), (400, 3)]:
                    heading = f"Section {n} {columns}"
                    expected.append(heading)
                    page.insert_text((272, offset), heading)
                    for col in range(columns):
                        for row in range(6 - col):
                            label = f"Sample text {n}-{columns}-{col}-{row}"
                            expected.append(label)
                            page.insert_text((35 + col * (570 / columns),
                                              offset + 42 + col * 6 + row * 24), label)
            pdf.save(source)
        report, chunks, text = extract(source)
        assert report["conclusion"] == "REVIEW_REQUIRED"
        assert [s for s in text.splitlines() if s.strip()] == expected, text
        for n in range(2):
            assert any(f"Sample text {n}-3-2-3" in c["text"] and any(
                r["pdfPage"] == n + 1 for r in c["sourceRanges"]) for c in chunks)
        print("PASS staggered sections", len(expected))
