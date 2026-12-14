"""Exercise the slide adapter with an OOXML fixture and optionally a local corpus."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile

from pptx import Presentation
from pptx.chart.data import CategoryChartData
from pptx.enum.chart import XL_CHART_TYPE
from pptx.opc.constants import RELATIONSHIP_TYPE
from pptx.opc.package import Part
from pptx.opc.packuri import PackURI
from pptx.oxml import parse_xml
from pptx.util import Inches


def fixture(path):
    deck = Presentation()
    slide = deck.slides.add_slide(deck.slide_layouts[6])
    slide.notes_slide.notes_text_frame.text = "Private speaker notes"
    data = CategoryChartData()
    data.categories = ["North", "South"]
    data.add_series("Output", (12, 35))
    slide.shapes.add_chart(XL_CHART_TYPE.COLUMN_CLUSTERED, Inches(1), Inches(1), Inches(5), Inches(4), data)
    slide = deck.slides.add_slide(deck.slide_layouts[6])
    slide._element.set("show", "0")
    ns = "http://schemas.openxmlformats.org/drawingml/2006/diagram"
    xml = f"""<dgm:dataModel xmlns:dgm="{ns}" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
    <dgm:ptLst><dgm:pt modelId="1"><dgm:t><a:p><a:r><a:t>Plan 🌍</a:t></a:r></a:p></dgm:t></dgm:pt>
    <dgm:pt modelId="2"><dgm:t><a:p><a:r><a:t>Ship</a:t></a:r></a:p></dgm:t></dgm:pt></dgm:ptLst>
    <dgm:cxnLst><dgm:cxn modelId="3" srcId="1" destId="2" type="parOf"/></dgm:cxnLst></dgm:dataModel>"""
    part = Part(PackURI("/ppt/diagrams/data1.xml"),
                "application/vnd.openxmlformats-officedocument.drawingml.diagramData+xml",
                slide.part.package, xml.encode())
    rid = slide.part.relate_to(part, RELATIONSHIP_TYPE.DIAGRAM_DATA)
    slide.shapes._spTree.append(parse_xml(f"""<p:graphicFrame
        xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
        <a:graphic><a:graphicData uri="{ns}"><dgm:relIds xmlns:dgm="{ns}" r:dm="{rid}"/>
        </a:graphicData></a:graphic></p:graphicFrame>"""))
    deck.save(path)


def check(cp, source, sample=False):
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(["java", "-cp", cp, "dev.docindex.cli.DocIndexMain", "process", str(source.resolve()),
                        "--out", tmp], capture_output=True, check=True, timeout=310)
        folder, = Path(tmp).glob("document-*")
        slides = json.loads((folder / "parsed.json").read_bytes())["pptxSlideCoverage"]["slides"]
        chunks = [json.loads(row) for row in (folder / "chunks.jsonl").read_text("utf8").splitlines()]
        report = json.loads((folder / "quality-report.json").read_bytes())
        original = Presentation(source)
        assert report["conclusion"] == "REVIEW_REQUIRED"
        assert len(slides) == len(original.slides)
        for i, (s, raw) in enumerate(zip(slides, original.slides), 1):
            notes = raw.notes_slide.notes_text_frame if raw.has_notes_slide else None
            assert s["speakerNotes"] == (notes.text if notes else None)
            assert s["number"] == i and s["body"]
            assert any(r["pptxSlide"] == i and s["body"]["start"] <= r["markdownStart"]
                       < r["markdownEnd"] <= s["body"]["end"] for c in chunks for r in c["sourceRanges"])
        if sample:
            text = (folder / "document.md").read_text("utf8")
            assert slides[1]["hidden"] and "Private speaker notes" not in text
            assert all(t in text for t in ("0=North", "1=South", "0=12", "1=35", "Plan 🌍 → Ship"))
        print(len(slides), "slides verified", flush=True)


if __name__ == "__main__":
    args = argparse.ArgumentParser()
    args.add_argument("--classpath", required=True)
    args.add_argument("--corpus", type=Path)
    cfg = args.parse_args()
    if os.environ.get("DOCINDEX_PARSER") != "paddleocr" or not __debug__:
        args.error("Use paddleocr with assertions enabled")
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp, "charts.pptx")
        fixture(path)
        check(cfg.classpath, path, True)
    if cfg.corpus:
        sources = sorted(cfg.corpus.rglob("*.pptx"))
        if not sources:
            args.error("No PPTX inputs")
        for path in sources:
            check(cfg.classpath, path)
