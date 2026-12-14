"""Compare raw workbook geometry to CLI exports. Log no paths or cell contents."""
import json
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory

from openpyxl import load_workbook


def check(cp, path):
    wb = load_workbook(path, data_only=False)
    try:
        source = wb.worksheets[0]
        merges = {str(r) for r in source.merged_cells.ranges}
        if not merges:
            return None
        labels = {cell.coordinate: cell.value for row in source.iter_rows(max_row=10, max_col=40)
                  for cell in row if isinstance(cell.value, str) and cell.data_type != "f"
                  and re.search("单位|千克|万元|公斤|吨|kg|小时|元/", cell.value)}
        if not labels:
            return None
        for area in source.merged_cells.ranges:
            if area.min_row > 10 or area.max_col > 40:
                continue
            for row in source.iter_rows(min_row=area.min_row, max_row=area.max_row + 1,
                                        min_col=area.min_col, max_col=area.max_col):
                for cell in row:
                    if isinstance(cell.value, str) and cell.data_type != "f":
                        labels[cell.coordinate] = cell.value
    finally:
        wb.close()
    with TemporaryDirectory() as tmp:
        result = subprocess.run(["java", "--enable-native-access=ALL-UNNAMED", "-cp", cp,
                                 "dev.docindex.cli.DocIndexMain", "process", str(path.resolve()), "--out", tmp],
                                capture_output=True, timeout=300)
        if result.returncode:
            raise ValueError("CLI workbook processing failed")
        export, = Path(tmp).glob("document-*/parsed.json")
        evidence = json.loads(export.read_bytes())["xlsxSheets"][0]["evidence"]
        if set(evidence["mergedRanges"]) != merges or evidence["aligned"]:
            raise ValueError("merge geometry or alignment mismatch")
        by_address = {c["address"]: c for c in evidence["cells"]}
        for key, value in labels.items():
            cell = by_address.get(key, {})
            if value not in (cell.get("display"), cell.get("raw")):
                raise ValueError("text or unit changed at " + key)
        return len(merges), len(labels)


if __name__ == "__main__":
    files = sorted(Path(sys.argv[2]).rglob("*.xlsx"), key=lambda p: (p.stat().st_size, p.as_posix()))
    passed = 0
    for file in files:
        counts = check(sys.argv[1], file)
        if counts:
            print("verified merged ranges and labels", *counts, flush=True)
            passed += 1
            if passed == 3:
                break
    if not passed:
        raise SystemExit("No applicable workbook")
