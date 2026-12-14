"""Compare compiled Java contracts, including nested public types. Requires JDK 25."""
import subprocess
import sys
from pathlib import Path

baseline = Path("docs/development/public-api.txt")
members = set()
for name in ("api", "core", "http-json", "task-api", "task-jdbc", "rag", "rag-jdbc", "rag-adapters", "task-sdk", "jdocindex-sdk"):
    artifact = name if name == "jdocindex-sdk" else "docindex-" + name
    root = Path("modules", artifact, "target/classes")
    classes = sorted(str(p.relative_to(root))[:-6].replace(chr(92), ".").replace("/", ".")
                     for p in root.rglob("*.class") if "-" not in p.name)
    if not classes:
        sys.exit("Compile first: " + name)
    module = subprocess.check_output(["javap", str(root / "module-info.class")], text=True)
    for declaration in module.splitlines():
        if declaration.startswith(("  exports ", "  requires transitive ")) and declaration.endswith(";"):
            members.add(name + " :: " + declaration.strip())
    exports = {line.split()[1].rstrip(";") for line in module.splitlines()
               if line.startswith("  exports ") and len(line.split()) == 2}
    classes = [c for c in classes if c.rpartition(".")[0] in exports]
    if not classes:
        sys.exit("No public exports: " + name)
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
    verbose = subprocess.check_output(["javap", "-classpath", str(root), "-protected", "-v", *classes],
                                      encoding="utf8", errors="replace")
    owner = member = None
    for line in verbose.splitlines():
        if line.startswith("Classfile "):
            owner = member = None
        elif line.startswith("public "):
            owner = line.strip()
        elif line.startswith(("  public ", "  protected ")):
            member = line.strip()
        elif line == "}":
            member = None
        elif owner and line.strip() == "Deprecated: true":
            members.add(owner + " :: deprecated " + (member or "<type>"))
if "--write" in sys.argv:
    baseline.write_text("\n".join(sorted(members)) + "\n", encoding="utf8", newline="\n")
expected = set(baseline.read_text("utf8").splitlines())
if "--negative" in sys.argv:
    members.remove(next(x for x in expected if "descriptor:" in x))
if "--negative-add" in sys.argv:
    members.add("unreviewed public addition")
if "--negative-deprecation" in sys.argv:
    members.add("example :: deprecated <type>")
missing = expected - members
added = members - expected
if added:
    sys.exit("Review API additions or deprecations: " + str(sorted(added)[:5]))
if not expected or missing:
    sys.exit("API removal: " + str(sorted(missing)[:5]))
print(len(expected), "API declarations retained")
