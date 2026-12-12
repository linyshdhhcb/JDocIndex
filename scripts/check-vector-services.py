"""Run isolated real-service contract tests on Windows, macOS or Linux."""
import argparse
from pathlib import Path
import os
import re
import shutil
import subprocess
import sys
import time
from urllib.error import URLError
from urllib.request import ProxyHandler, build_opener
import uuid
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[1]
COMPOSE = ROOT / "scripts/rag-services.yaml"
SERVICES = {
    "qdrant": (16333, "16333/readyz"),
    "milvus": (19531, "19091/healthz"),
    "elastic": (19200, "19200/_cluster/health"),
}
REPORT = ROOT / "docindex-rag-adapters/target/failsafe-reports/TEST-dev.docindex.rag.adapters.RemoteStoreIT.xml"


def java_environment():
    """Prefer an explicit JDK, then PATH and the standard Windows installation. Never mutate host settings."""
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith(("DOCINDEX_", "COMPOSE_"))}
    candidates = [Path(env[k]) for k in ("JAVA_HOME", "JAVA_HOME_25_X64", "JAVA_HOME_25_ARM64") if env.get(k)]
    javac = shutil.which("javac")
    if javac:
        candidates.append(Path(javac).resolve().parents[1])
    if os.name == "nt" and os.environ.get("ProgramFiles"):
        candidates.extend(sorted((Path(os.environ["ProgramFiles"]) / "Java").glob("jdk-25*"), reverse=True))
    for home in candidates:
        release = home / "release"
        compiler = home / "bin" / ("javac.exe" if os.name == "nt" else "javac")
        if (release.is_file() and compiler.is_file()
                and re.search(r'^JAVA_VERSION="25[.+"-]', release.read_text(encoding="utf8"), re.MULTILINE)):
            env["JAVA_HOME"] = str(home)
            env["PATH"] = str(home / "bin") + os.pathsep + env.get("PATH", "")
            return env
    raise SystemExit("Set JAVA_HOME to JDK 25 before starting service tests")


def compose_command():
    docker = shutil.which("docker")
    if docker and subprocess.run([docker, "compose", "version"], capture_output=True).returncode == 0:
        return [docker, "compose"]
    standalone = shutil.which("docker-compose")
    if standalone:
        return [standalone]
    raise SystemExit("Docker Compose is unavailable")


def wait_for_service(path):
    client = build_opener(ProxyHandler({}))
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        try:
            with client.open("http://127.0.0.1:" + path, timeout=4) as response:
                if response.status == 200:
                    return
        except (URLError, OSError):
            pass
        time.sleep(2)
    raise TimeoutError("Service did not become ready")


def verify_report(path):
    suite = ElementTree.parse(path).getroot()
    if (suite.get("name") != "dev.docindex.rag.adapters.RemoteStoreIT"
            or any(suite.get(attr) != "0" for attr in ("errors", "failures", "skipped"))
            or int(suite.get("tests", 0)) < 1
            or not any(case.get("name", "").partition("(")[0] == "remoteLifecycle" for case in suite.findall("testcase"))):
        raise RuntimeError("RemoteStoreIT did not complete successfully")


def check(store, compose, maven, base_env):
    port, path = SERVICES[store]
    project = "jdi-test-" + uuid.uuid4().hex
    prefix = [*compose, "-p", project, "-f", str(COMPOSE)]
    env = base_env.copy()
    env.update(DOCINDEX_TEST_STORE=store, DOCINDEX_TEST_STORE_URL=f"http://127.0.0.1:{port}")
    try:
        subprocess.run([*prefix, "up", "-d", store], cwd=ROOT, env=env, check=True, timeout=900)
        wait_for_service(path)
        # A missing or skipped report must never reuse a successful run from a different backend.
        REPORT.unlink(missing_ok=True)
        subprocess.run([*maven, "-B", "-ntp", "-pl", "docindex-rag-adapters", "-am", "verify"],
                       cwd=ROOT, env=env, check=True, timeout=900)
        verify_report(REPORT)
        evidence = ROOT / ".build/evidence/rag-services"
        evidence.mkdir(parents=True, exist_ok=True)
        # Failsafe XML can contain system properties. Persist only the non-sensitive verdict.
        (evidence / (project + ".txt")).write_text(f"{store} remoteLifecycle passed\n", encoding="utf-8")
        print(f"{store}: remoteLifecycle passed")
    finally:
        subprocess.run([*prefix, "down", "-v"], cwd=ROOT, env=env, check=True, timeout=180)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--store", choices=list(SERVICES))
    parser.add_argument("--validate", action="store_true", help="Check Compose configuration without starting services")
    parser.add_argument("--wrapper", action="store_true", help="Use the project wrapper instead of installed Maven")
    args = parser.parse_args()
    compose = compose_command()
    subprocess.run([*compose, "-f", str(COMPOSE), "config", "--quiet"], cwd=ROOT, check=True)
    if args.validate:
        print("Compose configuration valid. No service tests executed.")
        return
    env = java_environment()
    engine = subprocess.run(["docker", "version", "--format", "{{.Server.Os}}"],
                            capture_output=True, text=True, errors="replace")
    if engine.returncode or engine.stdout.strip() != "linux":
        raise SystemExit("A working Linux Docker engine is required. No service tests executed.")
    installed = shutil.which("mvn.cmd" if os.name == "nt" else "mvn")
    if installed and not args.wrapper:
        maven = [installed]
    elif os.name == "nt":
        maven = [str(ROOT / "mvnw.cmd")]
    else:
        maven = ["bash", str(ROOT / "mvnw")]
    failed = []
    for name in [args.store] if args.store else SERVICES:
        try:
            check(name, compose, maven, env)
        except (OSError, RuntimeError, ElementTree.ParseError, subprocess.SubprocessError) as error:
            print(f"{name}: {error}", file=sys.stderr)
            failed.append(name)
    if failed:
        raise SystemExit("Failed service gates: " + ", ".join(failed))


if __name__ == "__main__":
    main()
