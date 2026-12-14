"""Build a real 64 MiB raster PDF, exercise both sides of the byte boundary."""
import argparse
import json
import os
from pathlib import Path
import random
import subprocess
import tempfile
import time


def write_pdf(path, noisy=False):
    offsets = []
    with path.open("wb") as f:
        def obj(body):
            offsets.append(f.tell())
            f.write(f"{len(offsets)} 0 obj\n".encode() + body + b"\nendobj\n")

        def stream(header, data):
            obj(b"<< " + header + f" /Length {len(data)} >>\nstream\n".encode() + data + b"\nendstream")

        f.write(b"%PDF-1.7\n")
        obj(b"<< /Type /Catalog /Pages 2 0 R >>")
        kids = " ".join(f"{4 + i * 3} 0 R" for i in range(64))
        obj(f"<< /Type /Pages /Count 64 /Kids [{kids}] >>".encode())
        obj(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        rng = random.Random(46)
        for i in range(64):
            img = 5 + i * 3
            obj(f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F 3 0 R >> "
                f"/XObject << /I {img} 0 R >> >> /Contents {img+1} 0 R >>".encode())
            stream(b"/Type /XObject /Subtype /Image /Width 1024 /Height 1024 /ColorSpace /DeviceGray "
                   b"/BitsPerComponent 8", rng.randbytes(1024 * 1024) if noisy else rng.randbytes(1024) * 1024)
            stream(b"", f"BT /F 15 Tf 40 740 Td (Pressure sample {i+1:02d}) Tj ET\n"
                   "q 480 0 0 480 40 160 cm /I Do Q".encode())
        start = f.tell()
        f.write(f"xref\n0 {len(offsets)+1}\n0000000000 65535 f \n".encode())
        for offset in offsets:
            f.write(f"{offset:010d} 00000 n \n".encode())
        f.write(f"trailer\n<< /Size {len(offsets)+1} /Root 1 0 R >>\nstartxref\n{start}\n%%EOF\n".encode())


def check(cp):
    with tempfile.TemporaryDirectory(prefix="jdi-large-") as tmp:
        root = Path(tmp)
        source = root / "sample.pdf"
        write_pdf(source)
        size = source.stat().st_size
        for limit in (None, size - 1, size, size + 1):
            if limit == size + 1:
                write_pdf(source, noisy=True)
            env = dict(os.environ)
            env.pop("DOCINDEX_MAX_INPUT_BYTES", None)
            if limit:
                env["DOCINDEX_MAX_INPUT_BYTES"] = str(limit)
            start = time.monotonic()
            run = subprocess.run(["java", "-cp", cp, "dev.docindex.cli.DocIndexMain", "process", str(source),
                                  "--out", str(root / str(limit))], env=env, timeout=150,
                                 capture_output=True, text=True, encoding="utf8", errors="replace")
            print(size, limit, run.returncode, round(time.monotonic() - start, 2), flush=True)
            if limit == size + 1:
                if not run.returncode or "PARSER_RESOURCE_LIMIT" not in run.stderr:
                    raise ValueError(run.stderr)
                continue
            if limit != size:
                if not run.returncode or "exceed" not in run.stderr.lower():
                    raise ValueError(run.stderr)
                continue
            if run.returncode:
                raise ValueError(run.stderr)
            folder = Path(run.stdout.strip().splitlines()[-1])
            text = (folder / "document.md").read_text(encoding="utf8")
            pages = json.loads((folder / "quality-report.json").read_bytes())["pdfPageCoverage"]["pages"]
            if len(pages) != 64 or any(f"Pressure sample {i:02d}" not in text for i in range(1, 65)):
                raise ValueError("Missing page or text")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", required=True)
    check(parser.parse_args().classpath)
