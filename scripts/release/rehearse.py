"""Local release verification. The disposable signing key never leaves memory."""
import argparse
import hashlib
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile
import json
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import serialization

parser = argparse.ArgumentParser()
parser.add_argument("tag")
parser.add_argument("archive", type=Path)
mode = parser.add_mutually_exclusive_group()
mode.add_argument("--proof", type=Path, help="Create an exclusive rehearsal proof directory")
mode.add_argument("--verify", type=Path, help="Check a previous rehearsal without creating a key")
parser.add_argument("--fingerprint", help="Expected independent SHA256 of the public PEM")
args = parser.parse_args()
if bool(args.verify) != bool(args.fingerprint):
    parser.error("--verify requires --fingerprint")
pom = ET.parse("pom.xml")
for key in ("groupId", "artifactId", "name", "description", "url", "licenses/license/name",
            "developers/developer/id", "scm/connection"):
    if not pom.findtext("/".join("{*}" + field for field in key.split("/"))):
        raise ValueError(key)
version = pom.findtext("{*}version")
path = args.archive
if args.tag != "v" + version.removesuffix("-SNAPSHOT") or not path.name.startswith("JDocIndex-" + version + "-"):
    raise ValueError("version mismatch")
with path.open("rb") as archive:
    digest = hashlib.file_digest(archive, "sha256").hexdigest()
if digest != Path(str(path) + ".sha256").read_text().split()[0]:
    raise ValueError("bad archive digest")
with ZipFile(path) as z:
    prefix, = [n[:-len("dependencies.tsv")] for n in z.namelist() if n.endswith("dependencies.tsv")]
    bom = json.loads(z.read(prefix + "bom.cdx.json"))
    if not bom["components"] or z.testzip() is not None:
        raise ValueError("invalid archive")
    for line in z.read(prefix + "SHA256SUMS").decode().splitlines():
        expected, name = line.split("  ", 1)
        if hashlib.sha256(z.read(prefix + name)).hexdigest() != expected:
            raise ValueError(name)
data = (args.tag + " " + path.name + " " + digest).encode()
if args.verify:
    pem = (args.verify / "public.pem").read_bytes()
    if hashlib.sha256(pem).hexdigest() != args.fingerprint:
        raise ValueError("untrusted rehearsal public key")
    public = serialization.load_pem_public_key(pem)
    public.verify((args.verify / "archive.sig").read_bytes(), data)
    print("Verified rehearsal signature", path.name)
    raise SystemExit(0)
key = Ed25519PrivateKey.generate()
signature = key.sign(data)
key.public_key().verify(signature, data)
try:
    key.public_key().verify(signature, data + b"x")
except InvalidSignature:
    if args.proof:
        args.proof.mkdir()
        pem = key.public_key().public_bytes(serialization.Encoding.PEM,
                                            serialization.PublicFormat.SubjectPublicKeyInfo)
        (args.proof / "public.pem").write_bytes(pem)
        (args.proof / "archive.sig").write_bytes(signature)
        print("Fingerprint", hashlib.sha256(pem).hexdigest())
    print("Rehearsal passed", args.tag, len(bom["components"]), "dependencies, disposable key only")
else:
    raise ValueError("accepted tampering")
