"""Build a universal distribution or derive platform ZIPs from the same locked inputs."""
import argparse
import hashlib
import json
import subprocess
import sys
from pathlib import Path
import re
import shutil
import tempfile
from xml.etree import ElementTree as ET
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[2]
TARGET = ROOT / "apps/docindex-app/target"
DIST = ROOT / "distribution"
OUT = ROOT / ".build/release"
LOCK = DIST / "runtime.lock"


def sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


PLATFORMS = {
    "windows-x64": "windows-x86_64/xberg_ffi.dll",
    "linux-x64": "linux-x86_64/libxberg_ffi.so",
    "linux-arm64": "linux-aarch64/libxberg_ffi.so",
    "macos-arm64": "macos-arm64/libxberg_ffi.dylib",
}


def slim_jar(source, target, platform):
    native = "natives/" + PLATFORMS[platform]
    with ZipFile(source) as original, ZipFile(target, "x", ZIP_DEFLATED) as slim:
        names = original.namelist()
        if len(set(names)) != len(names) or native not in names:
            raise ValueError(f"Missing {native} or duplicate JAR entry")
        if any(re.fullmatch(r"META-INF/(?:[^/]+[.](SF|RSA|DSA|EC)|SIG-[^/]+)", n, re.I) for n in names):
            raise ValueError("Cannot trim a signed JAR")
        for item in original.infolist():
            if item.filename.startswith("natives/") and item.filename != native:
                continue
            data = original.read(item)
            if item.filename == native:
                native_sha = hashlib.sha256(data).hexdigest()
            slim.writestr(item, data)
        if platform.startswith("linux-"):
            slim.writestr("META-INF/jdocindex/" + native.split("/")[1], b"glibc")
    return {"resource": native, "nativeSha256": native_sha, "upstreamSha256": sha(source),
            "file": target.name, "sha256": sha(target)}


def copy_bom(dest, jars):
    source = ROOT / "modules/docindex-bom/pom.xml"
    bom = ET.parse(source)
    version = bom.findtext("{*}version")
    managed = set()
    for dep in bom.findall("{*}dependencyManagement/{*}dependencies/{*}dependency"):
        group, name, value = (dep.findtext("{*}" + key) for key in ("groupId", "artifactId", "version"))
        if value == "${project.version}":
            value = version
        coordinate = f"{group}:{name}:{value}"
        if coordinate not in jars or coordinate in managed:
            raise ValueError(f"SDK BOM mismatch: {coordinate}")
        managed.add(coordinate)
    required = {c for c in jars if c.startswith(("dev.docindex:", "com.fasterxml.jackson.", "org.apache.poi:",
                                                "org.apache.xmlbeans:", "commons-io:", "commons-codec:",
                                                "org.apache.commons:commons-compress:", "org.apache.commons:commons-lang3:",
                                                "org.apache.commons:commons-collections4:"))}
    if required - managed:
        raise ValueError(f"Incomplete SDK BOM: {sorted(required - managed)}")
    shutil.copyfile(source, dest / "sdk/docindex-bom.pom")


def sbom(dest):
    components = []
    for row in (dest / "dependencies.tsv").read_text("utf8").splitlines()[1:]:
        coord, digest, license_id, filename = row.split("\t")
        group, name, version, *classifier = coord.split(":")
        if sha(dest / "lib" / filename) != digest:
            raise ValueError("inventory mismatch: " + filename)
        components.append({"type": "library", "group": group, "name": name, "version": version,
                           "purl": f"pkg:maven/{group}/{name}@{version}" + (f"?classifier={classifier[0]}" if classifier else ""),
                           "hashes": [{"alg": "SHA-256", "content": digest}],
                           "licenses": [{"license": {"name": license_id}}]})
    document = {"bomFormat": "CycloneDX", "specVersion": "1.5", "version": 1, "components": components}
    (dest / "bom.cdx.json").write_text(json.dumps(document, indent=2), encoding="utf8")


def assemble(dest, app, update, platform="universal", bundle_onnx=False):
    for name in ("bin", "lib", "licenses", "sdk"):
        (dest / name).mkdir()
    for name in ("docindex", "docindex.cmd"):
        script = dest / "bin" / name
        script.write_text((DIST / "bin" / name).read_text(), encoding="utf8",
                          newline="\r\n" if name.endswith(".cmd") else "\n")
        script.chmod(0o755)
    files = ["docindex.env.example", "check-host.py", "check-dependencies.py"]
    if platform == "universal" or platform.startswith("linux-"):
        files.extend(["Dockerfile", ".dockerignore", "compose.offline.yaml", "smoke-isolated.py", "prepare-onnx.py"])
    for name in files:
        shutil.copyfile(DIST / name, dest / name)
    shutil.copytree(ROOT / "examples/consumer", dest / "examples/consumer",
                    ignore=shutil.ignore_patterns("*.class", "target"))
    shutil.copyfile(ROOT / "benchmarks/evaluation/zh.pdf", dest / "examples/zh.pdf")
    shutil.copyfile(ROOT / "LICENSE", dest / "LICENSE")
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
        entry = re.fullmatch(r"\s*([^:]+):([^:]+):jar:([^:]+):(compile|runtime):(.+?\.jar)(?: \(optional\))?(?: -- .*)?\s*", line)
        if not entry:
            raise ValueError(line)
        group, name, version, _, path = entry.groups()
        if "spring" in (group + ":" + name).lower():
            raise ValueError("Spring dependency: " + name)
        jar = Path(path)
        if not jar.is_file():
            raise ValueError(f"Missing {jar}, run package and dependency:list together")
        jars[f"{group}:{name}:{version}"] = jar
    copy_bom(dest, jars)
    contract = ROOT / "apps/docindex-server/src/main/resources/http/openapi.json"
    sdk = next(path for coord, path in jars.items() if coord.startswith("dev.docindex:docindex-server:"))
    with ZipFile(sdk) as compiled:
        if compiled.read("http/openapi.json") != contract.read_bytes():
            raise ValueError("Stale OpenAPI in docindex-app, rebuild before packaging")
    shutil.copyfile(contract, dest / "openapi.json")
    for name in ("python/jdocindex.py", "python/test_jdocindex.py", "go/go.mod", "go/types.go",
                 "go/client.go", "go/client_test.go"):
        target = dest / "sdk" / name
        target.parent.mkdir(exist_ok=True)
        shutil.copyfile(ROOT / "clients" / name, target)
    inventory = ["Coordinate\tSHA256\tLicense\tFile"]
    locked = []
    manifest = {"platform": platform, "bundledOnnx": bundle_onnx}
    with ZipFile(dest / "sdk/jdocindex-sources.jar", "w", ZIP_DEFLATED) as sources:
        for coord, jar in sorted(jars.items()):
            group, name, _ = coord.split(":")
            digest = sha(jar)
            if group == "dev.docindex":
                license_id = "MIT"
                module, = (p.parent for p in ROOT.glob(f"*/{name}/pom.xml"))
                shutil.copyfile(module / "pom.xml", dest / "sdk" / (name + ".pom"))
                for src in sorted(module.glob("src/main/java/**/*.java")):
                    rel = src.relative_to(module / "src/main/java")
                    sources.write(src, Path(name) / rel if rel.name == "module-info.java" else rel)
            else:
                license_id = licenses[f"{group}:{name}"]
                locked.append(f"{coord}\t{digest}\t{license_id}\n")
            target = dest / "lib" / jar.name
            if target.exists():
                raise ValueError("Duplicate jar name: " + target.name)
            if platform != "universal" and coord == "io.xberg:xberg:1.5.4":
                target = target.with_name(jar.stem + "-" + platform + ".jar")
                manifest["xberg"] = slim_jar(jar, target, platform)
                digest = manifest["xberg"]["sha256"]
                coord += ":" + platform
            else:
                shutil.copyfile(jar, target)
            inventory.append(f"{coord}\t{digest}\t{license_id}\t{target.name}")
            with ZipFile(target) as z:
                if group == "dev.docindex" and "module-info.class" not in z.namelist():
                    raise ValueError(f"Missing JPMS descriptor in {name}")
                for item in z.namelist():
                    if item.startswith("org/springframework/"):
                        raise ValueError("Spring class in " + jar.name)
                    if re.fullmatch(r"META-INF/(?:LICENSE|NOTICE|THIRD_PARTY_LICENSES)(?:\.\w+)?", item, re.I):
                        (dest / "licenses" / (jar.stem + "-" + item.split("/")[-1])).write_bytes(z.read(item))
                    if item.endswith(".sql") and "/migration/" in item:
                        migrations = dest / "migrations"
                        migrations.mkdir(exist_ok=True)
                        (migrations / Path(item).name).write_bytes(z.read(item))
    validate_modules(dest / "lib")
    if not (dest / "migrations/V10__artifact_retention.sql").exists():
        raise ValueError("Incomplete migration resources")
    if not (dest / "licenses/xberg-1.5.4-THIRD_PARTY_LICENSES.md").exists():
        raise ValueError("Xberg third-party notices missing")
    if update:
        LOCK.write_text("".join(locked), encoding="utf8", newline="\n")
    if LOCK.read_text(encoding="utf8") != "".join(locked):
        raise ValueError("Runtime lock mismatch. Review coordinates, licenses and SHA-256 first.")
    if platform != "universal" and "xberg" not in manifest:
        raise ValueError("No locked Xberg dependency to trim")
    if bundle_onnx:
        arch = PLATFORMS[platform].split("/")[0].removeprefix("linux-")
        subprocess.run([sys.executable, str(DIST / "prepare-onnx.py"), str(dest / "onnx"), arch], check=True)
    (dest / "platform.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf8")
    (dest / "dependencies.tsv").write_text("\n".join(inventory) + "\n", encoding="utf8")
    subprocess.run([sys.executable, str(dest / "check-dependencies.py"), "--lib", str(dest / "lib"), "--office"],
                   check=True)
    sbom(dest)
    (dest / "SHA256SUMS").write_text("".join(
        f"{sha(p)}  {p.relative_to(dest).as_posix()}\n" for p in sorted(dest.rglob("*")) if p.is_file()
    ), encoding="utf8", newline="\n")


def validate_modules(lib):
    subprocess.run(["java", "--module-path", str(lib),
                    "--add-modules", "ALL-MODULE-PATH", "--validate-modules"], check=True, timeout=90)


def portable_runtime(dest, driver, version):
    """Derive a classpath distribution after checking every input against the full lock."""
    if sha(driver) != "29b70e427cc1c40cdc376283adbb0cc62853073797bb5fe5761f81fe73d57ce0":
        raise ValueError("Expected H2 2.4.240")
    lib = dest / "lib"
    inventory = dest / "dependencies.tsv"
    lines = []
    for line in inventory.read_text(encoding="utf8").splitlines():
        parts = line.split("\t")
        if parts[0].startswith(("org.postgresql:", "com.pgvector:", "org.flywaydb:", "com.github.kagkarlsson:",
                                "dev.docindex:docindex-app:", "dev.docindex:docindex-job-dbscheduler:", "dev.docindex:docindex-store-postgres:")):
            (lib / parts[-1]).unlink()
        else:
            lines.append(line)
    h2 = lib / "h2-2.4.240.jar"
    shutil.copyfile(driver, h2)
    validate_modules(lib)
    lines.append(f"com.h2database:h2:2.4.240\t{sha(h2)}\tMPL-2.0 OR EPL-1.0\t{h2.name}")
    (dest / "licenses/h2.txt").write_text(
        "H2 Database Engine 2.4.240 (MPL 2.0 or EPL 1.0)\n"
        "Source and license: https://github.com/h2database/h2database/tree/version-2.4.240\n", encoding="utf8")
    inventory.write_text("\n".join(lines) + "\n", encoding="utf8", newline="\n")
    for unwanted in ("compose.offline.yaml", "Dockerfile", "smoke-isolated.py"):
        (dest / unwanted).unlink(missing_ok=True)
    for pom in (dest / "sdk").glob("*.pom"):
        pom.unlink()
    (dest / "docindex.env.example").write_text(
        "DOCINDEX_JDBC_URL=jdbc:h2:file:/absolute/path/docindex;AUTO_SERVER=TRUE\n"
        "DOCINDEX_DATA_DIR=/absolute/path/data\nDOCINDEX_EMBEDDING_PROVIDER=local\n"
        "# Supply DOCINDEX_JDBC_PASSWORD and DOCINDEX_HTTP_TOKEN separately.\n", encoding="utf8")
    shutil.copyfile(ROOT / "docs/jdbc-jobs.md", dest / "README.md")
    shutil.copyfile(ROOT / "docs/shared-authorization.md", dest / "shared-authorization.md")
    subprocess.run([sys.executable, str(dest / "check-dependencies.py"), "--lib", str(lib), "--office"], check=True)
    sbom(dest)
    (dest / "SHA256SUMS").write_text("".join(
        f"{sha(p)}  {p.relative_to(dest).as_posix()}\n" for p in sorted(dest.rglob("*"))
        if p.is_file() and p.name != "SHA256SUMS"), encoding="utf8", newline="\n")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--h2-driver", type=Path, help="Build a separate H2 classpath ZIP with the pinned driver")
    parser.add_argument("--update-lock", action="store_true")
    parser.add_argument("--platform", choices=["universal", "all", *PLATFORMS], default="universal")
    parser.add_argument("--bundle-onnx", action="store_true", help="Download pinned ONNX Runtime for Linux packages")
    args = parser.parse_args()
    if args.update_lock and args.platform != "universal":
        parser.error("Update the original dependency lock in a separate universal build")
    if args.bundle_onnx and args.platform not in ("all", "linux-x64", "linux-arm64"):
        parser.error("--bundle-onnx requires a Linux platform or all")
    app, = [p for p in TARGET.glob("docindex-app-*.jar") if not p.stem.endswith(("-sources", "-javadoc", "-tests"))]
    OUT.mkdir(parents=True, exist_ok=True)
    targets = ["universal", *PLATFORMS] if args.platform == "all" else [args.platform]
    for platform in targets:
        package(app, platform, args.update_lock, args.bundle_onnx and platform.startswith("linux-"), args.h2_driver)


def package(app, platform, update, bundle_onnx, driver=None):
    name = app.stem.replace("docindex-app", "JDocIndex")
    if platform != "universal":
        name += "-" + platform
    if driver:
        name += "-h2"
    with tempfile.TemporaryDirectory(dir=OUT) as temp:
        dest = Path(temp) / name
        dest.mkdir()
        assemble(dest, app, update, platform, bundle_onnx)
        if driver:
            portable_runtime(dest, driver, app.stem.removeprefix("docindex-app-"))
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
        digest = sha(archive)
        checksum = Path(temp) / (archive.name + ".sha256")
        checksum.write_text(f"{digest}  {archive.name}\n", encoding="ascii", newline="\n")
        checksum.replace(OUT / checksum.name)
        print(archive, archive.stat().st_size, digest, flush=True)


if __name__ == "__main__":
    main()
