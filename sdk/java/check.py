"""Run the installed HTTP client against an isolated JDK 25 H2 server with local embedding."""
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import time

server_cp, client_cp, *jvms = sys.argv[1:]
if not jvms:
    raise SystemExit("Expected server classpath, client classpath and java executables")
with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    env = {k: v for k, v in os.environ.items() if not k.startswith("DOCINDEX_")}
    token = secrets.token_hex(32)
    env.update(DOCINDEX_JDBC_PASSWORD=secrets.token_hex(24), DOCINDEX_JDBC_USER="docindex",
               DOCINDEX_JDBC_URL=f"jdbc:h2:file:{root / 'tasks'};AUTO_SERVER=TRUE",
               DOCINDEX_DATA_DIR=str(root / "data"), DOCINDEX_EMBEDDING_PROVIDER="local",
               DOCINDEX_HTTP_TOKEN=token)
    if os.getenv("JDI_BUNDLE_CHECK") == "1":
        sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "integrations/parsers"))
        from check_bundle import fixtures
        fixtures(root)
        env.update({k: v for k, v in os.environ.items() if k.startswith("DOCINDEX_PARSER")})
    cli = ["java", "--enable-preview", "--enable-native-access=ALL-UNNAMED", "-cp", server_cp,
           "dev.docindex.app.DocIndexMain"]
    subprocess.run(cli + ["migrate"], env=env, check=True, timeout=90)
    with (root / "server.log").open("w", encoding="utf8") as log:
        server = subprocess.Popen(cli + ["serve", "--port", "0", "--worker"], env=env, stderr=log)
        try:
            for _ in range(120):
                address = re.search(r"127[.]0[.]0[.]1:\d+(?=, worker=true)",
                                    (root / "server.log").read_text("utf8", errors="replace"))
                if address:
                    break
                if server.poll() is not None:
                    raise RuntimeError("Server stopped")
                time.sleep(.5)
            else:
                raise TimeoutError("Server startup")
            for java in jvms:
                subprocess.run([java, "-cp", client_cp, os.getenv("JDI_LIVE_SOURCE", str(Path(__file__).with_name("LiveClient.java"))),
                                "http://" + address.group()], check=True, timeout=180,
                               env=dict(os.environ, DOCINDEX_HTTP_TOKEN=token, JDI_SAMPLE_ROOT=str(root)))
        finally:
            server.terminate()
            server.wait(timeout=30)
