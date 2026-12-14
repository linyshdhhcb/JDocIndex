"""Local release verification. The disposable signing key never leaves memory."""
import argparse
import hashlib
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile
import json
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.exceptions import InvalidSignature

parser = argparse.ArgumentParser()
parser.add_argument("tag")
parser.add_argument("archive", type=Path)
args = parser.parse_args()
pom = ET.parse("pom.xml")
for key in ("groupId", "artifactId", "name", "description", "url", "licenses/license/name",
            "developers/developer/id", "scm/connection"):
    if not pom.findtext("/".join("{*}" + field for field in key.split("/"))):
        raise ValueError(key)
version = pom.findtext("{*}version")
path = args.archive
if args.tag != "v" + version.removesuffix("-SNAPSHOT") or not path.name.startswith("JDocIndex-" + version + "-"):
    raise ValueError("version mismatch")
digest = hashlib.file_digest(path.open("rb"), "sha256").hexdigest()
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
key = Ed25519PrivateKey.generate()
signature = key.sign(data)
key.public_key().verify(signature, data)
try:
    key.public_key().verify(signature, data + b"x")
except InvalidSignature:
    print("Rehearsal passed", args.tag, len(bom["components"]), "dependencies, disposable key only")
else:
    raise ValueError("accepted tampering")
