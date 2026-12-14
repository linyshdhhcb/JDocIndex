"""Run reviewed phone and shadow samples locally. Supply the files described in README.md."""
import argparse
import hashlib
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
    # Water-Filling rect_1, section 3.3 reads "Interactive parallel retexturing".
    # Pin both the OCR input and the separate label reference, never OCR the latter.
    for name, digest in (("shadow0.bmp", "e19af7ddae9637ea865093c48dc6506c6227f250a892f07633bfdbb18e35fe2d"),
                         ("truth0.bmp", "019d57a8a24556d8d890ea25235848af946fc2d49e13291d68ab0dcf92e0f08e")):
        if hashlib.sha256((args.samples / name).read_bytes()).hexdigest() != digest:
            raise ValueError(f"Unexpected reference file {name}")
    hits = 0
    for name, words in [("shadow0.bmp", ("texture", "retexturing")), ("shadow1.bmp", ("reconstruction", "views")),
                        ("demo0.jpg", ("248", "gravy")), ("demo1.jpg", ("249", "friedchicken"))]:
        text = "".join(process(args.classpath, args.samples / name).lower().split())
        matched = sum(word in text for word in words)
        hits += matched
        print(name, matched, "/", len(words), "reference tokens", flush=True)
        if matched != len(words):
            raise ValueError((name, [w for w in words if w not in text]))
        print(name, len(text), "non-space characters in chunks", flush=True)
    print("Reference tokens", hits, "/ 8")
    if hits != 8:
        raise ValueError("Photo reference recall regressed")
