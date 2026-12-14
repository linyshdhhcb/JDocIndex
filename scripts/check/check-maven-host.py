"""Run after compiling examples/maven-host and writing target/host.cp."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
HOST = ROOT / "examples/maven-host/target"
CHECK = ROOT / "distribution/check-dependencies.py"


def verify(file, expected=None):
    result = subprocess.run([sys.executable, str(CHECK), "--classpath-file", str(file)],
                            capture_output=True, text=True, timeout=60)
    if result.returncode != (1 if expected else 0) or (expected and expected not in result.stderr):
        raise RuntimeError(result.stdout + result.stderr)
    print(expected or result.stdout.strip())


def main():
    file = HOST / "host.cp"
    verify(file)
    cp = file.read_text(encoding="utf-8-sig").strip()
    subprocess.run(["java", "--enable-preview", "-cp", str(HOST / "classes") + os.pathsep + cp, "MavenHost"],
                   check=True, timeout=60)
    paths = cp.split(os.pathsep)
    with tempfile.TemporaryDirectory(dir=HOST) as tmp:
        case = Path(tmp) / "case.cp"
        core, = [p for p in paths if Path(p).name.startswith("jackson-core-")]
        other = [p for p in paths if p != core]
        case.write_text(os.pathsep.join(other), encoding="utf8")
        verify(case, "MISSING com.fasterxml.jackson.core:jackson-core:")
        renamed = Path(tmp) / "host copy.jar"
        shutil.copyfile(core, renamed)
        case.write_text(os.pathsep.join(paths + [str(renamed)]), encoding="utf8")
        verify(case, "DUPLICATE com.fasterxml.jackson.core:jackson-core:")
        with ZipFile(renamed, "a") as jar:
            jar.writestr("repackaged.txt", "diagnostic test only")
        case.write_text(os.pathsep.join(other + [str(renamed)]), encoding="utf8")
        verify(case, "DIFFERS com.fasterxml.jackson.core:jackson-core:")
        case.write_text(os.pathsep.join(p for p in paths if not Path(p).name.startswith("poi-ooxml-lite-")),
                        encoding="utf8")
        verify(case, "MISSING org.apache.poi:poi-ooxml-lite:")


if __name__ == "__main__":
    main()
