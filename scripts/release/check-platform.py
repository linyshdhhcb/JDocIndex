"""Check a platform ZIP against the locked Maven input, then exercise it on its own OS."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import secrets
import time
import subprocess
import sys
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
TARGETS = {
    "windows-x64": ("Windows", "x86_64", "windows-x86_64/xberg_ffi.dll"),
    "macos-arm64": ("Darwin", "aarch64", "macos-arm64/libxberg_ffi.dylib"),
    "linux-x64": ("Linux", "x86_64", "linux-x86_64/libxberg_ffi.so"),
    "linux-arm64": ("Linux", "aarch64", "linux-aarch64/libxberg_ffi.so"),
}


def require(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def sha(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def inspect(home, target):
    manifest = json.loads((home / "platform.json").read_text(encoding="utf8"))
    require(manifest["platform"] == target, "Wrong platform label")
    checks = (home / "SHA256SUMS").read_text(encoding="utf8").splitlines()
    files = {p.relative_to(home).as_posix(): sha(p) for p in home.rglob("*") if p.is_file()}
    del files["SHA256SUMS"]
    require(sorted(checks) == sorted(f"{h}  {p}" for p, h in files.items()), "Incorrect file inventory")
    for row in (home / "dependencies.tsv").read_text(encoding="utf8").splitlines()[1:]:
        _, digest, _, filename = row.split("\t")
        require(files["lib/" + filename] == digest, "Incorrect dependency hash: " + filename)
    paths = (ROOT / "apps/docindex-app/target/runtime.list").read_text(encoding="utf8")
    path, = re.findall(r"io\.xberg:xberg:jar:1\.5\.4:(?:compile|runtime):(.+?\.jar)", paths)
    lock = (ROOT / "distribution/runtime.lock").read_text(encoding="utf8")
    expected, = re.findall(r"^io\.xberg:xberg:1\.5\.4\t([a-f0-9]+)\t", lock, re.M)
    jar, = (home / "lib").glob("xberg-*.jar")
    meta = manifest["xberg"]
    require(sha(Path(path)) == expected == meta["upstreamSha256"], "Wrong upstream JAR")
    require(meta["file"] == jar.name and meta["sha256"] == sha(jar), "Incorrect derived JAR metadata")
    native = "natives/" + TARGETS[target][2]
    with ZipFile(path) as original, ZipFile(jar) as slim:
        retained = {n for n in original.namelist() if not n.startswith("natives/")} | {native}
        extras = set()
        if target.startswith("linux-"):
            marker = "META-INF/jdocindex/" + native.split("/")[1]
            require(slim.read(marker) == b"glibc", "Missing Linux marker")
            extras.add(marker)
        require(sorted(slim.namelist()) == sorted(retained | extras), "Unexpected JAR inventory")
        for name in retained:
            with original.open(name) as a, slim.open(name) as b:
                digest = hashlib.file_digest(a, "sha256").hexdigest()
                require(digest == hashlib.file_digest(b, "sha256").hexdigest(), "Altered " + name)
                if name == native:
                    with slim.open(name) as stream:
                        header = stream.read(4096)
                    if target.startswith("linux-"):
                        machine = 183 if target == "linux-arm64" else 62
                        require(header[:6] == b"\x7fELF\x02\x01" and int.from_bytes(header[18:20], "little") == machine,
                                "Wrong ELF architecture")
                    elif target == "macos-arm64":
                        require(header[:8] == bytes.fromhex("cffaedfe0c000001"), "Expected Mach-O arm64")
                    else:
                        offset = int.from_bytes(header[60:64], "little")
                        require(header[offset:offset+6] == bytes.fromhex("504500006486"), "Expected x64 PE")
                    require(meta["resource"] == name and digest == meta["nativeSha256"], "Wrong native library")
    if manifest["bundledOnnx"]:
        with (home / "onnx/libonnxruntime.so.1").open("rb") as lib:
            header = lib.read(20)
        machine = 183 if target == "linux-arm64" else 62
        require(header[:4] == b"\x7fELF" and int.from_bytes(header[18:], "little") == machine,
                "Incorrect ONNX runtime architecture")
        require("onnx/LICENSE" in files and "onnx/ThirdPartyNotices.txt" in files, "Missing ONNX notices")


def rag_startup_failure(output, code):
    """Keep useful evidence after cleanup without echoing document text, paths or credentials."""
    reason = ("RagConsumer startup timeout" if code is None
              else f"RagConsumer exited before serving (exit code {code})")
    tail = output[-16384:].decode("utf8", errors="replace")
    causes = re.findall(r'(?m)^(?:Exception in thread "main" |Caused by: )'
                        r'((?:java\.|dev\.docindex\.)[\w.$]{1,150}(?:Exception|Error))'
                        r'(: Parser process exited with a running descendant)?', tail)
    frames = re.findall(r'(?m)^\s*at (?:dev\.docindex\.[\w.$]+|RagConsumer)\.'
                        r'[\w$<>]+\(([\w$]{1,100}\.java:\d+)\)', tail)
    details = [name + message for name, message in causes[:3]] + frames[:3]
    return " | ".join([reason, *details])


def check_rag_provider(home, env, sample, dify_instance):
    key = secrets.token_hex(32)
    args = ["java", "--enable-native-access=ALL-UNNAMED",
            "-cp", "classes" + os.pathsep + "lib/*", "RagConsumer", sample, "rag-work", "1", "bar", "0"]
    log = home / "rag-consumer.log"
    with log.open("wb") as out:
        process = subprocess.Popen(args, cwd=home, env=dict(env, DIFY_KEY=key),
                                   stdout=out, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 120
            while True:
                code = process.poll()
                output = log.read_bytes()
                if code is not None or time.monotonic() >= deadline:
                    raise RuntimeError(rag_startup_failure(output, code))
                match = re.search(rb"(?m)^Dify manual on loopback port ([0-9]+)\r?\n", output)
                if match:
                    break
                time.sleep(0.2)
            require(b"001.50 bar" in output, "Incorrect standalone RAG retrieval")
            endpoint = "http://127.0.0.1:" + match.group(1).decode("ascii")
            fixture = dict(env, JDOCINDEX_DIFY_ENDPOINT=endpoint, DIFY_KEY=key)
            if dify_instance:
                subprocess.run([sys.executable, str(ROOT / "integrations/dify/check_instance.py")],
                               env=fixture, check=True)
            else:
                subprocess.run([sys.executable, str(ROOT / "integrations/dify/check_deployment.py"), "--direct-only"],
                               env=fixture, check=True, timeout=70)
        finally:
            if process.poll() is None:
                process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=10)


def smoke(home, target, dify_instance):
    system, arch, _ = TARGETS[target]
    settings = subprocess.run(["java", "-XshowSettings:properties", "-version"], check=True,
                              capture_output=True, timeout=20)
    cpu, = re.findall(r"(?m)^\s*os.arch = (\S+)", settings.stderr.decode(errors="replace").lower())
    cpu = {"amd64": "x86_64", "arm64": "aarch64"}.get(cpu, cpu)
    require((platform.system(), cpu) == (system, arch), "Native test requires the target OS and CPU")
    env = {k: v for k, v in os.environ.items() if not k.startswith("DOCINDEX_")}
    launcher = home / "bin" / ("docindex.cmd" if system == "Windows" else "docindex")
    if system != "Windows":
        launcher.chmod(0o755)
    if system == "Linux" and (home / "onnx").exists():
        env.pop("LD_LIBRARY_PATH", None)
    sample = "examples/consumer/example.txt"

    def run(*args):
        subprocess.run(args, cwd=home, env=env, check=True, timeout=120)

    run(sys.executable, "check-host.py", "--report", str(ROOT / ".build/release" / (target + "-host.json")))
    run(str(launcher), "process", sample, "--out", "cli")
    if system == "Linux" and (home / "onnx").exists():
        env["LD_LIBRARY_PATH"] = str(home / "onnx")
    run("javac", "--release", "25", "-encoding", "UTF-8",
        "-cp", "lib/*", "-d", "classes", "examples/consumer/Consumer.java", "examples/consumer/Stages.java",
        "examples/consumer/RagConsumer.java")
    for stage in ("parse", "clean", "chunk"):
        result = subprocess.run(["java", "--enable-native-access=ALL-UNNAMED",
                                 "-cp", "classes" + os.pathsep + "lib/*", "Stages", stage, sample, "stage-work"],
                                cwd=home, env=env, capture_output=True, check=True, timeout=120)
        require(b"001.50 bar" in result.stdout, "Incorrect SDK output for " + stage)
    run("java", "--enable-native-access=ALL-UNNAMED",
        "-cp", "classes" + os.pathsep + "lib/*", "Consumer", sample, "sdk-test")
    check_rag_provider(home, env, sample, dify_instance)
    for folder in ["cli", "sdk-test"]:
        doc, = (home / folder).rglob("document.md")
        require("001.50 bar" in doc.read_text(encoding="utf8"), "Missing pressure in " + folder)
    run(sys.executable, str(ROOT / "scripts/release/check-native.py"), str(home))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("platform", choices=TARGETS)
    parser.add_argument("--archive", type=Path, help="Verify a specific release ZIP outside .build/release")
    parser.add_argument("--sha256", help="Require a trusted digest in addition to the adjacent checksum")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--inspect-only", action="store_true")
    mode.add_argument("--dify-instance", action="store_true", help="Test with disposable Dify on Docker Desktop")
    args = parser.parse_args()
    if args.archive:
        archive = args.archive.resolve()
        require(archive.match(f"JDocIndex-*-{args.platform}.zip"), "Wrong archive name or platform")
        require(args.sha256, "Provide an independently trusted --sha256 for external artifacts")
    else:
        archive, = (ROOT / ".build/release").glob(f"JDocIndex-*-{args.platform}.zip")
    if args.sha256 is not None:
        require(sha(archive) == args.sha256.lower(), "Trusted digest mismatch")
    checksum = archive.with_suffix(".zip.sha256").read_text(encoding="ascii").strip()
    require(checksum == f"{sha(archive)}  {archive.name}", "ZIP checksum mismatch")
    with tempfile.TemporaryDirectory(prefix="JDI check ", dir=ROOT / ".build") as temp:
        with ZipFile(archive) as z:
            require(z.getinfo(archive.stem + "/bin/docindex").external_attr >> 16 & 0o111, "Lost executable bit")
            z.extractall(temp)
        home = Path(temp) / archive.stem
        inspect(home, args.platform)
        print(args.platform, "archive and native bytes verified", flush=True)
        if not args.inspect_only:
            smoke(home, args.platform, args.dify_instance)
            print(args.platform, "native CLI, SDK and negative checks passed")
