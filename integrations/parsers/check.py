"""Run the configured backend through the real JDocIndex CLI. No model substitutes."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = ROOT / "parsers/docindex-parser-xberg/src/test/resources/fixtures"


def check(command, backend, sample, expected):
    cases = json.loads((ROOT / "benchmarks/evaluation/cases.json").read_bytes())
    case = next((row for row in cases if ROOT / row["file"] == sample), None)
    if case and hashlib.sha256(sample.read_bytes()).hexdigest() != case["sha256"]:
        raise ValueError("Evaluation document changed")
    with tempfile.TemporaryDirectory(prefix="jdi-parser-") as temp:
        output = Path(temp, "out")
        result = subprocess.run([*command, "process", str(sample), "--out", str(output)],
                                check=True, stdout=subprocess.PIPE, encoding="utf8", timeout=int(os.environ.get("DOCINDEX_PARSER_TIMEOUT_SECONDS", "240")) + 60)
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
                        phrase in chunk["text"] and r["pdfPage"] == number
                        and span["start"] <= r["markdownStart"] < r["markdownEnd"] <= span["end"]
                        and phrase in text.encode("utf-16-le")[
                            2 * r["markdownStart"]:2 * r["markdownEnd"]].decode("utf-16-le")
                        for chunk in chunks for r in chunk["sourceRanges"]):
                    raise ValueError("Invalid page attribution")
                if backend == "paddleocr" and number == len(expected):
                    # Ignore layout whitespace, but compare every character, zero and decimal point.
                    truth = "原生文档解析验证额定压力001.50bar"
                    if "".join(content.split()) != truth:
                        raise ValueError("OCR character regression")
                    if not any("额定压力001.50bar" in "".join(chunk["text"].split()) and any(
                            r["pdfPage"] == number and r["markdownStart"] >= span["start"]
                            and r["markdownEnd"] <= span["end"] for r in chunk["sourceRanges"])
                            for chunk in chunks):
                        raise ValueError("Missing OCR evidence in the indexed text")
        print(backend, sample.name, len(chunks), "chunks, review and evidence OK")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", required=True, help="Absolute release lib/* or a complete development classpath")
    args = parser.parse_args()
    name = os.environ["DOCINDEX_PARSER"]
    cli = ["java", "-cp", args.classpath, "dev.docindex.cli.DocIndexMain"]
    if name == "docling":
        check(cli, name, FIXTURES / "p0a-sample.docx", ["原生文档解析验证"])
    elif name in ("paddleocr", "mineru", "mineru-text"):
        check(cli, name, ROOT / "benchmarks/evaluation/zh.pdf", ["额定压力"])
        check(cli, name, FIXTURES / "p1-pdf-mixed.pdf", ["003.50", "额定压力"])
    else:
        parser.error("Select docling, paddleocr, mineru or mineru-text")
