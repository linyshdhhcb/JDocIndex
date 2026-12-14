"""Read-only local corpus check. Print counts only, never content or filenames."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").digest()


def verify(command, path, root):
    before = digest(path)
    try:
        run = subprocess.run([*command, "process", str(path), "--out", str(root)], cwd=root,
                             capture_output=True, timeout=300, encoding="utf8", errors="replace")
        if run.returncode:
            return "failed", 0, 0
        folder = Path(run.stdout.strip().splitlines()[-1]).resolve()
        if not folder.is_relative_to(root):
            raise ValueError("Unexpected output location")
        report = json.loads((folder / "quality-report.json").read_bytes())
        if report["inputSha256"] != before.hex():
            raise ValueError("Snapshot mismatch")
        markdown = (folder / "document.md").read_bytes().decode("utf8")
        if (os.getenv("DOCINDEX_DIRECT_UTF8") == "true" and path.suffix.lower() in (".txt", ".md")
                and path.stat().st_size <= 1_048_576 and os.getenv("DOCINDEX_PARSER", "xberg") == "xberg"):
            if markdown != path.read_bytes().decode("utf-8-sig"):
                raise ValueError("Text fidelity mismatch")
        data = markdown.encode("utf-16-le")
        chunks = [json.loads(line) for line in (folder / "chunks.jsonl").read_bytes().splitlines()]
        if not data or not chunks or any(not c["text"].strip() for c in chunks):
            return "empty", 0, 0
        pages = {}
        if path.suffix.lower() == ".pdf":
            coverage = report.get("pdfPageCoverage")
            if not coverage or len(coverage["pages"]) != coverage["expectedPages"]:
                return "incomplete", 0, 0
            for page in coverage["pages"]:
                span = page["markdownRange"]
                if span:
                    pages[page["number"]] = (span["start"], span["end"])
        for chunk in chunks:
            for span in chunk["sourceRanges"]:
                a, b = span["markdownStart"], span["markdownEnd"]
                if not 0 <= a < b <= len(data) // 2:
                    raise ValueError("Invalid Markdown range")
                data[a*2:b*2].decode("utf-16-le")
                if pages:
                    low, high = pages[span["pdfPage"]]
                    if not low <= a < b <= high:
                        raise ValueError("Page mismatch")
        conclusion = report["conclusion"]
        if conclusion == "FAILED":
            import re
            codes = [v for v in report["warnings"] if isinstance(v, str) and re.fullmatch("[A-Z_]+", v)]
            print("quality_codes", ",".join(codes), flush=True)
        return conclusion, len(chunks), len(pages)
    finally:
        if digest(path) != before:
            raise RuntimeError("Input modified")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", required=True, help="Absolute JDocIndex classpath")
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--suffix", choices=["pdf", "docx", "pptx", "xlsx", "txt", "md", "csv"], required=True)
    args = parser.parse_args()
    root = args.root.resolve(strict=True)
    files = sorted(p for p in root.rglob("*") if p.suffix.lower() == "." + args.suffix
                   and p.is_file() and not p.is_symlink() and p.resolve().is_relative_to(root))
    if not files:
        parser.error("No matching files")
    failures = 0
    durations = []
    for i, path in enumerate(files, 1):
        start = time.monotonic()
        with tempfile.TemporaryDirectory(prefix="jdi-eval-") as tmp:
            try:
                state, chunks, pages = verify(["java", "-cp", args.classpath, "dev.docindex.cli.DocIndexMain"],
                                              path, Path(tmp).resolve())
            except (ValueError, KeyError, subprocess.TimeoutExpired) as error:
                state, chunks, pages = type(error).__name__, 0, 0
            failures += int(not chunks or state == "FAILED")
            durations.append(time.monotonic() - start)
            print(i, state, chunks, pages, round(durations[-1], 2), flush=True)
    import statistics
    print(os.getenv("DOCINDEX_PARSER", "xberg"), args.suffix, len(files), "failures", failures,
          "median_seconds", round(statistics.median(durations), 3))
    return int(failures != 0)


if __name__ == "__main__":
    raise SystemExit(main())
