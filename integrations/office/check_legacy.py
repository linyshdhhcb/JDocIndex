import os
import sys
import tempfile
from pathlib import Path

import legacy
from docx import Document
from openpyxl import Workbook
from pptx import Presentation
from pptx.util import Inches

image = sys.argv[2]
with tempfile.TemporaryDirectory() as tmp:
    t = Path(tmp)
    doc = Document()
    doc.add_paragraph("Legacy pressure 7221")
    doc.save(t / "sample.docx")
    book = Workbook()
    book.active.append(["name", "amount"])
    book.active.append(["pressure", 7221])
    book.save(t / "sample.xlsx")
    deck = Presentation()
    slide = deck.slides.add_slide(deck.slide_layouts[6])
    slide.shapes.add_textbox(Inches(1), Inches(1), Inches(6), Inches(2)).text = (
        "Legacy pressure 7221"
    )
    deck.save(t / "sample.pptx")
    for k, v in legacy.FORMATS.items():
        src = t / ("input." + k)
        legacy.convert(t / ("sample." + v), k, src, image)
        os.environ["DOCINDEX_PARSER"] = "paddleocr" if k == "ppt" else "xberg"
        result = legacy.process(src, t / k, sys.argv[1], image)
        folder = t / k / result["artifact"]
        if result["conclusion"] != "REVIEW_REQUIRED" or "7221" not in (
            folder / "chunks.jsonl"
        ).read_text("utf8"):
            raise AssertionError(k)
        print(k, "source number in reviewed chunks", flush=True)
