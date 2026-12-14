"""Offline legacy Office import through a disposable, networkless LibreOffice container."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import uuid

FORMATS = {"doc": "docx", "xls": "xlsx", "ppt": "pptx"}
IMPORTS = {**FORMATS, "wps": "docx"}
OLE = bytes.fromhex("d0cf11e0a1b11ae1")
LIMIT = 50 << 20


def convert(source, extension, target, image):
    if (source.suffix[1:].lower(), extension) not in [*IMPORTS.items(), *((b, a) for a, b in FORMATS.items())]:
        raise ValueError("Unsupported format pair")
    name = "jdi-convert-" + uuid.uuid4().hex
    command = ["docker", "run", "--rm", "--pull", "never", "--name", name, "--network", "none",
               "--read-only", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
               "--memory", "1g", "--pids-limit", "128", "--cpus", "2", "--user", "65534:65534",
               "--tmpfs", "/tmp:rw,nosuid,nodev,size=512m", "--mount",
               f"type=bind,source={source.resolve()},target=/source{source.suffix.lower()},readonly",
               "--entrypoint", "sh", image, "-ec",
               'libreoffice -env:UserInstallation=file:///tmp/profile --headless --norestore '
               '--convert-to "$1" --outdir /tmp "$2" >&2; '
               'test "$(wc -c < "/tmp/source.$1")" -le 52428800; cat "/tmp/source.$1"',
               "convert", extension, "/source" + source.suffix.lower()]
    try:
        with target.open("xb") as stream:
            subprocess.run(command, check=True, timeout=120, stdout=stream, stderr=subprocess.PIPE)
    except subprocess.TimeoutExpired:
        subprocess.run(["docker", "rm", "-f", name], timeout=30, capture_output=True)
        raise
    if not 0 < target.stat().st_size <= LIMIT:
        raise ValueError("Conversion exceeded output budget")


def process(source, output, cp, image):
    kind = source.suffix[1:].lower()
    if kind not in IMPORTS or output.exists() or source.stat().st_size > LIMIT:
        raise ValueError("Expected a DOC, XLS or PPT up to 50 MiB and a new output path")
    identity = subprocess.check_output(["docker", "image", "inspect", "--format", "{{.Id}}", image],
                                       text=True, timeout=20).strip()
    if not identity.startswith("sha256:"):
        raise ValueError("Missing local image")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        root = Path(tmp).resolve()
        local = root / ("snapshot." + kind)
        shutil.copyfile(source, local)
        with local.open("rb") as stream:
            if local.stat().st_size > LIMIT or stream.read(8) != OLE:
                raise ValueError("Expected OLE compound file")
        dest = root / "output"
        dest.mkdir()
        derived = dest / ("converted." + IMPORTS[kind])
        convert(local, IMPORTS[kind], derived, identity)
        subprocess.run(["java", "--enable-preview", "-cp", cp, "dev.docindex.app.DocIndexMain", "process",
                        str(derived), "--out", str(dest)], check=True, timeout=310, capture_output=True)
        folder, = dest.glob("document-*")
        report = json.loads((folder / "quality-report.json").read_bytes())
        digest = hashlib.sha256(derived.read_bytes()).hexdigest()
        if report["inputSha256"] != digest:
            raise ValueError("Unexpected converted artifact")
        evidence = dict(format=kind, inputSha256=hashlib.sha256(local.read_bytes()).hexdigest(),
                        image=identity, convertedSha256=digest, artifact=folder.name,
                        conclusion=report["conclusion"], manualReviewRequired=True)
        (dest / "conversion.json").write_text(json.dumps(evidence, indent=2), encoding="utf8")
        dest.rename(output)
        return evidence


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--image", default="jdocindex-office:local")
    parser.add_argument("--classpath", required=True)
    args = parser.parse_args()
    result = process(args.source, args.out, args.classpath, args.image)
    print(result["conclusion"], "Manual comparison with original required")
    if result["conclusion"] == "FAILED":
        raise SystemExit(1)
