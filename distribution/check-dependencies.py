"""Compare a resolved, flat host classpath to the tested JDocIndex SDK libraries."""
import argparse
import hashlib
import os
from pathlib import Path
import sys
from zipfile import BadZipFile, ZipFile

HOME = Path(__file__).resolve().parent
# Locate providers by class, even if the JAR was renamed or a second copy was bundled.
JACKSON = {
    "jackson-annotations": "com/fasterxml/jackson/annotation/JsonProperty",
    "jackson-core": "com/fasterxml/jackson/core/JsonFactory",
    "jackson-databind": "com/fasterxml/jackson/databind/ObjectMapper",
    "jackson-datatype-jdk8": "com/fasterxml/jackson/datatype/jdk8/Jdk8Module",
}
OFFICE = {
    "poi": "org/apache/poi/ss/usermodel/Workbook",
    "poi-ooxml": "org/apache/poi/xssf/usermodel/XSSFWorkbook",
    "poi-ooxml-lite": "org/openxmlformats/schemas/spreadsheetml/x2006/main/CTWorkbook",
    "xmlbeans": "org/apache/xmlbeans/XmlObject",
    "commons-io": "org/apache/commons/io/IOUtils",
    "commons-codec": "org/apache/commons/codec/binary/Base64",
    "commons-compress": "org/apache/commons/compress/archivers/zip/ZipArchiveInputStream",
    "commons-collections4": "org/apache/commons/collections4/MultiValuedMap",
    "commons-lang3": "org/apache/commons/lang3/StringUtils",
}


def baseline():
    inventory = HOME / "dependencies.tsv"
    if inventory.is_file():
        rows = inventory.read_text(encoding="utf8").splitlines()[1:]
    else:
        rows = (HOME / "runtime.lock").read_text(encoding="utf8").splitlines()
    result = {}
    for row in rows:
        coordinate, digest, *_ = row.split("\t")
        artifact = coordinate.split(":")[1]
        if artifact in JACKSON or artifact in OFFICE:
            result[artifact] = (coordinate, digest)
    if result.keys() != JACKSON.keys() | OFFICE.keys():
        raise ValueError("Incomplete JDocIndex dependency baseline")
    return result


def digest(path):
    sha = hashlib.sha256()
    with path.open("rb") as src:
        for block in iter(lambda: src.read(1024 * 1024), b""):
            sha.update(block)
    return sha.hexdigest()


def check(paths, office):
    expected = baseline()
    providers = {artifact: [] for artifact in expected}
    for path in dict.fromkeys(p.resolve(strict=True) for p in paths):
        if not path.is_file() or path.suffix.lower() != ".jar":
            raise ValueError(f"Expected a flat JAR classpath, got {path}")
        with ZipFile(path) as jar:
            names = set(jar.namelist())
            if any(name.endswith(".jar") for name in names):
                raise ValueError(f"Extract nested JARs before checking {path}")
            if "dev/docindex/parser/office/PoiWorkbookEvidenceReader.class" in names:
                office = True
            for artifact, marker in {**JACKSON, **OFFICE}.items():
                if marker + ".class" in names:
                    providers[artifact].append(path)
    problems = []
    for artifact, jars in providers.items():
        if not office and artifact in OFFICE:
            continue
        coordinate, sha = expected[artifact]
        if not jars:
            problems.append(f"MISSING {coordinate}")
        elif len(jars) > 1:
            problems.append(f"DUPLICATE {coordinate} -> " + ", ".join(map(str, jars)))
        elif digest(jars[0]) != sha:
            problems.append(f"DIFFERS {coordinate} -> {jars[0]} (version or JAR bytes differ)")
    return problems, office


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--lib", type=Path, help="Directory containing the host runtime JARs")
    source.add_argument("--classpath-file", type=Path, help="UTF-8 Maven dependency:build-classpath output")
    parser.add_argument("--office", action="store_true", help="Require POI even without docindex-parser-office")
    args = parser.parse_args()
    try:
        if args.lib:
            paths = [p for p in args.lib.iterdir() if p.suffix.lower() == ".jar"]
        else:
            cp = args.classpath_file.read_text(encoding="utf-8-sig").strip()
            paths = [Path(item) for item in cp.split(os.pathsep)]
        problems, office = check(paths, args.office)
    except (OSError, BadZipFile, ValueError) as error:
        parser.error(str(error))
    if problems:
        print(*problems, sep="\n", file=sys.stderr)
        print("Check dependency:tree, explicit versions and docindex-bom. See the SDK guide.", file=sys.stderr)
        return 1
    print("JDocIndex dependency baseline OK: Jackson" + (" + POI and helpers" if office else ""))
    return 0


if __name__ == "__main__":
    sys.exit(main())
