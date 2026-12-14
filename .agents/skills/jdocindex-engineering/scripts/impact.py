"""Read-only JDocIndex impact map. Only literal reactor dependencies are resolved."""
import argparse
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[4]


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT).decode("utf-8", "surrogateescape")


def reactor(root):
    modules = {}
    dependencies = {}
    for entry in ET.parse(root / "pom.xml").iterfind(".//{*}modules/{*}module"):
        folder = entry.text.strip()
        pom = ET.parse(root / folder / "pom.xml")
        artifact = pom.findtext("{*}artifactId")
        modules[folder] = artifact
        dependencies[artifact] = {
            dep.findtext("{*}artifactId")
            for dep in pom.iterfind(".//{*}dependencies/{*}dependency")
            if dep.findtext("{*}groupId") in ("dev.docindex", "${project.groupId}")
        }
    return modules, dependencies


def affected(direct, dependencies):
    result = set(direct)
    while True:
        added = {name for name, deps in dependencies.items() if deps & result} - result
        if not added:
            return result
        result.update(added)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--base", help="Compare the working tree with the merge base of HEAD and this ref")
    mode.add_argument("--all", action="store_true", help="Show all root Maven modules")
    args = parser.parse_args()
    modules, dependencies = reactor(ROOT)
    if args.all:
        for path, name in sorted(modules.items()):
            print(path, "->", ", ".join(sorted(dependencies[name] & dependencies.keys())) or "-")
        return
    base = "HEAD"
    if args.base:
        ref = git("rev-parse", "--verify", "--end-of-options", args.base + "^{commit}").strip()
        base = git("merge-base", "HEAD", ref).strip()
    changed = set(git("diff", "--no-renames", "--name-only", "-z", base, "--").split("\0"))
    changed.update(git("ls-files", "--others", "--exclude-standard", "-z").split("\0"))
    changed.discard("")
    direct = set()
    other = set()
    for path in changed:
        if path == "pom.xml" or path.startswith(".mvn/"):
            direct.update(modules.values())
        elif folder := next((m for m in modules if path.startswith(m + "/")), None):
            direct.add(modules[folder])
        else:
            other.add(path.split("/")[0])
    print("Direct:", ", ".join(sorted(direct)) or "-")
    print("Downstream:", ", ".join(sorted(affected(direct, dependencies) - direct)) or "-")
    print("Review separately (outside reactor):", ", ".join(sorted(other)) or "-")
    print("Includes optional profiles. Confirm runtime wiring and independent consumers manually.")


if __name__ == "__main__":
    main()
