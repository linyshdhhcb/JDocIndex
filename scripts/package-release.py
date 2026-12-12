"""Assemble a standalone zip from Maven's runtime list, without modifying jars."""
import argparse
import hashlib
from pathlib import Path
import re
import shutil
import tempfile
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
TARGET = ROOT / "docindex-app/target"
DIST = ROOT / "distribution"
OUT = ROOT / ".build/release"
LOCK = DIST / "runtime.lock"


def sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def assemble(dest, app, update):
    for name in ("bin", "lib", "licenses", "sdk"):
        (dest / name).mkdir()
    for name in ("docindex", "docindex.cmd"):
        script = dest / "bin" / name
        script.write_text((DIST / "bin" / name).read_text(), encoding="utf8",
                          newline="\r\n" if name.endswith(".cmd") else "\n")
        script.chmod(0o755)
    for name in ("Dockerfile", ".dockerignore", "docindex.env.example", "compose.offline.yaml", "smoke-isolated.py", "prepare-onnx.py"):
        shutil.copyfile(DIST / name, dest / name)
    shutil.copytree(ROOT / "examples/consumer", dest / "examples/consumer",
                    ignore=shutil.ignore_patterns("*.class", "target"))
    shutil.copyfile(ROOT / "evaluation/zh.pdf", dest / "examples/zh.pdf")
    shutil.copytree(ROOT / "docs/licenses", dest / "licenses", dirs_exist_ok=True)
    shutil.copyfile(ROOT / "docs/development/p4-release.md", dest / "README.md")
    for doc in ("p4-report.md", "p4-results.json"):
        if (ROOT / "docs/development" / doc).exists():
            shutil.copyfile(ROOT / "docs/development" / doc, dest / doc)
    licenses = dict(row.split("\t") for row in (DIST / "licenses.tsv").read_text(encoding="utf8").splitlines())
    jars = {"dev.docindex:docindex-app:" + app.stem.removeprefix("docindex-app-"): app}
    for line in (TARGET / "runtime.list").read_text(encoding="utf8").splitlines():
        if ":jar:" not in line:
            continue
        entry = re.fullmatch(r"\s*([^:]+):([^:]+):jar:([^:]+):(compile|runtime):(.+?\.jar)(?: -- .*)?\s*", line)
        if not entry:
            raise ValueError(line)
        group, name, version, _, path = entry.groups()
        if "spring" in (group + ":" + name).lower():
            raise ValueError("Spring dependency: " + name)
        jar = Path(path)
        if not jar.is_file():
            raise ValueError(f"Missing {jar}, run package and dependency:list together")
        jars[f"{group}:{name}:{version}"] = jar
    inventory = ["Coordinate\tSHA256\tLicense\tFile"]
    locked = []
    with ZipFile(dest / "sdk/jdocindex-sources.jar", "w", ZIP_DEFLATED) as sources:
        for coord, jar in sorted(jars.items()):
            group, name, _ = coord.split(":")
            digest = sha(jar)
            if group == "dev.docindex":
                license_id = "Project"
                module = ROOT / name
                shutil.copyfile(module / "pom.xml", dest / "sdk" / (name + ".pom"))
                for src in sorted(module.glob("src/main/java/**/*.java")):
                    sources.write(src, src.relative_to(module / "src/main/java"))
            else:
                license_id = licenses[f"{group}:{name}"]
                locked.append(f"{coord}\t{digest}\t{license_id}\n")
            target = dest / "lib" / jar.name
            if target.exists():
                raise ValueError("Duplicate jar name: " + target.name)
            shutil.copyfile(jar, target)
            inventory.append(f"{coord}\t{digest}\t{license_id}\t{jar.name}")
            with ZipFile(target) as z:
                for item in z.namelist():
                    if item.startswith("org/springframework/"):
                        raise ValueError("Spring class in " + jar.name)
                    if re.fullmatch(r"META-INF/(?:LICENSE|NOTICE|THIRD_PARTY_LICENSES)(?:\.\w+)?", item, re.I):
                        (dest / "licenses" / (jar.stem + "-" + item.split("/")[-1])).write_bytes(z.read(item))
                    if item.endswith(".sql") and "/migration/" in item:
                        migrations = dest / "migrations"
                        migrations.mkdir(exist_ok=True)
                        (migrations / Path(item).name).write_bytes(z.read(item))
    if not (dest / "migrations/V10__artifact_retention.sql").exists():
        raise ValueError("Incomplete migration resources")
    if not (dest / "licenses/xberg-1.5.4-THIRD_PARTY_LICENSES.md").exists():
        raise ValueError("Xberg third-party notices missing")
    if update:
        LOCK.write_text("".join(locked), encoding="utf8", newline="\n")
    if LOCK.read_text(encoding="utf8") != "".join(locked):
        raise ValueError("Runtime lock mismatch. Review coordinates, licenses and SHA-256 first.")
    (dest / "dependencies.tsv").write_text("\n".join(inventory) + "\n", encoding="utf8")
    (dest / "SHA256SUMS").write_text("".join(
        f"{sha(p)}  {p.relative_to(dest).as_posix()}\n" for p in sorted(dest.rglob("*")) if p.is_file()
    ), encoding="utf8", newline="\n")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--update-lock", action="store_true")
    args = parser.parse_args()
    app, = [p for p in TARGET.glob("docindex-app-*.jar") if not p.stem.endswith(("-sources", "-javadoc", "-tests"))]
    name = app.stem.replace("docindex-app", "JDocIndex")
    OUT.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=OUT) as temp:
        dest = Path(temp) / name
        dest.mkdir()
        assemble(dest, app, args.update_lock)
        archive = Path(temp) / (name + ".zip")
        with ZipFile(archive, "w", ZIP_DEFLATED, compresslevel=3) as z:
            for file in sorted(dest.rglob("*")):
                if file.is_file():
                    z.write(file, file.relative_to(temp))
                    if file == dest / "bin/docindex":
                        entry = z.filelist[-1]
                        entry.create_system = 3
                        entry.external_attr = 0o100755 << 16
        archive = archive.replace(OUT / archive.name)
        print(archive, sha(archive))


if __name__ == "__main__":
    main()
