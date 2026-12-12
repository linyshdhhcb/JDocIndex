"""Extract only Xberg's Linux runtime dependency and notices from a hash-pinned wheel."""
import hashlib
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tempfile
import zipfile

# https://pypi.org/project/onnxruntime/1.24.2/#files — CPython 3.12, glibc CPU wheels.
HASHES = {
    "x86_64": "09aa6f8d766b4afc3cfba68dd10be39586b49f9462fbd1386c5d5644239461ca",
    "aarch64": "76c44fc9a89dcefcd5a4ab5c6bbbb9ff1604325ab2d5d0bc9ff5a9cba7b37f4a",
}


def extract(wheel, dest, expected):
    with wheel.open("rb") as source:
        if hashlib.sha256(source.read()).hexdigest() != expected:
            raise ValueError("Unexpected ONNX Runtime wheel hash")
    dest.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(wheel) as archive:
        for name in ("libonnxruntime.so.1.24.2", "LICENSE", "ThirdPartyNotices.txt"):
            member = next(p for p in archive.namelist() if p.endswith("/" + name))
            target = "libonnxruntime.so.1" if name.startswith("lib") else name
            with archive.open(member) as src, (dest / target).open("wb") as out:
                shutil.copyfileobj(src, out)


if __name__ == "__main__":
    arch = sys.argv[2] if len(sys.argv) == 3 else platform.machine()
    if arch not in HASHES or (len(sys.argv) != 3 and sys.platform != "linux"):
        raise SystemExit("Expected glibc Linux x86_64 or aarch64")
    with tempfile.TemporaryDirectory() as directory:
        subprocess.run([sys.executable, "-m", "pip", "download", "--disable-pip-version-check",
                        "--dest", directory, "--no-deps", "--only-binary=:all:", "--python-version", "312",
                        "--platform", "manylinux_2_28_" + arch, "--implementation", "cp", "--abi", "cp312",
                        "onnxruntime==1.24.2"], check=True)
        wheel, = Path(directory).glob("*.whl")
        extract(wheel, Path(sys.argv[1]), HASHES[arch])
