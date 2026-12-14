"""Run reviewed phone and shadow samples locally. Supply the files described in README.md."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile


def process(cp, path):
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(["java", "-cp", cp, "dev.docindex.cli.DocIndexMain", "process",
                        str(path.resolve()), "--out", tmp], check=True, capture_output=True, timeout=310)
        folder, = Path(tmp).glob("document-*")
        report = json.loads((folder / "quality-report.json").read_bytes())
        chunks = [json.loads(row) for row in (folder / "chunks.jsonl").read_text("utf8").splitlines()]
        if report["conclusion"] != "REVIEW_REQUIRED" or not chunks:
            raise ValueError("Expected reviewed image evidence")
        return " ".join(chunk["text"] for chunk in chunks)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("samples", type=Path)
    parser.add_argument("--classpath", required=True)
    args = parser.parse_args()
    if os.environ["DOCINDEX_PARSER"] != "paddleocr-photo":
        parser.error("Select paddleocr-photo")
    for name, words in [("shadow0.bmp", ()), ("shadow1.bmp", ()),
                        ("demo0.jpg", ("248", "gravy")), ("demo1.jpg", ("249", "friedchicken"))]:
        text = "".join(process(args.classpath, args.samples / name).lower().split())
        if not all(word in text for word in words):
            raise ValueError("Missing expected page or heading")
        print(name, len(text), "non-space characters in chunks")
