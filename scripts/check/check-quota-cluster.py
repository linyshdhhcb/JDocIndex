"""Run independent JVMs against an isolated PostgreSQL instance and a compiled distribution."""
import argparse
import os
from pathlib import Path
import secrets
import subprocess
import tempfile
import time
import uuid

parser = argparse.ArgumentParser()
parser.add_argument("lib", type=Path, help="Full release lib directory with PostgreSQL driver")
args = parser.parse_args()
lib = str(args.lib.resolve(strict=True) / "*")
name = "jdi-quota-" + uuid.uuid4().hex
env = dict(os.environ, POSTGRES_PASSWORD=secrets.token_hex(32))


def docker(*command, timeout=120):
    return subprocess.check_output(["docker", *command], env=env, text=True, timeout=timeout).strip()


with tempfile.TemporaryDirectory() as folder:
    subprocess.run(["javac", "-encoding", "UTF-8", "-cp", lib, "-d", folder,
                    str(Path(__file__).with_name("QuotaCluster.java"))], timeout=60, check=True)
    container = docker("run", "--rm", "-d", "--name", name, "-e", "POSTGRES_PASSWORD",
                       "-p", "127.0.0.1::5432", "pgvector/pgvector:0.8.7-pg17-bookworm")
    try:
        for _ in range(60):
            try:
                docker("exec", container, "pg_isready", "-h", "127.0.0.1", "-U", "postgres", timeout=10)
                break
            except subprocess.CalledProcessError:
                time.sleep(1)
        else:
            raise TimeoutError("PostgreSQL did not start")
        address = docker("port", container, "5432/tcp")
        if not address.startswith("127.0.0.1:") or not address[10:].isdigit():
            raise ValueError("Unexpected binding")
        env.update(DOCINDEX_TEST_JDBC_URL="jdbc:postgresql://" + address + "/postgres",
                   DOCINDEX_TEST_JDBC_PASSWORD=env["POSTGRES_PASSWORD"], DOCINDEX_TEST_JDBC_USER="postgres",
                   JDI_DISPOSABLE_DATABASE="true")
        subprocess.run(["java", "-cp", folder + os.pathsep + lib, "QuotaCluster"], env=env,
                       check=True, timeout=210)
    finally:
        docker("stop", "--time", "10", container)
