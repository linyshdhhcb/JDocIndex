"""Run the configured backend through the real JDocIndex CLI. No model substitutes."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = ROOT / "docindex-parser-xberg/src/test/resources/fixtures"


def check(command, backend, sample, expected):
    with tempfile.TemporaryDirectory(prefix="jdi-parser-") as temp:
        output = Path(temp, "out")
        result = subprocess.run([*command, "process", str(sample), "--out", str(output)],
                                check=True, stdout=subprocess.PIPE, encoding="utf8", timeout=160)
        folder = Path(result.stdout.strip().splitlines()[-1])
        if not folder.resolve().is_relative_to(output.resolve()):
            raise ValueError("Unexpected CLI output directory")
        text = (folder / "document.md").read_text(encoding="utf8")
        chunks = [json.loads(row) for row in (folder / "chunks.jsonl").read_text(encoding="utf8").splitlines()]
        report = json.loads((folder / "quality-report.json").read_bytes())
        if report["conclusion"] != "REVIEW_REQUIRED" or not chunks:
            raise ValueError("Expected manual review and at least one chunk")
        for number, phrase in enumerate(expected, 1):
            if phrase not in text or not any(phrase in chunk["text"] for chunk in chunks):
                raise ValueError("Missing source phrase on page " + str(number))
            if sample.suffix == ".pdf":
                page = report["pdfPageCoverage"]["pages"][number - 1]
                span = page["markdownRange"]
                content = text.encode("utf-16-le")[2 * span["start"]:2 * span["end"]].decode("utf-16-le")
                if page["number"] != number or phrase not in content or not any(
                        r["pdfPage"] == number for chunk in chunks for r in chunk["sourceRanges"]):
                    raise ValueError("Invalid page attribution")
        print(backend, sample.name, len(chunks), "chunks, review and evidence OK")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", required=True, help="Absolute release lib/* or a complete development classpath")
    args = parser.parse_args()
    name = os.environ["DOCINDEX_PARSER"]
    cli = ["java", "-cp", args.classpath, "dev.docindex.app.DocIndexMain"]
    if name == "docling":
        check(cli, name, FIXTURES / "p0a-sample.docx", ["原生文档解析验证"])
    elif name in ("paddleocr", "mineru"):
        check(cli, name, ROOT / "evaluation/zh.pdf", ["额定压力"])
        check(cli, name, FIXTURES / "p1-pdf-mixed.pdf", ["003.50", "额定压力"])
    else:
        parser.error("Select docling, paddleocr or mineru")
