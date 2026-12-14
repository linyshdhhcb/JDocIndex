"""Offline checks for process exports and page-scoped PDF recovery."""
from collections import Counter
from hashlib import sha256
import json
from pathlib import Path
import sys


def validate(folder):
    doc = json.loads((folder / "parsed.json").read_bytes())
    if doc["schemaVersion"] not in (1, 2):
        raise ValueError("unsupported schema")
    size = len((folder / "document.md").read_bytes().decode().encode("utf-16-le")) // 2
    end = 0
    for i, b in enumerate(doc["blocks"]):
        if b["ordinal"] != i or not end <= b["markdownStart"] < b["markdownEnd"] <= size:
            raise ValueError("invalid block")
        end = b["markdownEnd"]
    with (folder / "chunks.jsonl").open(encoding="utf8") as stream:
        for i, line in enumerate(stream):
            c = json.loads(line)
            if c["ordinal"] != i or not c["sourceRanges"] or not c["text"].strip():
                raise ValueError("missing evidence")
            if sha256(c["embeddingInput"].encode()).hexdigest() != c["embeddingInputSha256"]:
                raise ValueError("invalid embedding digest")
            for ref in c["sourceRanges"]:
                n = ref["blockOrdinal"]
                if not 0 <= n < len(doc["blocks"]):
                    raise ValueError("unknown block")
                b = doc["blocks"][n]
                if not b["markdownStart"] <= ref["markdownStart"] < ref["markdownEnd"] <= b["markdownEnd"] or any(
                        b.get(k) != ref.get(k) for k in ("pdfPage", "pptxSlide", "docxPageHint")):
                    raise ValueError("invalid source")
    return doc


def changes(old, new):
    return {k: "added" if k not in old else "deleted" if k not in new else
            "unchanged" if old[k] == new[k] else "changed" for k in old.keys() | new.keys()}


def recover_pdf(path, pages, fallback):
    """The fallback receives a 1-based page number. Never replace successful pages."""
    import pymupdf
    result, routes = dict(pages), {}
    with pymupdf.open(path) as pdf:
        if pdf.is_encrypted or not set(result) <= set(range(1, len(pdf) + 1)):
            raise ValueError("invalid pages")
        for i, page in enumerate(pdf, 1):
            if result.get(i, "").strip():
                continue
            text = page.get_text(sort=True).strip()
            if text:
                routes[i] = "missing:embedded"
            else:
                routes[i] = "empty-layer:fallback"
                text = fallback(page, i)
            if not text.strip():
                raise ValueError(f"missing page {i}")
            result[i] = text
    return dict(sorted(result.items())), routes


def measure(pages, expected, cells, order):
    text = " ".join(pages[i] for i in sorted(pages))
    labels = Counter("".join(expected.values()))
    if not labels:
        raise ValueError("missing labels")
    cursor = matched = 0
    for word in order:
        offset = text.find(word, cursor)
        if offset >= 0:
            matched += 1
            cursor = offset + len(word)
    return dict(character_recall=(labels & Counter(text)).total() / labels.total(),
                cell_recall=sum(c in text for c in cells) / len(cells) if cells else None,
                ordered_fraction=matched / len(order) if order else None,
                missing_pages=sum(not pages.get(i, "").strip() for i in expected))


if __name__ == "__main__":
    print(len(validate(Path(sys.argv[1]))["blocks"]), "validated blocks")
