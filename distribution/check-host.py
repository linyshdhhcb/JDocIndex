"""Offline native self-test for an extracted JDocIndex package. No database or model needed."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import subprocess
import sys
import tempfile

HOME = Path(__file__).resolve().parent


def target(system, cpu, release, libc):
    arch = {"amd64": "x64", "x86_64": "x64", "aarch64": "arm64", "arm64": "arm64"}.get(cpu.lower())
    if system == "Linux" and arch:
        match = re.fullmatch(r"glibc (\d+)\.(\d+)", libc)
        if not match or tuple(map(int, match.groups())) < (2, 28):
            raise ValueError("Linux requires glibc 2.28+ for the packaged Xberg library. Check ldd --version.")
        return "linux-" + arch
    if system == "Darwin" and arch == "arm64":
        if not release or int(release.split(".")[0]) < 15:
            raise ValueError("Xberg 1.5.4 requires macOS 15+ on Apple Silicon")
        return "macos-arm64"
    if system == "Windows" and arch == "x64":
        return "windows-x64"
    raise ValueError(f"Unsupported OS/JVM architecture: {system}/{cpu}. Use a native JDK 25 matching the ZIP.")


def check_files():
    for line in (HOME / "SHA256SUMS").read_text(encoding="utf8").splitlines():
        expected, name = line.split("  ", 1)
        digest = hashlib.sha256()
        with (HOME / name).open("rb") as source:
            for chunk in iter(lambda: source.read(1024 * 1024), b""):
                digest.update(chunk)
        if digest.hexdigest() != expected:
            raise ValueError("Checksum mismatch: " + name)


def check(report):
    check_files()
    meta = json.loads((HOME / "platform.json").read_text(encoding="utf8"))
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if os.getenv("JAVA_HOME") else "java"
    probe = subprocess.run([java, "-XshowSettings:properties", "-version"], capture_output=True,
                           timeout=20, check=True)
    props = dict(re.findall(r"(?m)^\s*(os.arch|java.specification.version|java.version) = (\S+)",
                            probe.stderr.decode(errors="replace")))
    report.update(package=meta["platform"], java=props["java.version"], jvmArch=props["os.arch"])
    if props["java.specification.version"] != "25":
        raise ValueError("Set JAVA_HOME to a native JDK 25")
    os_name = platform.system()
    release = platform.mac_ver()[0] if os_name == "Darwin" else platform.release()
    libc = ""
    if os_name == "Linux":
        try:
            libc = os.confstr("CS_GNU_LIBC_VERSION") or ""
        except (AttributeError, OSError, ValueError):
            pass
    report.update(system=os_name, release=release, libc=libc)
    actual = target(os_name, props["os.arch"], release, libc)
    if meta["platform"] not in ("universal", actual):
        raise ValueError("Install the " + actual + " package for this JVM")
    env = {k: v for k, v in os.environ.items() if not k.startswith("DOCINDEX_")}
    if os_name == "Linux":
        so = HOME / "onnx/libonnxruntime.so.1"
        if so.is_file():
            with so.open("rb") as lib:
                header = lib.read(20)
            machine = 183 if actual == "linux-arm64" else 62
            if header[:6] != b"\x7fELF\x02\x01" or int.from_bytes(header[18:], "little") != machine:
                raise ValueError("Incorrect ONNX architecture for " + actual)
            env["LD_LIBRARY_PATH"] = str(so.parent)
        elif not env.get("LD_LIBRARY_PATH"):
            raise ValueError("Missing ONNX Runtime. Run python3 prepare-onnx.py ./onnx on an online host.")
    with tempfile.TemporaryDirectory(prefix="jdi-probe-") as temp:
        work = Path(temp)
        command = [java, "--enable-preview", "--enable-native-access=ALL-UNNAMED",
                   "-Djava.io.tmpdir=" + temp, "-cp", str(HOME / "lib/*"), "dev.docindex.cli.DocIndexMain",
                   "process", str(HOME / "examples/consumer/example.txt"), "--out", "result"]
        subprocess.run(command, cwd=work, env=env, timeout=120, check=True, stdout=subprocess.DEVNULL)
        docs = list((work / "result").rglob("document.md"))
        if len(docs) != 1 or "001.50 bar" not in docs[0].read_text(encoding="utf8"):
            raise ValueError("Native document verification failed")
        if any(p.name.lower().endswith((".dll", ".dylib", ".so")) for p in work.rglob("*")):
            raise ValueError("Native library left in the parser scratch directory")
    report["status"] = "PASS"


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--report", type=Path)
    args = parser.parse_args()
    report = {"status": "FAIL"}
    try:
        check(report)
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as exc:
        print(exc, file=sys.stderr)
    result = json.dumps(report, ensure_ascii=True)
    print(result)
    if args.report:
        args.report.write_text(result + "\n", encoding="ascii")
    sys.exit(0 if report["status"] == "PASS" else 1)
