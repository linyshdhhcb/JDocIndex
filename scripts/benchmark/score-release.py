"""Check recorded evidence against the fixed release manifest."""
import argparse
import json
from pathlib import Path


def read(file):
    return json.loads(file.read_text(encoding="utf8"))


def norm(text):
    return "".join(text.split())


def ordered(document, facts):
    for marker in facts:
        _, match, document = document.partition(norm(marker))
        if not match:
            return False
    return True


def locates(case, source, encoded):
    first = source["markdownStart"]
    last = source["markdownEnd"]
    if not 0 <= first < last <= len(encoded) // 2:
        return False
    if norm(case["answer"]) not in norm(encoded[first * 2:last * 2].decode("utf-16-le")):
        return False
    if case["location"] == "markdown":
        return True
    key, value = case["location"].split("=")
    actual = source.get(key)
    if key == "xlsxSheet" and actual:
        actual = actual["position"]
    return actual == int(value)


def coverage(name, report):
    if report["diagnostics"]["ocrFailureCount"]:
        return False
    if name.endswith(".pdf"):
        pages = report["pdfPageCoverage"]["pages"]
        expected = {"p1-pdf-mixed.pdf": 2, "p1-pdf-blank.pdf": 3}.get(name, 1)
        return len(pages) == expected and all(
            p["number"] == i and p["state"] == ("PROCESSED_EMPTY_CONFIRMED"
                if expected == 3 and i == 2 else "PROCESSED_NONEMPTY")
            for i, p in enumerate(pages, 1))
    if name.endswith(".pptx"):
        slides = report["pptxSlideCoverage"]
        return slides["sourceOrderVerified"] and len(slides["slides"]) == 3 and all(
            s["body"] or s["emptyBodyConfirmed"] for s in slides["slides"])
    if name.endswith(".xlsx"):
        sheets = report["xlsxSheets"]
        return len(sheets) == (3 if name == "p1-sheets-empty.xlsx" else 1) and all(
            s["body"] or s["empty"] for s in sheets)
    return report["chunks"]["count"] > 0


def assess(case, row, folder, data):
    name = row["name"]
    result = {key: row[key] for key in ("name", "status", "error", "elapsedMs")}
    result["group"] = case["group"]
    if case["group"] == "reject":
        result["pass"] = row["status"] == "FAILED" and row["error"] == (
            "DOCUMENT_PARSE_FAILED" if name == "broken.pdf" else "PDF_PASSWORD_REQUIRED")
        return result
    if row["status"] != "PUBLISHED":
        result["pass"] = False
        return result
    artifact = data / "artifacts" / row["artifact"]
    report = read(artifact / "quality-report.json")
    if report["inputSha256"] != case["sha256"]:
        raise ValueError("Unexpected report")
    document = (artifact / "document.md").read_bytes().decode("utf8")
    encoded = document.encode("utf-16-le")
    chunks = [json.loads(line) for line in (artifact / "chunks.jsonl").read_text(encoding="utf8").splitlines()]
    hits = read(folder / (name + ".json"))

    def correct(text, sources):
        return norm(case["answer"]) in norm(text) and any(locates(case, x, encoded) for x in sources)

    result["facts"] = all(norm(part) in norm(document) for part in case["order"])
    result["order"] = ordered(norm(document), case["order"])
    result["located"] = any(correct(c["text"], c["sourceRanges"]) for c in chunks)
    result["coverage"] = coverage(name, report)
    result["rank"] = next((rank for rank, hit in enumerate(hits, 1)
                           if hit["sourceKey"] == name and correct(hit["content"], hit["provenance"]["sourceRanges"])), None)
    result["pass"] = all(result[k] for k in ("facts", "order", "located", "coverage", "rank"))
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("folder", type=Path)
    parser.add_argument("data", type=Path)
    args = parser.parse_args()
    cases = read(Path(__file__).resolve().parents[2] / "benchmarks/evaluation/cases.json")
    rows = read(args.folder / "jobs.json")
    if [Path(c["file"]).name for c in cases] != [row["name"] for row in rows]:
        raise ValueError("Incomplete evaluation")
    results = [assess(c, r, args.folder, args.data) for c, r in zip(cases, rows)]
    report = {"model": read(args.folder / "model.json"), "peak": read(args.folder / "peak.json"), "cases": results}
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
