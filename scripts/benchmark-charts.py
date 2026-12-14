"""Render the published benchmark snapshots with only the Python standard library."""
import argparse
from html import escape
from pathlib import Path

OUT = Path(__file__).resolve().parents[1] / "docs" / "assets"
INK, MUTED, GREEN, BLUE = "#102b3d", "#465e70", "#007c68", "#4267ac"


def label(x, y, value, size=18, fill=INK, weight=500, anchor="start"):
    return (f'<text x="{x}" y="{y}" font-size="{size}" fill="{fill}" '
            f'font-weight="{weight}" text-anchor="{anchor}">{escape(str(value))}</text>')


def rect(x, y, w, h, color, radius=5):
    return (f'<rect x="{x}" y="{y}" width="{w:.2f}" height="{h}" '
            f'rx="{radius}" fill="{color}"/>')


def chart(title, subtitle, height, body):
    return "\n".join([
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 840 {height}" role="img">',
        f'<title>{escape(title)}</title>', f'<desc>{escape(subtitle)}</desc>',
        rect(0, 0, 840, height, "#f2f6fa", 16),
        '<g font-family="Segoe UI, Arial, sans-serif">',
        label(30, 42, title, 26, INK, 700),
        label(30, 71, subtitle, 17, MUTED),
        *body, "</g>", "</svg>", ""
    ])


def latency():
    # TaskScaleTest, 2026-12-14. Both series use a common zero baseline.
    body = []
    for i, (name, exact, ann) in enumerate([("P50", 105.01, 11.47), ("P95", 136.72, 16.18)]):
        y = 111 + 97 * i
        body.append(label(30, y + 23, name, 22, INK, 700))
        for j, (key, value, color) in enumerate([("Exact", exact, BLUE), ("Lucene", ann, GREEN)]):
            top = y + 35 * j
            w = 510 * value / 140
            body.extend([label(105, top + 6, key, 18, color, 600),
                         rect(190, top - 10, w, 20, color),
                         label(202 + w, top + 6, f"{value:.2f} ms", 18, INK, 600)])
    body += [rect(30, 278, 780, 1, "#cad7e0", 0),
             label(30, 310, "Top 10 overlap with exact search", 18, MUTED),
             label(810, 310, "297 / 300   ·   99.0%", 20, GREEN, 700, "end")]
    return chart("Search latency   /   100,000 chunks",
                 "30 queries   ·   64-dimensional synthetic vectors   ·   Lower is better", 334, body)


def quality():
    # docs/rag-evaluation.md, source corpus at 63c0528.
    rows = [("BM25", 11, .589), ("Character bigrams", 4, .187),
            ("RRF  1:1", 11, .392), ("RRF  10:1", 11, .595),
            ("BM25 + glossary", 14, .740)]
    body = [label(260, 112, "Hit@10", 17, MUTED, 600),
            label(805, 112, "MRR@10", 17, MUTED, 600, "end")]
    for i, (name, count, mrr) in enumerate(rows):
        y = 143 + i * 42
        color = GREEN if i == 4 else BLUE
        body.extend([label(30, y + 6, name, 19, INK, 600),
                     rect(260, y - 10, 338, 20, "#dce5ef"),
                     rect(260, y - 10, 338 * count / 14, 20, color),
                     label(613, y + 6, f"{count} / 14", 18, color, 700),
                     label(805, y + 6, f"{mrr:.3f}", 19, INK, 600, "end")])
    body.append(label(30, 361, "The glossary was tuned on these questions. No held-out set.", 17, MUTED))
    return chart("Evidence retrieval   /   14 Chinese questions",
                 "12 project documents   ·   293 chunks   ·   Correct source and passage required", 385, body)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    for name, render in [("latency", latency), ("quality", quality)]:
        path = OUT / f"benchmark-{name}.svg"
        data = render().encode("utf8")
        if args.check:
            if path.read_bytes() != data:
                raise SystemExit(f"Stale chart: {path}")
        else:
            OUT.mkdir(exist_ok=True)
            path.write_bytes(data)
