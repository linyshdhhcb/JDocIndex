"""Check reactor ownership, SDK dependencies, CI paths and project documentation."""
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]


def check_modules():
    reactor = ET.parse(ROOT / "pom.xml")
    paths = [node.text for node in reactor.findall(".//{*}modules/{*}module")]
    projects = {}
    owners = {}
    for path in paths:
        folder = ROOT / path
        pom = ET.parse(folder / "pom.xml")
        artifact = pom.findtext("{*}artifactId")
        if artifact in projects:
            raise ValueError(f"Duplicate artifact {artifact} at {path}")
        projects[artifact] = {
            dep.findtext("{*}artifactId")
            for dep in pom.findall("{*}dependencies/{*}dependency")
            if dep.findtext("{*}scope") != "test"
        }
        if pom.findtext("{*}packaging") == "pom":
            continue
        parent = pom.findtext("{*}parent/{*}relativePath", "../pom.xml")
        if (folder / parent).resolve() != ROOT / "pom.xml":
            raise ValueError(f"Wrong parent at {path}")
        src = folder / "src/main/java"
        if not (src / "module-info.java").is_file():
            raise ValueError(f"Missing JPMS descriptor at {path}")
        for file in src.rglob("*.java"):
            if file.name == "module-info.java":
                continue
            pkg = file.parent.relative_to(src).as_posix()
            owner = owners.setdefault(pkg, artifact)
            if owner != artifact:
                raise ValueError(f"Split package {pkg} in {owner} and {artifact}")
    for group in ("apps", "modules", "parsers", "providers", "storage"):
        for pom in (ROOT / group).glob("*/pom.xml"):
            if pom.parent.relative_to(ROOT).as_posix() not in paths:
                raise ValueError(f"Unregistered project {pom}")
    visited = set()
    pending = ["docindex-task-sdk"]
    while pending:
        name = pending.pop()
        if name in visited:
            continue
        visited.add(name)
        pending.extend(projects.get(name, ()))
    forbidden = {name for name in visited if name.startswith("docindex-vector-")}
    forbidden.update(visited.intersection({"docindex-app", "docindex-cli", "docindex-server",
                                           "docindex-worker", "docindex-store-postgres", "swagger-ui"}))
    if forbidden:
        raise ValueError(f"Embedded SDK pulls in {sorted(forbidden)}")
    return len(paths)


def check_paths():
    names = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT).decode().split("\0")
    files = set(names)
    for name in names:
        path = ROOT / name
        if name.startswith(".github/workflows/") and name.endswith((".yml", ".yaml")):
            for script in re.findall(r"scripts/[\w./-]+\.(?:py|ps1|yaml)", path.read_text("utf8")):
                if script not in files:
                    raise ValueError(f"Missing tracked script {script} in {name}")
        if name.endswith(".md"):
            for href in re.findall(r"\]\(([^)\n]+)\)", path.read_text("utf8")):
                target = href.partition("#")[0]
                if target and "://" not in target and not target.startswith("mailto:"):
                    if not (path.parent / target).exists():
                        raise ValueError(f"Missing link {target} in {name}")


if __name__ == "__main__":
    count = check_modules()
    check_paths()
    print(f"Verified {count} Maven projects, package ownership, SDK boundary, workflows and Markdown links.")
