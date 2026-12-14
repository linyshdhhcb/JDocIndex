"""Freeze a trusted, self-contained DOCX using the current Windows desktop Word renderer."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

from defusedxml import ElementTree as xml
import pypdfium2
from win32com.client import DispatchEx


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def validate(path):
    with ZipFile(path) as z:
        names = z.namelist()
        if ("word/document.xml" not in names or len(set(names)) != len(names) or len(names) > 10000
                or sum(i.file_size for i in z.infolist()) > 256 << 20):
            raise ValueError("Invalid DOCX package")
        for name in names:
            if any(part in name.lower() for part in ("vbaproject", "/activex/", "/embeddings/")):
                raise ValueError("Active or embedded content")
            if name.lower().endswith((".xml", ".rels")):
                for element in xml.fromstring(z.read(name), forbid_dtd=True).iter():
                    if element.get("TargetMode", "").lower() == "external":
                        raise ValueError("External DOCX relationship")
                    if element.tag.split("}")[-1] in ("instrText", "fldSimple", "altChunk", "object"):
                        raise ValueError("Unsupported Word field or object")


def render(source, pdf):
    word = DispatchEx("Word.Application")
    try:
        word.Visible = False
        word.AutomationSecurity = 3
        word.DisplayAlerts = 0
        doc = word.Documents.Open(str(source), ConfirmConversions=False, ReadOnly=True,
                                  AddToRecentFiles=False, Visible=False, NoEncodingDialog=True)
        try:
            doc.Repaginate()
            pages = doc.ComputeStatistics(2)
            doc.ExportAsFixedFormat(str(pdf), 17, OpenAfterExport=False, IncludeDocProps=False)
            return {"renderer": "Microsoft Word", "version": word.Version, "build": word.Build, "pages": pages}
        finally:
            doc.Close(0)
    finally:
        word.Quit(0)


def process(source, out, cp):
    if out.exists() or source.suffix.lower() != ".docx" or source.stat().st_size > 50 << 20:
        raise ValueError("Expected a DOCX up to 50 MiB and a new output path")
    out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
        base = Path(tmp).resolve()
        local = base / "snapshot.docx"
        shutil.copyfile(source, local)
        validate(local)
        dest = base / "result"
        dest.mkdir()
        pdf = dest / "rendered.pdf"
        original = digest(local)
        evidence = render(local, pdf)
        if digest(local) != original:
            raise ValueError("Source snapshot changed")
        with pypdfium2.PdfDocument(pdf) as document:
            if len(document) != evidence["pages"]:
                raise ValueError("Word and exported page counts differ")
        evidence.update(inputSha256=original, renderedSha256=digest(pdf))
        subprocess.run(["java", "--enable-preview", "-cp", cp, "dev.docindex.app.DocIndexMain",
                        "process", str(pdf), "--out", str(dest)], check=True, timeout=310, capture_output=True)
        folder, = dest.glob("document-*")
        report = folder / "quality-report.json"
        status = json.loads(report.read_bytes())
        if (status["inputSha256"] != evidence["renderedSha256"]
                or status["pdfPageCoverage"]["expectedPages"] != evidence["pages"]):
            raise ValueError("Invalid rendered page provenance")
        evidence.update(artifact=folder.name, reportSha256=digest(report), conclusion=status["conclusion"])
        (dest / "render.json").write_text(json.dumps(evidence, indent=2), encoding="utf8")
        dest.rename(out)
        return evidence


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--classpath", required=True)
    args = parser.parse_args()
    result = process(args.source, args.out, args.classpath)
    print(result["pages"], "pages", result["conclusion"])
    if result["conclusion"] == "FAILED":
        raise SystemExit(1)
