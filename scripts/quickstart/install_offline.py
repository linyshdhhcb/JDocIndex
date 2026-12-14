"""Install an already verified JDocIndex image set. No downloads or builds."""
import argparse
from functools import lru_cache
import hashlib
import json
from pathlib import Path
import subprocess

SERVICES = ("db", "ollama", "app")
FILES = ("images.tar", "compose.json", "install.py", "README.md")
MODEL = "all-minilm:22m"
DIGEST = "1b226e2802dbb772b5fc32a58f103ca1804ef7501331012de126ab22f67475ef"


def sha(path):
    value = hashlib.sha256()
    with path.open("rb") as src:
        for chunk in iter(lambda: src.read(4 * 1024 * 1024), b""):
            value.update(chunk)
    return value.hexdigest()


@lru_cache(maxsize=1)
def compose_command():
    """Probe the CLI only, without starting services or retrying a failed deployment."""
    for command in (("docker", "compose"), ("docker-compose",)):
        try:
            version = subprocess.run([*command, "version", "--short"], timeout=15,
                                     stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        except FileNotFoundError:
            continue
        major = version.stdout.strip().lstrip(b"v").split(b".", 1)[0]
        if version.returncode == 0 and major.isdigit() and int(major) >= 2:
            return command
    raise RuntimeError("Docker Compose v2 or newer required (docker compose or docker-compose)")


def docker(*args, timeout=90):
    command = [*compose_command(), *args[1:]] if args[0] == "compose" else ["docker", *args]
    return subprocess.run(command, check=True, stdout=subprocess.PIPE,
                          timeout=timeout).stdout.decode("utf8").strip()


def engine():
    name = docker("info", "--format", "{{.OSType}}/{{.Architecture}}")
    name = {"linux/x86_64": "linux/amd64", "linux/aarch64": "linux/arm64"}.get(name, name)
    if name not in ("linux/amd64", "linux/arm64"):
        raise RuntimeError("Expected Linux x64 or ARM64 Docker engine, got " + name)
    return name


def image_layers(image, target):
    info, = json.loads(docker("image", "inspect", image))
    if info["Os"] + "/" + info["Architecture"] != target:
        raise RuntimeError("Wrong architecture for " + image)
    return info["RootFS"]["Layers"]


def verify(home):
    manifest = json.loads((home / "manifest.json").read_text(encoding="utf8"))
    if (manifest["version"] != 1 or manifest["model"] != MODEL or manifest["modelDigest"] != DIGEST
            or manifest["platform"] not in ("linux/amd64", "linux/arm64")
            or set(manifest["files"]) != set(FILES) or set(manifest["images"]) != set(SERVICES)):
        raise ValueError("Unexpected offline manifest")
    for file in FILES:
        path = home / file
        if path.is_symlink() or not path.is_file() or sha(path) != manifest["files"][file]:
            raise ValueError("Missing or corrupt " + file)
    config = json.loads((home / "compose.json").read_text(encoding="utf8"))
    if set(config["services"]) != set(SERVICES):
        raise ValueError("Unexpected service")
    for name, service in config["services"].items():
        if ("build" in service or service.get("pull_policy") != "never"
                or service["image"] != manifest["images"][name]["tag"]):
            raise ValueError("Expected local image for " + name)
    return manifest


def install(home, project):
    manifest = verify(home)
    target = engine()
    if manifest["platform"] != target:
        raise ValueError(f"Kit is for {manifest['platform']}, engine is {target}")
    command = ("compose", "-p", project, "-f", str(home / "compose.json"))
    docker(*command, "config", "--quiet")
    docker("image", "load", "--input", str(home / "images.tar"), timeout=1800)
    for image in manifest["images"].values():
        if image_layers(image["tag"], target) != image["layers"]:
            raise ValueError("Loaded layers differ for " + image["tag"])
    docker(*command, "up", "-d", "--no-build", "--pull", "never", "--wait", timeout=420)
    address = docker(*command, "port", "app", "8080")
    print("JDocIndex ready: http://" + address + "/health")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--verify-only", action="store_true")
    parser.add_argument("--project", default="jdocindex-offline")
    args = parser.parse_args()
    root = Path(__file__).resolve().parent
    if args.verify_only:
        print(verify(root)["platform"], "checksums verified")
    else:
        install(root, args.project)
