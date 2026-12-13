"""Compare task ABI and run an unchanged client from a trusted earlier full distribution."""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

APP = "dev.docindex.app."
STORE = "dev.docindex.store.postgres."
TYPES = [APP + name for name in (
    "JDocIndex", "JDocIndex$Options", "JDocIndex$Config", "JDocIndex$Source",
    "JDocIndex$DocumentIndexer", "JDocIndex$DocumentProcessor", "JDocIndex$WorkerRuntime",
    "JDocIndex$JobProgress", "JDocIndex$Subscription", "JDocIndex$ScanResult", "JDocIndex$GcResult",
    "JdbcJobs", "JdbcJobs$Status", "JdbcJobs$Hit",
)] + [STORE + name for name in (
    "PostgresCollections$CollectionProfile", "PostgresCollections$SearchHit",
    "PostgresIngestRequests$JobInfo", "PostgresIngestRequests$IngestResult",
    "PostgresIngestRequests$Deletion", "PostgresIndexWork$Review",
    "PostgresIndexWork$Decision", "PostgresIndexWork$Recovery",
)]


def libraries(archive, directory):
    directory.mkdir()
    with ZipFile(archive) as package:
        for item in package.infolist():
            path = Path(item.filename)
            if path.parent.name == "lib" and path.suffix == ".jar":
                with package.open(item) as source, (directory / path.name).open("xb") as target:
                    shutil.copyfileobj(source, target)
    return str(directory / "*")


def descriptors(classpath):
    output = subprocess.run(["javap", "-public", "-s", "-classpath", classpath, *TYPES],
                            stdout=subprocess.PIPE, text=True, check=True, timeout=120).stdout
    members = set()
    owner = declaration = None
    for line in output.splitlines():
        match = re.search(r"\b(?:class|interface) ([\w.$]+)", line)
        if match:
            owner = match[1]
        elif line.startswith("  public "):
            declaration = line.split("(")[0].rstrip(";").split()
        elif line.strip().startswith("descriptor:") and declaration:
            members.add((owner, "static" in declaration, declaration[-1], line.split()[-1]))
            declaration = None
    if {m[0] for m in members} != set(TYPES):
        raise ValueError("Incomplete javap output")
    return members


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("previous", type=Path)
    parser.add_argument("current", type=Path)
    parser.add_argument("h2", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        old = libraries(args.previous, root / "old")
        full = libraries(args.current, root / "full")
        h2 = libraries(args.h2, root / "standalone")
        driver, = (root / "standalone").glob("h2-*.jar")
        baseline = descriptors(old)
        for name, cp in (("full", full), ("standalone", h2)):
            missing = baseline - descriptors(cp)
            if missing:
                raise ValueError(f"{name} missing {sorted(missing)}")
            print(f"{name} preserves {len(baseline)} public descriptors across {len(TYPES)} types")
        classes = root / "client"
        subprocess.run(["javac", "--enable-preview", "--release", "25", "-classpath",
                        os.pathsep.join([old, str(driver)]), "-d", classes,
                        Path(__file__).with_name("LegacyTaskClient.java")], check=True, timeout=60)
        subprocess.run(["java", "--enable-preview", "--enable-native-access=ALL-UNNAMED",
                        "-classpath", os.pathsep.join([h2, str(classes)]), "LegacyTaskClient", root],
                       check=True, timeout=180)


if __name__ == "__main__":
    main()
