"""Build DOCINDEX_PDF_EXCLUSIONS from reviewed parsed.json block ordinals."""
import argparse
import hashlib
import json
from pathlib import Path


def token(doc, block, reason):
    key = ":".join(map(str, (doc["input"]["sha256"], block["pdfPage"], block["ordinal"],
                             block["markdownStart"], block["markdownEnd"], block["rawContent"])))
    return reason + ":" + hashlib.sha256(key.encode()).hexdigest()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("parsed", type=Path)
    parser.add_argument("selections", nargs="+", help="HEADER:0 FOOTER:8 WATERMARK:4 TOC:12")
    args = parser.parse_args()
    doc = json.loads(args.parsed.read_bytes())
    ids = {}
    for selection in args.selections:
        reason, _, number = selection.partition(":")
        if reason not in ("HEADER", "FOOTER", "WATERMARK", "TOC") or not number.isdecimal():
            parser.error("Expected reason and zero-based block ordinal")
        ordinal = int(number)
        if ordinal >= len(doc["blocks"]) or ordinal in ids:
            parser.error("Unknown or duplicate ordinal")
        block = doc["blocks"][ordinal]
        if (block["ordinal"] != ordinal or not block["pdfPage"]
                or block["kind"] not in ("PARAGRAPH", "LIST", "HEADING")):
            parser.error("Expected a mapped PDF paragraph, list or heading")
        ids[ordinal] = token(doc, block, reason)
    print(",".join(ids.values()))
