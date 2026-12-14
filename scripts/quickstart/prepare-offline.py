"""Build the transfer directory on a connected machine. No host JDK, Maven or database."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import uuid

from install_offline import DIGEST, FILES, MODEL, SERVICES, docker, engine, image_layers, sha

ROOT = Path(__file__).resolve().parents[2]
MANIFEST = Path("manifests/registry.ollama.ai/library/all-minilm/22m")


def stage_model(cache, dest):
    # Copy exactly the locked manifest and its content-addressed files, never Ollama keys or other models.
    manifest = dest / MANIFEST
    manifest.parent.mkdir(parents=True)
    shutil.copyfile(cache / MANIFEST, manifest)
    if sha(manifest) != DIGEST:
        raise ValueError("Unexpected all-minilm:22m manifest. Review model changes before packaging.")
    data = json.loads(manifest.read_bytes())
    (dest / "blobs").mkdir()
    for item in [data["config"], *data["layers"]]:
        algorithm, digest = item["digest"].split(":")
        relative = Path("blobs") / (algorithm + "-" + digest)
        blob = dest / relative
        shutil.copyfile(cache / relative, blob)
        if algorithm != "sha256" or blob.stat().st_size != item["size"] or sha(blob) != digest:
            raise ValueError("Corrupt model blob: " + digest)


def download_model(image, cache):
    container = docker("run", "--rm", "-d", "-e", "OLLAMA_MODELS=/models", image, timeout=1200)
    try:
        for _ in range(60):
            try:
                docker("exec", container, "ollama", "list")
                break
            except subprocess.CalledProcessError:
                time.sleep(1)
        else:
            raise TimeoutError("Ollama startup failed")
        docker("exec", container, "ollama", "pull", MODEL, timeout=900)
        cache.mkdir()
        docker("cp", container + ":/models/.", str(cache))
    finally:
        docker("stop", container)


def offline_config(source, tags):
    # Retain the same service environment and health checks as the online quickstart.
    services = {}
    for name in SERVICES:
        src = source["services"][name]
        service = {k: src[k] for k in ("environment", "healthcheck", "entrypoint", "command",
                                      "stop_grace_period") if src.get(k) is not None}
        service.update(image=tags[name], pull_policy="never", networks=["backend"])
        service["volumes"] = [v for v in src.get("volumes", []) if v["type"] == "volume"]
        services[name] = service
    model = services["ollama"]
    model["environment"] = dict(model["environment"], OLLAMA_MODELS="/opt/locked-models")
    model["healthcheck"] = dict(model["healthcheck"], test=["CMD", "ollama", "show", MODEL])
    model.pop("volumes")
    app = services["app"]
    app["depends_on"] = {name: {"condition": "service_healthy"} for name in ("db", "ollama")}
    app["ports"] = ["127.0.0.1:${DOCINDEX_HTTP_PORT:-8080}:8080"]
    app["networks"].append("host-access")
    return {"name": "jdocindex-offline", "services": services,
            "networks": {"backend": {"internal": True}, "host-access": {}},
            "volumes": {key: {} for key in ("db-data", "db-credentials", "documents")}}


def build(folder, tag, target, *args):
    subprocess.run(["docker", "buildx", "build", "--load", "--platform", target,
                    "-t", tag, *args, str(folder)], check=True, timeout=2400)


def prepare(out, target, models):
    if out.exists():
        raise FileExistsError("Choose a new output directory: " + str(out))
    target = target or engine()
    docker("buildx", "version")
    source = json.loads(docker("compose", "-f", str(ROOT / "compose.quickstart.yaml"), "config", "--format", "json"))
    base = source["services"]
    out.parent.mkdir(parents=True, exist_ok=True)
    batch = uuid.uuid4().hex[:12]
    tags = {name: f"jdocindex-offline/{name}:{batch}" for name in SERVICES}
    with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
        work = Path(tmp)
        db, ollama, kit = work / "db", work / "ollama", work / "kit"
        for path in (db, ollama, kit):
            path.mkdir()
        if not models:
            models = work / "cache"
            download_model(base["ollama"]["image"], models)
        stage_model(models, ollama / "models")
        (ollama / "Dockerfile").write_text(
            "FROM " + base["ollama"]["image"] + "\nCOPY models/ /opt/locked-models/\n", encoding="utf8")
        shutil.copyfile(ROOT / "docker/quickstart/postgres.sh", db / "postgres.sh")
        shutil.copyfile(ROOT / "docker/postgres/01-vector.sql", db / "01-vector.sql")
        (db / "Dockerfile").write_text(
            "FROM " + base["db"]["image"] + "\nCOPY postgres.sh /bootstrap/postgres.sh\n"
            "COPY --chmod=644 01-vector.sql /docker-entrypoint-initdb.d/01-vector.sql\n", encoding="utf8")
        build(db, tags["db"], target)
        build(ollama, tags["ollama"], target)
        build(ROOT, tags["app"], target, "-f", str(ROOT / "docker/quickstart/Dockerfile"),
              "--build-arg", "RUNTIME=eclipse-temurin:25-jdk-noble")
        images = {k: {"tag": t, "layers": image_layers(t, target)} for k, t in tags.items()}
        config = offline_config(source, tags)
        (kit / "compose.json").write_text(json.dumps(config, indent=2), encoding="utf8")
        docker("compose", "-f", str(kit / "compose.json"), "config", "--quiet")
        shutil.copyfile(ROOT / "scripts/quickstart/install_offline.py", kit / "install.py")
        shutil.copyfile(ROOT / "docs/development/offline-kit.md", kit / "README.md")
        docker("image", "save", "-o", str(kit / "images.tar"), *tags.values(), timeout=1800)
        manifest = {"version": 1, "platform": target, "model": MODEL, "modelDigest": DIGEST,
                    "images": images, "files": {name: sha(kit / name) for name in FILES}}
        (kit / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf8")
        kit.rename(out)
    print("Transfer this directory:", out)
    print("manifest.json SHA256:", sha(out / "manifest.json"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--platform", choices=["linux/amd64", "linux/arm64"])
    parser.add_argument("--models", type=Path, help="Existing Ollama models folder containing all-minilm:22m")
    args = parser.parse_args()
    prepare(args.out.resolve(), args.platform, args.models)
