"""Single-host distributed Milvus crash gate. Only targets its own randomly named Compose project."""
import argparse
from pathlib import Path
import runpy
import subprocess
import tempfile
import time
import uuid

HERE = Path(__file__).resolve().parent
gate = runpy.run_path(str(HERE / "check-vector-services.py"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("release", type=Path)
    args = parser.parse_args()
    env = gate["java_environment"]()
    project = "jdi-cluster-" + uuid.uuid4().hex
    prefix = [*gate["compose_command"](), "-p", project, "-f", str(HERE / "milvus-cluster.yaml")]

    def compose(*args):
        return subprocess.run([*prefix, *args], env=env, stdout=subprocess.PIPE, text=True,
                              check=True, timeout=900).stdout.strip()

    def ready():
        address = compose("port", "proxy", "19530")
        health = compose("port", "proxy", "9091")
        if not all(a.startswith("127.0.0.1:") for a in (address, health)):
            raise RuntimeError("Expected loopback only")
        gate["wait_for_service"](health.split(":")[1] + "/healthz")
        env.update(DOCINDEX_TEST_STORE="milvus", DOCINDEX_TEST_STORE_URL="http://" + address)

    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        java = gate["prepare_release"](args.release, root, env)
        probe = [*java[:-1], str(HERE / "ClusterProbe.java"), str(root / "evidence")]

        def check(label):
            start = time.monotonic()
            while True:
                result = subprocess.run([*probe, "read"], env=env, timeout=90, capture_output=True)
                if result.returncode == 0:
                    print(label, "read confirmed after", round(time.monotonic() - start, 1), "s")
                    return
                if time.monotonic() - start > 180:
                    raise RuntimeError(label + " failed: " + result.stderr.decode(errors="replace")[-1000:])
                time.sleep(3)

        try:
            compose("up", "-d")
            ready()
            subprocess.run([*java, str(root / "contract")], env=env, check=True, timeout=300)
            subprocess.run([*probe, "write"], env=env, check=True, timeout=90)
            for node in ("query", "spare"):
                compose("kill", "-s", "SIGKILL", node)
                check("without " + node)
                compose("start", node)
                time.sleep(15)
            compose("kill", "-s", "SIGKILL")
            compose("up", "-d")
            ready()
            check("cold restart with persisted volumes")
        finally:
            compose("down", "-v", "-t", "5")


if __name__ == "__main__":
    main()
