"""Run a mixed digital and image-only PDF through H2 worker, approval and retrieval."""
import json
import subprocess
import sys
import tempfile
from pathlib import Path

import pymupdf


def sample(path, blank=False):
    with pymupdf.open() as pdf, pymupdf.open() as scan:
        pdf.new_page().insert_text((60, 70), "Pressure 001.50 bar", fontsize=18)
        page = scan.new_page(width=450, height=170)
        page.insert_text((30, 90), "CODE 8427", fontsize=38)
        bitmap = page.get_pixmap(matrix=pymupdf.Matrix(2, 2))
        image = pdf.new_page(width=450, height=170)
        if blank:
            # A truly empty page is positively verified by PDFBox. Use visible non-text ink.
            image.draw_circle((200, 80), 40, fill=(0, 0, 0))
        else:
            image.insert_image(image.rect, pixmap=bitmap)
        pdf.new_page().insert_text((60, 70), "Final section", fontsize=18)
        pdf.save(path)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as directory:
        sample(Path(directory, "sample.pdf"))
        if len(sys.argv) > 2 and sys.argv[2] == "--blank":
            sample(Path(directory, "sample.pdf"), blank=True)
        import os
        command = ["java", "-cp", sys.argv[1], str(Path(__file__).with_name("RecoveryJob.java"))]
        if os.environ.get("JDI_CHECK_PAGE_CACHE") == "1":
            cache = Path(directory, "private")
            cache.mkdir()
            before = None
            for name in ("first", "second"):
                dest = Path(directory, name)
                dest.mkdir()
                (dest / "sample.pdf").write_bytes(Path(directory, "sample.pdf").read_bytes())
                subprocess.run([*command, str(dest)], check=True, timeout=360,
                               env=dict(os.environ, DOCINDEX_PDF_CACHE_DIR=str(cache)))
                page, = cache.glob("*.page")
                stamp = page.stat().st_mtime_ns
                if before is not None and before != stamp:
                    raise ValueError("second worker rewrote cached page")
                before = stamp
        else:
            subprocess.run([*command, directory, *sys.argv[2:3]], check=True, timeout=360)
    if len(sys.argv) > 2 and sys.argv[2] != "--blank":
        for path in sorted(Path(sys.argv[2]).rglob("*.pdf")):
            with tempfile.TemporaryDirectory() as directory, pymupdf.open(path) as doc:
                p = subprocess.run(["java", "-cp", sys.argv[1], "dev.docindex.cli.DocIndexMain", "process",
                                    str(path.resolve()), "--out", directory], capture_output=True, timeout=300)
                if p.returncode:
                    raise ValueError("real PDF process failed")
                report, = Path(directory).glob("document-*/quality-report.json")
                data = json.loads(report.read_bytes())
                pages = data["pdfPageCoverage"]["pages"]
                if len(pages) != len(doc) or any(p["number"] != i for i, p in enumerate(pages, 1)):
                    raise ValueError("page provenance mismatch")
                if all(page.get_text().strip() for page in doc) and any(
                        w["source"] in ("pdf-recover", "xberg-local") for w in data["diagnostics"]["warnings"]):
                    raise ValueError("unexpected OCR retry")
                print(len(pages), "pages", data["conclusion"], flush=True)
