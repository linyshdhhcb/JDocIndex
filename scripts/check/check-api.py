"""Compare compiled Java contracts, including nested public types. Requires JDK 25."""
import subprocess
import sys
from pathlib import Path

baseline = Path("docs/development/public-api.txt")
members = set()
for name in ("api", "task-api", "rag", "task-sdk"):
    root = Path("modules/docindex-" + name + "/target/classes")
    classes = sorted(str(p.relative_to(root))[:-6].replace(chr(92), ".").replace("/", ".")
                     for p in root.rglob("*.class") if "-" not in p.name)
    if not classes:
        sys.exit("Compile first: " + name)
    module = subprocess.check_output(["javap", str(root / "module-info.class")], text=True)
    for declaration in module.splitlines():
        if declaration.startswith(("  exports ", "  requires transitive ")) and declaration.endswith(";"):
            members.add(name + " :: " + declaration.strip())
    output = subprocess.check_output(["javap", "-classpath", str(root), "-protected", "-s", *classes], text=True)
    owner = None
    for line in output.splitlines():
        if line.endswith("{"):
            owner = line if line.startswith("public ") else None
            if owner:
                members.add(owner)
        elif owner and line.startswith(("  public ", "  protected ")):
            signature = owner.split("{")[0].strip() + " :: " + line.strip()
            members.add(signature)
        elif owner and line.strip().startswith("descriptor:"):
            members.add(signature + " " + line.strip())
if "--write" in sys.argv:
    baseline.write_text("\n".join(sorted(members)) + "\n", encoding="utf8")
expected = set(baseline.read_text("utf8").splitlines())
if "--negative" in sys.argv:
    members.remove(next(x for x in expected if "descriptor:" in x))
missing = expected - members
if not expected or missing:
    sys.exit("API removal: " + str(sorted(missing)[:5]))
print(len(expected), "API declarations retained")
