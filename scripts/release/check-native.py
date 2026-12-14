"""Launch a packaged CLI with controlled native-loading failures, without host services."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile


home = Path(sys.argv[1]).resolve(strict=True)
jars = sorted((home / "lib").glob("*.jar"))
java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if "JAVA_HOME" in os.environ else "java"


def verify(case, directory, classpath, *options):
    output = directory / case
    command = [java, "--enable-preview", "--enable-native-access=ALL-UNNAMED", *options,
               "-cp", os.pathsep.join(map(str, classpath)), "dev.docindex.app.DocIndexMain",
               "process", str(home / "examples/consumer/example.txt"), "--out", str(output)]
    result = subprocess.run(command, capture_output=True, cwd=directory, timeout=60)
    if result.returncode == 0 or b"NATIVE_LOAD_FAILED" not in result.stderr or list(output.rglob("document.md")):
        raise RuntimeError(f"Native diagnostic failed for {case}, exit {result.returncode}")
    print(case, "NATIVE_LOAD_FAILED")


with tempfile.TemporaryDirectory() as temporary:
    root = Path(temporary)
    invalid = root / "invalid-library"
    invalid.write_bytes(b"not a native library")
    verify("missing", root, [jar for jar in jars if not jar.name.startswith("xberg-")])
    verify("mismatch", root, jars, "-Dxberg_ffi.library.path=" + str(invalid))
    verify("bad-temp", root, jars, "-Djava.io.tmpdir=" + str(invalid))
