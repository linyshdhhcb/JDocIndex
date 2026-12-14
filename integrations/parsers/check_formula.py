from pathlib import Path
import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import tempfile, sys, subprocess, json
from matplotlib.backends.backend_pdf import PdfPages

with tempfile.TemporaryDirectory() as tmp:
    path = Path(tmp, "formula.pdf")
    with PdfPages(path) as doc:
        for title, formula in [
            ("Gaussian integral", r"$\int_{-\infty}^{\infty} e^{-x^2}\,dx=\sqrt{\pi}$"),
            ("Water formation", r"$\mathrm{2H_2 + O_2 \longrightarrow 2H_2O}$"),
        ]:
            fig = plt.figure(figsize=(8, 10))
            fig.text(0.1, 0.86, title, fontsize=24)
            fig.text(
                0.1,
                0.77,
                "The reference expression below is required for this example.",
                fontsize=13,
            )
            fig.text(0.19, 0.61, formula, fontsize=23)
            fig.text(
                0.1,
                0.47,
                "The symbols, powers and indices must be kept in order.",
                fontsize=13,
            )
            doc.savefig(fig, dpi=180)
            plt.close(fig)
    r = subprocess.run(
        [
            "java",
            "-cp",
            sys.argv[1],
            "dev.docindex.cli.DocIndexMain",
            "process",
            str(path),
            "--out",
            tmp,
        ],
        capture_output=True,
    )
    if r.returncode:
        print(r.stderr[-150:])
        raise RuntimeError()
    folder = next(Path(tmp).glob("document-*"))
    text = (folder / "document.md").read_text("utf8")
    chunks = [
        json.loads(line)
        for line in (folder / "chunks.jsonl").read_text("utf8").splitlines()
    ]
    report = json.loads((folder / "quality-report.json").read_bytes())
    assert report["conclusion"] == "REVIEW_REQUIRED"
    for page, terms in enumerate(
        [
            (r"\int", r"\infty", r"\sqrt", r"\pi"),
            (
                r"2\mathrm{H_{2}}",
                r"\mathrm{O_{2}}",
                r"\longrightarrow",
                r"2\mathrm{H_{2}O}",
            ),
        ],
        1,
    ):
        assert all(t in text for t in terms)
        assert any(
            all(t in c["text"] for t in terms)
            and any(r["pdfPage"] == page for r in c["sourceRanges"])
            for c in chunks
        ), page
    print("Two LaTeX expressions verified with page-specific evidence")
