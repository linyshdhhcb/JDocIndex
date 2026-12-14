"""Provision a disposable Linux CI runner before the isolated Compose smoke test."""
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

TESSDATA = {
    "chi_sim": "a5fcb6f0db1e1d6d8522f39db4e848f05984669172e584e8d76b6b3141e1f730",
    "eng": "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2",
}


def run(*command):
    return subprocess.run(command, check=True, stdout=subprocess.PIPE, timeout=240, text=True).stdout.strip()


def main():
    if not Path("smoke-isolated.py").is_file() or os.getenv("RUNNER_OS") != "Linux":
        raise RuntimeError("Run from an extracted release on a disposable Linux CI runner")
    # Root-owned model data is discarded with the runner.
    cache = Path(tempfile.mkdtemp(prefix="jdi-check-", dir=os.environ["RUNNER_TEMP"]))
    models, tessdata = cache / "models", cache / "tessdata"
    models.mkdir()
    tessdata.mkdir()
    for language, expected in TESSDATA.items():
        path = tessdata / (language + ".traineddata")
        run("curl", "--fail", "--silent", "--show-error", "--location", "--retry", "3",
            "--max-time", "90", "--output", str(path),
            "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.1.0/" + path.name)
        if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
            raise RuntimeError(f"Unexpected {language} language data")

    image = "ollama/ollama:0.5.7"
    run("docker", "pull", "pgvector/pgvector:0.8.7-pg17-bookworm")
    run("docker", "pull", image)
    server = run("docker", "run", "--rm", "-d", "-v", f"{models}:/models", "-e", "OLLAMA_MODELS=/models", image)
    try:
        for _ in range(30):
            try:
                run("docker", "exec", server, "ollama", "list")
                break
            except subprocess.CalledProcessError:
                time.sleep(1)
        run("docker", "exec", server, "ollama", "pull", "all-minilm:22m")
    finally:
        run("docker", "stop", server)

    env = dict(os.environ, DOCINDEX_IMAGE="jdocindex:smoke", OLLAMA_IMAGE=image,
               OFFLINE_MODELS=str(models), OFFLINE_TESSDATA=str(tessdata))
    subprocess.run([sys.executable, "smoke-isolated.py"], env=env, check=True, timeout=600)


if __name__ == "__main__":
    main()
