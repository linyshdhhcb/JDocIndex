"""Validate a repository and create a signed, uploadable Central Portal bundle."""
import argparse
import base64
import hashlib
import http.client
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import uuid
from zipfile import ZipFile, ZIP_DEFLATED

from central import GROUP, projects, public_name, read


def inventory(root):
    if not root.is_dir():
        raise ValueError("Missing staged repository")
    expected = {public_name(name) for name in projects()}
    files, payloads, versions = set(), [], set()
    for pom in root.rglob("*.pom"):
        doc = read(pom)
        name, ver = doc.findtext("artifactId"), doc.findtext("version")
        if not re.fullmatch(r"\d+\.\d+\.\d+(-(preview|rc)\.\d+)?", ver):
            raise ValueError("Release version required")
        if name not in expected or doc.findtext("groupId") != GROUP:
            raise ValueError(f"Unexpected coordinates in {pom}")
        versions.add(ver)
        directory = root / GROUP.replace(".", "/") / name / ver
        if pom != directory / f"{name}-{ver}.pom":
            raise ValueError("Incorrect Maven path")
        for key in ("name", "description", "url", "licenses/license/url", "developers/developer/name",
                    "scm/url", "scm/connection", "scm/developerConnection"):
            if not doc.findtext(key):
                raise ValueError(f"Missing {key} in {name}")
        for dep in doc.findall("dependencies/dependency"):
            if dep.findtext("groupId") == GROUP and (dep.findtext("artifactId") not in expected
                                                    or dep.findtext("version") != ver):
                raise ValueError("Unresolved internal dependency")
        for suffix in [".pom", ".jar", "-sources.jar", "-javadoc.jar"]:
            asset = directory / (name + "-" + ver + suffix)
            files.add(asset)
            payloads.append(asset)
            data = asset.read_bytes()
            for algo in ("md5", "sha1", "sha256", "sha512"):
                checksum = asset.with_name(asset.name + "." + algo)
                if hashlib.new(algo, data).hexdigest() != checksum.read_text("ascii").strip():
                    raise ValueError("Checksum mismatch: " + asset.name)
                files.add(checksum)
    if len(payloads) != 4 * len(expected) or len(versions) != 1 or files != {
            p for p in root.rglob("*") if p.is_file()}:
        raise ValueError("Incomplete or unexpected Maven repository contents")
    return sorted(files), sorted(payloads)


def sign(repo, output, key, gpg, env):
    files, payloads = inventory(repo)
    if not re.fullmatch(r"[A-F0-9]{40}|[A-F0-9]{64}", key):
        raise ValueError("Supply the full signing key fingerprint")
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        archive = Path(tmp) / "bundle.zip"
        with ZipFile(archive, "x", ZIP_DEFLATED) as z:
            for f in files:
                z.write(f, f.relative_to(repo).as_posix())
            for f in payloads:
                sig = Path(tmp) / (f.name + ".asc")
                subprocess.run([gpg, "--batch", "--armor", "--local-user", key, "--detach-sign",
                                "--output", str(sig), str(f)], env=env, check=True)
                result = subprocess.run([gpg, "--batch", "--status-fd=1", "--verify", str(sig), str(f)],
                                        env=env, check=True, capture_output=True)
                if not any(key.encode() in line.split() for line in result.stdout.splitlines()
                           if line.startswith(b"[GNUPG:] VALIDSIG ")):
                    raise ValueError("Signature does not match selected identity")
                z.write(sig, f.relative_to(repo).as_posix() + ".asc")
        with ZipFile(archive) as z:
            if z.testzip() is not None or len(z.namelist()) != len(files) + len(payloads):
                raise ValueError("Corrupt deployment bundle")
        with archive.open("rb") as src, output.open("xb") as dest:
            shutil.copyfileobj(src, dest)
    print(f"Verified {len(payloads)} signatures and {len(files)-len(payloads)} checksums")


def upload(archive, username, password):
    # Fixed destination, no redirect, no secrets on the command line. Portal validation only.
    boundary = uuid.uuid4().hex
    body = (f'--{boundary}\r\nContent-Disposition: form-data; name="bundle"; filename="bundle.zip"\r\n'
            'Content-Type: application/octet-stream\r\n\r\n').encode()
    body += archive.read_bytes() + f"\r\n--{boundary}--\r\n".encode()
    auth = base64.b64encode(f"{username}:{password}".encode()).decode()
    api = http.client.HTTPSConnection("central.sonatype.com", timeout=180)
    try:
        api.request("POST", "/api/v1/publisher/upload?publishingType=USER_MANAGED", body, {
            "Authorization": "Bearer " + auth, "Content-Type": "multipart/form-data; boundary=" + boundary})
        response = api.getresponse()
        if response.status not in (200, 201):
            raise RuntimeError(f"Central Portal upload failed (HTTP {response.status})")
        print("Review deployment in Central Portal:", uuid.UUID(response.read().decode().strip().strip('"')))
    finally:
        api.close()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("repository", type=Path)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--rehearse", action="store_true", help="Use and discard a temporary identity and bundle")
    mode.add_argument("--fingerprint", help="Existing GnuPG release signing key")
    parser.add_argument("--upload", action="store_true", help="Submit to Central for validation only")
    args = parser.parse_args()
    root = args.repository.resolve()
    gpg = shutil.which("gpg") or "gpg"
    env = {k: v for k, v in os.environ.items() if k not in ("CENTRAL_USERNAME", "CENTRAL_PASSWORD")}
    if args.rehearse:
        if args.upload:
            parser.error("Rehearsals cannot be uploaded")
        with tempfile.TemporaryDirectory() as home:
            # Git for Windows ships the MSYS build, whose agent expects a POSIX home path.
            cygpath = Path(gpg).with_name("cygpath.exe")
            env["GNUPGHOME"] = (subprocess.check_output([str(cygpath), "-u", home], text=True).strip()
                                if os.name == "nt" and cygpath.is_file() else home)
            try:
                subprocess.run([gpg, "--batch", "--pinentry-mode", "loopback", "--passphrase", "",
                                "--quick-generate-key", "JDocIndex rehearsal <test@example.invalid>",
                                "rsa3072", "sign", "1d"], check=True, env=env)
                keys = subprocess.check_output([gpg, "--batch", "--with-colons", "--list-secret-keys"], env=env)
                key = next(line.split(":")[9] for line in keys.decode().splitlines() if line.startswith("fpr:"))
                sign(root, Path(home) / "rehearsal.zip", key, gpg, env)
            finally:
                subprocess.run(["gpgconf", "--kill", "all"], env=env, check=False)
        return
    dest = root.parent / "central-bundle.zip"
    sign(root, dest, args.fingerprint.upper(), gpg, env)
    print(dest)
    if args.upload:
        upload(dest, os.environ["CENTRAL_USERNAME"], os.environ["CENTRAL_PASSWORD"])


if __name__ == "__main__":
    main()
