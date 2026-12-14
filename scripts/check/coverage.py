"""Check JaCoCo module counters and changed executable lines in covered packages."""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

# Reports use one fresh reactor execution file so cross-module SDK calls count.
floors = {"modules/docindex-core": (75, 58),
          "providers/docindex-embedding-ollama": (70, 50),
          "modules/docindex-task-sdk": (45, 25),
          "modules/docindex-rag": (75, 60), "modules/docindex-rag-adapters": (70, 55),
          "apps/docindex-server": (25, 18),
          "modules/docindex-api": (55, 35), "modules/docindex-task-api": (50, 30),
          "modules/docindex-task-jdbc": (55, 35), "modules/docindex-rag-jdbc": (25, 15),
          "modules/docindex-http-json": (30, 20),
          "parsers/docindex-parser-xberg": (40, 25),
          "parsers/docindex-parser-office": (60, 40),
          "parsers/docindex-pdf-evidence": (25, 15),
          "storage/docindex-store-postgres": (40, 25),
          "apps/docindex-app": (30, 20),
          "apps/docindex-job-dbscheduler": (35, 20)}
# Every compiled module contributes to changed-line coverage, even optional backends.
for folder in ("modules", "providers", "storage", "apps", "parsers", "integrations"):
    for module in Path(folder).glob("*/target/classes/module-info.class"):
        floors.setdefault(module.parents[2].as_posix(), ())
errors = []
covered = executable = 0
for name, limits in floors.items():
    path = Path(name) / "target/site/jacoco/jacoco.xml"
    if not path.is_file():
        errors.append("Missing reactor coverage for " + name)
        continue
    report = ET.parse(path)
    for kind, floor in zip(("LINE", "BRANCH"), limits):
        metric = report.find(f"counter[@type='{kind}']")
        count = int(metric.get("covered"))
        total = count + int(metric.get("missed"))
        if not total or count * 100 < floor * total:
            errors.append(f"{name} {kind} below {floor}%")
        print(name, kind, count, "/", total)
    if len(sys.argv) < 2:
        continue
    changes = subprocess.check_output(["git", "diff", "--no-renames", "--unified=0", sys.argv[1],
                                       "--", name + "/src/main/java"], text=True, encoding="utf8")
    lines = {}
    for pkg in report.findall("package"):
        for src in pkg.findall("sourcefile"):
            key = f"{name}/src/main/java/{pkg.get('name')}/{src.get('name')}"
            lines[key] = {int(x.get("nr")): int(x.get("ci")) > 0 for x in src.findall("line")}
    current = None
    for row in changes.splitlines():
        if row.startswith("+++ b/"):
            current = row[6:]
        chunk = re.match(r"@@ -[0-9,]+ [+]([0-9]+)(?:,([0-9]+))? @@", row)
        if not chunk or not current or current.endswith(("module-info.java", "package-info.java")):
            continue
        start, size = int(chunk[1]), int(chunk[2] or 1)
        if size and current.endswith(".java") and current not in lines:
            errors.append("Missing coverage for " + current)
        for number in range(start, start + size):
            if number in lines.get(current, {}):
                executable += 1
                covered += lines[current][number]
if executable:
    print("Changed lines", covered, "/", executable)
    if covered * 100 < 50 * executable:
        errors.append("Changed executable line coverage below 50%")
if errors:
    sys.exit("; ".join(errors))
