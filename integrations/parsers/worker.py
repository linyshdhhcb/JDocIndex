"""Optional JDocIndex v15 process adapter. Use a separate pinned environment per backend."""
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
from importlib.metadata import version

VERSIONS = {"defusedxml": "0.7.1", "pymupdf": "2.0", "docling": "2.48.0", "paddleocr": "2.9.1",
            "mineru": "2.5.4", "pypdfium2": "5.8.0"}


def docling(source, count):
    from docling.document_converter import DocumentConverter, PdfFormatOption
    from docling.datamodel.base_models import InputFormat
    from docling.datamodel.pipeline_options import PdfPipelineOptions
    from docling.datamodel.base_models import ConversionStatus
    if source is None:
        return
    if source.suffix.lower() not in (".docx", ".pdf", ".md"):
        raise ValueError("Expected DOCX, PDF or Markdown")
    # Keep model downloads out of parsing. PDF deployments must provision assets in advance.
    options = PdfPipelineOptions(do_ocr=False)
    result = DocumentConverter(format_options={
        InputFormat.PDF: PdfFormatOption(pipeline_options=options)
    }).convert(source)
    if result.status != ConversionStatus.SUCCESS:
        raise ValueError("Incomplete conversion")
    doc = result.document
    if count:
        if sorted(doc.pages) != list(range(1, count + 1)):
            raise ValueError("Unexpected Docling page set")
        return [doc.export_to_markdown(page_no=n) for n in range(1, count + 1)]
    return [doc.export_to_markdown()]


def presentation(source, recognize):
    from io import BytesIO
    from zipfile import ZipFile
    from defusedxml import ElementTree as xml
    from PIL import Image
    from pptx import Presentation
    from pptx.oxml.ns import qn

    if version("python-pptx") != "1.0.0":
        raise ValueError("Expected python-pptx 1.0.0")
    with ZipFile(source) as archive:
        entries = archive.infolist()
        if (len(entries) > 10000 or len(set(archive.namelist())) != len(entries)
                or sum(e.file_size for e in entries) > 256 << 20
                or any(e.file_size > 32 << 20 for e in entries)):
            raise ValueError("Oversized or ambiguous presentation")
        for entry in entries:
            if entry.filename.lower().endswith((".xml", ".rels")):
                xml.fromstring(archive.read(entry), forbid_dtd=True)
    deck = Presentation(source)
    if not 1 <= len(deck.slides) <= 2000:
        raise ValueError("Invalid slide count")
    pages, slides, cache = [], [], {}
    offset = 0
    for number, slide in enumerate(deck.slides, 1):
        def related(node, attr, kind):
            rel = slide.part.rels[node.get(qn("r:" + attr))]
            if rel.is_external or not rel.reltype.endswith("/" + kind):
                raise ValueError("Unexpected presentation relationship")
            return rel.target_part

        root = slide._element
        lines = ["".join(t.text or "" for t in p.iter(qn("a:t"))).strip()
                 for p in root.iter(qn("a:p"))]
        for chart in root.iter(qn("c:chart")):
            data = xml.fromstring(related(chart, "id", "chart").blob, forbid_dtd=True)
            lines.extend(t.text for t in data.iter(qn("a:t")) if t.text)
            for index, series in enumerate(data.iter(qn("c:ser")), 1):
                for field in ("tx", "cat", "val", "xVal", "yVal", "bubbleSize"):
                    group = series.find(qn("c:" + field))
                    if group is None:
                        continue
                    values = [v.text for v in group.findall(qn("c:v")) if v.text]
                    for point in group.iter(qn("c:pt")):
                        value = point.findtext(qn("c:v"))
                        if value:
                            values.append(f"{point.attrib['idx']}={value}")
                    if values:
                        lines.append(f"Series {index} {field}: " + " | ".join(values))
        diagram = "{http://schemas.openxmlformats.org/drawingml/2006/diagram}"
        for ref in root.iter(diagram + "relIds"):
            data = xml.fromstring(related(ref, "dm", "diagramData").blob, forbid_dtd=True)
            labels = {}
            for point in data.iter(diagram + "pt"):
                label = "".join(t.text or "" for t in point.iter(qn("a:t"))).strip()
                if label:
                    labels[point.attrib["modelId"]] = label
                    lines.append(label)
            for link in data.iter(diagram + "cxn"):
                a, b = labels.get(link.get("srcId")), labels.get(link.get("destId"))
                if a and b and link.get("type", "parOf") == "parOf":
                    lines.append(f"{a} → {b}")
        lines = [line for line in lines if line]
        if not lines:
            for image in root.iter(qn("a:blip")):
                part = related(image, "embed", "image")
                if part.partname not in cache:
                    with Image.open(BytesIO(part.blob), formats=["PNG", "JPEG", "BMP", "GIF", "TIFF"]) as bitmap:
                        cache[part.partname] = recognize(bitmap).strip()
                if cache[part.partname]:
                    lines.append(cache[part.partname])
        notes = slide.notes_slide.notes_text_frame if slide.has_notes_slide else None
        text = "\n".join(lines).strip()
        end = offset + len(text.encode("utf-16-le")) // 2
        if end > 8_388_608:
            raise ValueError("Oversized slide output")
        slides.append(dict(number=number, hidden=root.get("show") in ("0", "false", "off"),
                           speakerNotes=notes.text if notes else None, emptyBodyConfirmed=False,
                           body=dict(start=offset, end=end) if text else None))
        pages.append(text)
        offset = end + 2
    return "\n\n".join(pages), dict(expectedSlides=len(slides), sourceOrderVerified=True, slides=slides)


def photo_view(bgr):
    """Normalize slowly varying light, then estimate curvature from several long text baselines."""
    import cv2
    import numpy as np
    scale = min(3., 1800. / max(bgr.shape[:2]))
    gray = cv2.resize(cv2.cvtColor(bgr, cv2.COLOR_BGR2GRAY), None, fx=scale, fy=scale,
                      interpolation=cv2.INTER_AREA if scale < 1 else cv2.INTER_CUBIC)
    height, width = gray.shape
    paper = cv2.morphologyEx(gray, cv2.MORPH_CLOSE, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (25, 25)))
    normalized = cv2.divide(gray, np.maximum(cv2.GaussianBlur(paper, (0, 0), 8), 1), scale=245)
    ink = cv2.threshold(normalized, 160, 255, cv2.THRESH_BINARY_INV)[1]
    linked = cv2.dilate(ink, cv2.getStructuringElement(cv2.MORPH_RECT, (max(5, width // 40), 2)))
    fits = []
    for contour in cv2.findContours(linked, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)[0]:
        x, y, w, h = cv2.boundingRect(contour)
        if w < width * .45 or h < 8 or h > height * .12:
            continue
        points = contour[:, 0]
        bins = np.linspace(x, x + w, 17)
        baseline = [points[(points[:, 0] >= a) & (points[:, 0] < b), 1].max()
                    for a, b in zip(bins, bins[1:])]
        centers = (bins[:-1] + bins[1:]) / (2 * width)
        coeff = np.polyfit(centers, baseline, 2)
        if np.median(np.abs(np.polyval(coeff, centers) - baseline)) < 4:
            fits.append(coeff[:2])
    if len(fits) >= 4:
        a, b = np.median(fits, axis=0)
        t = np.arange(width, dtype=np.float32) / width
        shift = a * (t ** 2 - .25) + b * (t - .5)
        if 3 < np.ptp(shift) < height * .08:
            yy, xx = np.indices(gray.shape, dtype=np.float32)
            normalized = cv2.remap(normalized, xx, (yy + shift).astype(np.float32),
                                   cv2.INTER_LINEAR, borderValue=255)
    return cv2.cvtColor(normalized, cv2.COLOR_GRAY2BGR)


def diagram_evidence(bgr, lines):
    """Conservative axis-aligned bar/value pairs and rows of closed flowchart nodes."""
    import cv2
    import numpy as np
    import re
    height, width = bgr.shape[:2]
    if width * height > 8_000_000:
        raise ValueError("Diagram exceeds geometry budget")
    labels = [(int(sum(x for x, y in points) / 4), int(sum(y for x, y in points) / 4), text.strip())
              for points, (text, confidence) in lines if confidence >= .80 and text.strip()]

    def regions(mask, min_width=.05):
        count, _, stats, _ = cv2.connectedComponentsWithStats(mask.astype(np.uint8), connectivity=4)
        if count > 100000:
            return []
        return [(x, y, w, h, area) for x, y, w, h, area in stats[1:].tolist()
                if width * min_width < w < width * .94 and height * .012 < h < height * .55]

    bars = []
    for x, y, w, h, area in regions(cv2.cvtColor(bgr, cv2.COLOR_BGR2HSV)[:, :, 1] > 60):
        if area < w * h * .88 or w < 1.5 * h:
            continue
        keys = [text for cx, cy, text in labels if cx < x and y <= cy < y + h]
        values = [text for cx, cy, text in labels if x + w <= cx <= x + w + .1 * width
                  and y <= cy < y + h and re.fullmatch(r"[-+]?\d+(?:\.\d+)?%?", text)]
        if len(keys) == len(values) == 1:
            bars.append((x, y, keys[0], values[0]))
    if len(bars) >= 2 and max(row[0] for row in bars) - min(row[0] for row in bars) <= width * .01:
        return ["Horizontal bars detected: " + str(len(bars))] + [
            f"{key} = {value}" for _, y, key, value in sorted(bars, key=lambda b: b[1])]

    gray = cv2.cvtColor(bgr, cv2.COLOR_BGR2GRAY)
    nodes = []
    for x, y, w, h, area in regions(gray > 185):
        if area < w * h * .32 or not .4 < w / h < 8:
            continue
        inside = [text for cx, cy, text in labels if x < cx < x + w and y < cy < y + h]
        if not inside:
            continue
        if area < w * h * .7:
            # Diamond interiors are widest at the midline. Reject spaces between rectangles.
            strip = gray[y + h // 2, x:x + w]
            if (strip < 128).mean() > .45:
                continue
            if any(x < cx < x+w and (cy < y+h*.18 or cy > y+h*.82) for cx, cy, _ in labels
                   if y < cy < y+h):
                continue
        nodes.append((x, y, w, h, " ".join(inside)))
    if len(nodes) > 512:
        return []
    # Ignore exterior spaces whose bounding boxes overlap other nodes.
    nodes = [n for n in nodes if not any(m != n and m[1] >= n[1] and m[1]+m[3] <= n[1]+n[3]
             and min(n[0]+n[2], m[0]+m[2]) - max(n[0], m[0]) > m[2]*.25 for m in nodes)]
    rows = []
    for node in sorted(nodes, key=lambda n: n[1]):
        if not rows or node[1] - rows[-1][0][1] > height * .012:
            rows.append([])
        rows[-1].append(node)
    result = []
    for row in rows:
        if len(row) < 2 or len(row) > 12:
            continue
        row.sort()
        if any(a[0] + a[2] >= b[0] - 2 for a, b in zip(row, row[1:])):
            continue
        # Require a visible incoming vertical stroke above each box.
        if not all(y >= 8 and np.mean(np.min(gray[y-8:y, x+w//2-2:x+w//2+3], axis=1) < 155) >= .6
                   for x, y, w, h, _ in row):
            continue
        previous = [n for n in nodes if n[1] + n[3] < row[0][1]]
        if not previous:
            continue
        left = row[0][0] + row[0][2] // 2
        right = row[-1][0] + row[-1][2] // 2
        bottom = row[0][1] - 2
        top = max(0, bottom - height // 10)
        if top >= bottom or right <= left:
            continue
        # Require a crossbar above the boxes and a visible stem from the parent.
        coverage = np.mean(gray[top:bottom, left:right] < 180, axis=1)
        if coverage.max() < .88:
            continue
        bar = top + int(coverage.argmax())
        parents = []
        for n in previous:
            centre, base = n[0] + n[2] // 2, n[1] + n[3]
            if left < centre < right and 2 <= bar - base <= height // 8:
                if np.mean(np.min(gray[base:bar, centre-2:centre+3], axis=1) < 175) >= .75:
                    parents.append(n)
        if len(parents) != 1:
            continue
        result.append(f"Above row: {parents[0][4]}")
        result.append(f"Parallel nodes detected: {len(row)}")
        result.extend(f"Node {i}: {node[4]}" for i, node in enumerate(row, 1))
    # Keep layout associations separate from directed edges.
    cells = []
    for x, y, w, h, area in regions(gray > 185, .035):
        if area < .72 * w * h or h > height * .24:
            continue
        words = [(cy, cx, text) for cx, cy, text in labels if x < cx < x+w and y < cy < y+h]
        if words and len(words) <= 16:
            cells.append((x, y, w, h, " ".join(t for _, _, t in sorted(words))))
    if len(cells) > 256:
        return result
    for x, y, w, h, title in sorted(cells, key=lambda c: c[1]):
        if y >= .2 * height or len(title) > 48:
            continue
        below = sorted((c for c in cells if c[1] >= y + h and
                        abs(c[0] - x) <= 4 and abs(c[2] - w) <= 5), key=lambda c: c[1])
        if len(below) >= 2 and not any(c[1] < y and abs(c[0]-x) <= 4 and abs(c[2]-w) <= 5 for c in cells):
            prior = y + h
            for bx, by, bw, bh, label in below:
                mid = x + w // 2
                gap = gray[prior+5:by-5, mid-w//10:mid+w//10]
                if by - prior < max(12, height*.012) or by - prior > height * .1 or not gap.size:
                    break
                if (gap.min(axis=1) < 160).sum() < 5:
                    break
                result.append(f"Vertical group [{title}] : {label}")
                prior = by + bh
        if h > height * .05 or not any(abs(c[1]-y) <= 3 and abs(c[3]-h) <= 3
                                       and c[0] != x for c in cells):
            continue
        # The narrowest enclosing header wins, e.g. department vs role.
        for bx, by, bw, bh, label in cells:
            if not (by > y+h and x < bx and bx+bw < x+w and bw >= w*.25):
                continue
            if any(c[1] > y and c[1] < height*.2 and c[0] <= bx and c[0]+c[2] >= bx+bw
                   and c[2] < w for c in cells):
                continue
            result.append(f"Column header [{title}] : {label}")
    return result


def paddleocr(source, count, *, photo=False, diagram=False, selected=None):
    from paddleocr import PaddleOCR
    import numpy as np
    from PIL import Image
    models = Path(os.environ["DOCINDEX_PADDLE_MODELS"])
    if not models.is_absolute():
        raise ValueError("Expected an absolute model directory")
    dirs = {}
    for kind in ("det", "rec", "cls"):
        for file in ("inference.pdmodel", "inference.pdiparams"):
            if not (models / kind / file).is_file():
                raise ValueError("Incomplete local PaddleOCR model set")
        dirs[kind + "_model_dir"] = str(models / kind)
    engine = PaddleOCR(lang="ch", use_gpu=False, use_angle_cls=True, show_log=False,
                       det_limit_side_len=1800 if photo else 3000 if diagram else 960, **dirs)
    if source is None:
        return

    def recognize(image):
        if image.width * image.height > 25_000_000:
            raise ValueError("Oversized OCR page")
        bgr = np.asarray(image.convert("RGB"))[:, :, ::-1].copy()
        if photo:
            import cv2
            small = bgr
            ratio = 960 / max(bgr.shape[:2])
            if ratio < 1:
                small = cv2.resize(bgr, None, fx=ratio, fy=ratio, interpolation=cv2.INTER_AREA)
            original = engine.ocr(small, cls=True)[0] or []
            view = photo_view(bgr)
            corrected = engine.ocr(view, cls=True)[0] or []
            inverted = engine.ocr(cv2.rotate(view, cv2.ROTATE_180), cls=True)[0] or []

            def score(rows):
                return sum(len(text.strip()) * confidence for _, (text, confidence) in rows if confidence >= .6)

            lines = max((original, corrected, inverted), key=score)
        else:
            lines = engine.ocr(bgr, cls=True)[0] or []
        text = "\n".join(line[1][0] for line in lines)
        if diagram:
            evidence = diagram_evidence(bgr, lines)
            if evidence:
                text += "\n\n" + "\n".join(evidence)
        return text

    if (photo or diagram) and source.suffix.lower() not in (".jpg", ".jpeg", ".png", ".bmp"):
        raise ValueError("Expected a document photo")
    if source.suffix.lower() == ".pptx":
        return presentation(source, recognize)
    if count:
        import pypdfium2 as pdfium
        pages = []
        with pdfium.PdfDocument(source) as pdf:
            if len(pdf) != count:
                raise ValueError("PDF page count changed")
            for number in range(count) if selected is None else selected:
                page = pdf[number]
                if page.get_width() * page.get_height() * 4 > 25_000_000:
                    raise ValueError("Oversized OCR page")
                bitmap = page.render(scale=2)
                try:
                    pages.append(recognize(bitmap.to_pil()))
                finally:
                    bitmap.close()
                    page.close()
        return pages
    if source.suffix.lower() not in (".jpg", ".jpeg", ".png", ".bmp"):
        raise ValueError("Expected PDF, JPEG or PNG")
    with Image.open(source) as image:
        if image.width * image.height > 25_000_000:
            raise ValueError("Oversized image")
        from PIL import ImageOps
        return [recognize(ImageOps.exif_transpose(image) if photo else image)]


def reaction_latex(line):
    """Recognize only simple explicit equations. Do not infer missing coefficients or bonds."""
    import re
    if len(line) > 256:
        return None
    line = line.translate(str.maketrans("₀₁₂₃₄₅₆₇₈₉", "0123456789"))
    parts = re.split(r"(→|⟶|->|⇌)", line.strip())
    if len(parts) != 3:
        return None
    elements = set(("H He Li Be B C N O F Ne Na Mg Al Si P S Cl Ar K Ca Sc Ti V Cr Mn Fe Co Ni Cu Zn Ga Ge As Se "
                    "Br Kr Rb Sr Y Zr Nb Mo Tc Ru Rh Pd Ag Cd In Sn Sb Te I Xe Cs Ba La Ce Pr Nd Pm Sm Eu Gd Tb Dy "
                    "Ho Er Tm Yb Lu Hf Ta W Re Os Ir Pt Au Hg Tl Pb Bi Po At Rn Fr Ra Ac Th Pa U Np Pu Am Cm Bk Cf "
                    "Es Fm Md No Lr Rf Db Sg Bh Hs Mt Ds Rg Cn Nh Fl Mc Lv Ts Og").split())
    sides = []
    for side in (parts[0], parts[2]):
        compounds = []
        for raw in side.split("+"):
            match = re.fullmatch(r"([1-9]\d{0,2})?\s*((?:[A-Z][a-z]?(?:[1-9]\d{0,2})?)+)", raw.strip())
            if not match:
                return None
            tokens = re.findall(r"[A-Z][a-z]?|\d+", match[2])
            if any(t not in elements for t in tokens if not t.isdigit()):
                return None
            body = "".join("_{" + t + "}" if t.isdigit() else t for t in tokens)
            compounds.append((match[1] or "") + r"\mathrm{" + body + "}")
        sides.append(" + ".join(compounds))
    if not any(ch.isdigit() for ch in line):
        return None
    return sides[0] + (r" \rightleftharpoons " if parts[1] == "⇌" else r" \longrightarrow ") + sides[1]


def supplement_reactions(source, pages, reactions):
    import pypdfium2
    with pypdfium2.PdfDocument(source) as pdf:
        for i, text in enumerate(pages):
            page = pdf[i]
            try:
                layer = page.get_textpage()
                try:
                    if layer.count_chars() > 100000:
                        continue
                    lines = layer.get_text_range().splitlines()
                finally:
                    layer.close()
            finally:
                page.close()
            for line in lines:
                if not any(arrow in line for arrow in ("→", "⟶", "->", "⇌")):
                    continue
                formula = reaction_latex(line)
                if formula and formula not in pages[i]:
                    pages[i] += "\n\n$$\n" + formula + "\n$$"
                    reactions.add(i + 1)


def mineru(source, count, *, formula, recovered, reactions):
    os.environ["MINERU_MODEL_SOURCE"] = "local"
    from mineru.cli.common import do_parse
    from mineru.backend.pipeline.pipeline_middle_json_mkcontent import union_make
    from mineru.utils.enum_class import MakeMode
    from mineru.utils.config_reader import get_local_models_dir
    root = (get_local_models_dir() or {}).get("pipeline")
    if not root or not Path(root).is_absolute() or not Path(root).is_dir():
        raise ValueError("Missing local MinerU pipeline models")
    from mineru.utils.enum_class import ModelPath
    models = ["doclayout_yolo", "layout_reader", "pytorch_paddle", "slanet_plus", "unet_structure",
              "paddle_table_cls", "paddle_orientation_classification"]
    if formula:
        models.extend(["yolo_v8_mfd", "unimernet_small"])
    for key in models:
        if not (Path(root) / getattr(ModelPath, key)).exists():
            raise ValueError("Missing MinerU model " + key)
    if source is None:
        return
    if not count:
        raise ValueError("Expected PDF")
    with tempfile.TemporaryDirectory(dir=".") as out:
        do_parse(out, ["input"], [source.read_bytes()], ["ch"], backend="pipeline", formula_enable=formula,
                 f_draw_layout_bbox=False, f_draw_span_bbox=False, f_dump_md=False,
                 f_dump_model_output=False, f_dump_orig_pdf=False, f_dump_content_list=False)
        data = Path(out, "input/auto/input_middle.json")
        if data.stat().st_size > 64 * 1024 * 1024:
            raise ValueError("Oversized MinerU output")
        pages = json.loads(data.read_bytes())["pdf_info"]
        if [p["page_idx"] for p in pages] != list(range(count)):
            raise ValueError("Unexpected MinerU page set")
        output = [union_make([p], MakeMode.NLP_MD, "images") for p in pages]
        # A page containing only a title can be entirely suppressed as furniture by MinerU.
        # Recover only the same page's embedded text. Do not append duplicates or invent OCR.
        if any(not page.strip() for page in output):
            import pypdfium2 as pdfium
            with pdfium.PdfDocument(source) as pdf:
                for index, text in enumerate(output):
                    if text.strip():
                        continue
                    page = pdf[index]
                    try:
                        layer = page.get_textpage()
                        try:
                            original = layer.get_text_bounded().strip()
                        finally:
                            layer.close()
                    finally:
                        page.close()
                    if original:
                        recovered.append(index + 1)
                        output[index] = original
        if formula:
            supplement_reactions(source, output, reactions)
        return output


def ruled_grid(page):
    """Reconstruct a single closed ruled table when a detector splits strokes into phantom columns."""
    vertical, horizontal = {}, {}
    for path in page.get_drawings():
        for item in path["items"]:
            if item[0] != "l":
                continue
            x, y = map(lambda v: round(v, 2), item[1])
            u, v = map(lambda a: round(a, 2), item[2])
            if x == u and abs(y - v) > 3:
                vertical.setdefault(x, []).append(sorted((y, v)))
            elif y == v and abs(x - u) > 3:
                horizontal.setdefault(y, []).append(sorted((x, u)))
    xs, ys = sorted(vertical), sorted(horizontal)
    if min(len(xs), len(ys)) < 3 or len(xs) * len(ys) > 2000:
        return None

    def covers(lines, lo, hi):
        return any(a <= lo and b >= hi for a, b in lines)

    if not (all(covers(vertical[x], ys[0], ys[-1]) for x in (xs[0], xs[-1]))
            and all(covers(horizontal[y], xs[0], xs[-1]) for y in (ys[0], ys[-1]))):
        return None
    rows, cols = len(ys) - 1, len(xs) - 1
    used = set()
    cells = []
    for r in range(rows):
        for c in range(cols):
            if (r, c) in used:
                continue
            end_c = next(j for j in range(c + 1, cols + 1)
                         if covers(vertical[xs[j]], ys[r], ys[r+1]))
            end_r = next(i for i in range(r + 1, rows + 1)
                         if covers(horizontal[ys[i]], xs[c], xs[c+1]))
            for i in range(r, end_r):
                for j in range(c, end_c):
                    if ((i, j) in used
                            or covers(vertical[xs[j]], ys[i], ys[i+1]) != (j == c)
                            or covers(horizontal[ys[i]], xs[j], xs[j+1]) != (i == r)):
                        return None
                    used.add((i, j))
            box = (xs[c], ys[r], xs[end_c], ys[end_r])
            cells.append((r, c, box, page.get_textbox(box)))
    return rows, cols, cells


def row_signature(cells, row, cols):
    import re
    signature = []
    for col in range(cols):
        bottom, end, value = cells.get((row, col), (0, 0, ""))
        if bottom != row + 1 or end != col + 1 or not value:
            return None
        if re.fullmatch(r"\d{1,4}[-/.]\d{1,2}[-/.]\d{1,4}", value):
            signature.append("date")
        elif re.fullmatch(r"[+-]?[\d,]+(?:\.\d+)?%?", value):
            signature.append("number")
        else:
            signature.append("text")
    return tuple(signature)


def grid_evidence(table, page_number, index, bounds, previous, fallback=None):
    if fallback:
        rows, cols, rectangles = fallback
    else:
        rows, cols = table.row_count, table.col_count
    if rows < 2 or cols < 2 or rows * cols > 20000:
        return [], None
    if not fallback:
        values = table.extract()
        rectangles = [(r, c, box, values[r][c]) for r, row in enumerate(table.rows)
                      for c, box in enumerate(row.cells) if box]
    xs = sorted({round(x, 2) for _, _, cell, _ in rectangles for x in (cell[0], cell[2])})
    ys = sorted({round(y, 2) for _, _, cell, _ in rectangles for y in (cell[1], cell[3])})
    if (len(xs) != cols + 1 or len(ys) != rows + 1
            or any(b - a < 3 for values in (xs, ys) for a, b in zip(values, values[1:]))):
        return [], None
    xmap, ymap = ({v: i for i, v in enumerate(values)} for values in (xs, ys))
    cells = {}
    occupied = set()
    for r, c, box, raw in rectangles:
        x0, y0, x1, y1 = [round(v, 2) for v in box]
        if (ymap[y0], xmap[x0]) != (r, c):
            return [], None
        end_row, end_col = ymap[y1], xmap[x1]
        for i in range(r, end_row):
            for j in range(c, end_col):
                if (i, j) in occupied:
                    return [], None
                occupied.add((i, j))
        value = " ".join((raw or "").split())
        cells[r, c] = end_row, end_col, value
    if len(occupied) != rows * cols or not any(v for _, _, v in cells.values()):
        return [], None
    headers = [cells.get((0, c), (0, 0, ""))[2] for c in range(cols)]
    depth = 1
    # Only promote a complete second tier beneath a merged spanning heading.
    if rows >= 3 and any(r == 0 and end > c + 1 for (r, c), (_, end, _) in cells.items()):
        labels = [""] * cols
        for (r, c), (bottom, end, value) in cells.items():
            if r != 0:
                continue
            for col in range(c, end):
                if bottom == 2:
                    labels[col] = value
                elif bottom == 1 and (1, col) in cells:
                    b, e, child = cells[1, col]
                    if b == 2 and e == col + 1 and value and any(ch.isalpha() for ch in child):
                        labels[col] = value + " / " + child
        if all(labels):
            headers, depth = labels, 2
    key = f"P{page_number}T{index}"
    aligned = (previous and previous["bottom"] and ys[0] <= bounds.height * .2
               and len(previous["xs"]) == len(xs)
               and all(abs(a - b) <= 2 for a, b in zip(previous["xs"], xs)))
    continued = aligned and all(headers) and previous["headers"] == headers
    # A headerless continuation needs both tight geometry and repeated typed data.
    if aligned and not continued and previous.get("signature") and ys[0] <= bounds.height * .1:
        if (all(abs(a - b) <= .75 for a, b in zip(previous["xs"], xs))
                and all(row_signature(cells, r, cols) == previous["signature"] for r in range(2))):
            continued, headers, depth = True, previous["headers"], 0
    origin = previous["origin"] if continued else key
    evidence = [f"Table {key} ({rows} x {cols})" + (f" continued from {origin}" if continued else "")]
    for (r, c), (end_row, end_col, value) in cells.items():
        span = f"R{r+1}C{c+1}"
        if end_row != r + 1 or end_col != c + 1:
            span += f":R{end_row}C{end_col}"
        label = " / ".join(headers[c:end_col]) if r >= depth else ""
        evidence.append(f"{origin} {span}" + (f" [{label}]" if label else "") + " = " + value)
    signature = None
    if rows - depth >= 3 and all(headers) and ys[-1] >= bounds.height * .9:
        from collections import Counter
        count = min(5, rows - depth)
        common, frequency = Counter(row_signature(cells, r, cols)
                                    for r in range(rows - count, rows)).most_common(1)[0]
        if common and frequency >= 3 and common.count("text") <= cols - 2 and "text" in common:
            signature = common
    return evidence, dict(origin=origin, bottom=ys[-1] >= bounds.height * .8, headers=headers, xs=xs,
                          signature=signature)


def column_text(page):
    """Order aligned prose across unequal columns, splitting at spanning headings."""
    if page.rotation:
        return None
    width = page.rect.width
    rows = []
    for block in page.get_text("dict", flags=0)["blocks"]:
        for line in block.get("lines", []):
            if line["dir"] != (1.0, 0.0):
                return None
            text = "".join(s["text"] for s in line["spans"]).strip()
            if text:
                left, top, right, bottom = line["bbox"]
                rows.append((top, left, right, bottom, text))
                if len(rows) > 2000:
                    return None
    rows.sort()
    sections, group = [], []
    changed = False

    def flush():
        nonlocal changed
        if not group:
            return
        columns = []
        for row in sorted(group, key=lambda r: r[1]):
            if not columns or row[1] - columns[-1][0][1] > width * .035:
                columns.append([])
            columns[-1].append(row)
        separated = all(max(r[2] for r in a) + width * .035 < b[0][1]
                        for a, b in zip(columns, columns[1:]))
        if (len(columns) in (2, 3) and separated
                and all(len(c) >= 2 for c in columns)
                and all(sum(ch.isalpha() for ch in r[4]) >= 5 for r in group)
                and max(min(r[0] for r in c) for c in columns) <
                    min(max(r[3] for r in c) for c in columns)):
            sections.extend("\n".join(r[4] for r in sorted(c)) for c in columns)
            changed = True
        else:
            sections.append("\n".join(r[4] for r in group))
        group.clear()

    for row in rows:
        if row[2] - row[1] > width * .5 or (
                abs(row[1] + row[2] - width) < width * .05
                and not any(other is not row and other[0] < row[3] and row[0] < other[3]
                            for other in rows)):
            flush()
            sections.append(row[4])
        else:
            group.append(row)
    flush()
    return "\n\n".join(sections) if changed else None


def pdf_tables(source, count):
    import pymupdf
    if source is None:
        return
    if not count:
        raise ValueError("Table evidence requires a PDF")
    output = []
    previous = None
    with pymupdf.open(source) as pdf:
        if len(pdf) != count or pdf.is_encrypted:
            raise ValueError("Unexpected PDF table source")
        for page in pdf:
            text = page.get_text(sort=True).strip()
            tables = sorted(page.find_tables().tables, key=lambda t: t.bbox[1])
            if len(tables) > 100:
                raise ValueError("Too many tables")
            last = None
            if not tables:
                text = column_text(page) or text
                tables = [None]
            for i, table in enumerate(tables, 1):
                args = (table, page.number + 1, i, page.rect, previous if i == 1 else None)
                lines, last = grid_evidence(*args) if table else ([], None)
                if not lines and len(tables) == 1:
                    fallback = ruled_grid(page)
                    if fallback:
                        lines, last = grid_evidence(*args, fallback=fallback)
                if lines:
                    text += "\n\n" + "\n".join(lines)
                if len(text) > 1000000:
                    raise ValueError("Oversized PDF page")
            previous = last
            output.append(text)
    return output


def document_text(root, word=False):
    blocks = {"p"} if word else set("p div h1 h2 h3 h4 h5 h6 li tr td section blockquote article".split())
    skip = {"del", "moveFrom"} if word else {"script", "style"}
    parts = []
    stack = [(root, False)]
    while stack:
        node, end = stack.pop()
        tag = node.tag.split("}")[-1]
        if end:
            if tag in blocks:
                parts.append("\n")
            if not word and node.tail:
                parts.append(node.tail)
            continue
        stack.append((node, True))
        if tag in skip:
            continue
        if tag in blocks or tag == "br" or word and tag == "cr":
            parts.append("\n")
        if word and tag == "tab":
            parts.append("\t")
        if node.text and (not word or tag == "t"):
            parts.append(node.text)
        stack.extend((child, False) for child in reversed(node))
    return "".join(parts)


def bundle(source, count):
    """Read a bounded text-only subset without unpacking or fetching linked resources."""
    from defusedxml.ElementTree import fromstring
    from email import policy
    from email.parser import BytesParser
    import posixpath
    from urllib.parse import unquote
    from zipfile import ZipFile

    if source is None:
        return
    kind = source.suffix.lower()
    if source.stat().st_size > 16 << 20:
        raise ValueError("Container too large")
    if kind == ".eml":
        mail = BytesParser(policy=policy.strict).parsebytes(source.read_bytes())
        part = mail.get_body(preferencelist=("plain",))
        if part is None or part.is_attachment():
            raise ValueError("Expected a plain mail body")
        body = part.get_content(errors="strict").strip()
        if not body:
            raise ValueError("Empty message")
        return [f"# EML body\n\n{body}"]
    if kind not in (".epub", ".zip", ".ofd", ".wps"):
        raise ValueError("Unsupported container")
    sections = []
    used = set()

    def add(title, content):
        if not content.strip():
            raise ValueError("Missing text")
        sections.append(f"# {title}\n\n{content.strip()}")

    with ZipFile(source) as archive:
        entries = archive.infolist()
        if len(entries) > 512 or sum(x.file_size for x in entries) > 16 << 20:
            raise ValueError("Archive budget exceeded")
        names = set()
        for entry in entries:
            name = entry.filename
            if (entry.flag_bits & 1 or name in names or entry.file_size > 4 << 20
                    or entry.orig_filename != name or any(ord(c) < 32 for c in name)
                    or name.startswith("/") or "\\" in name or ":" in name
                    or posixpath.normpath(name) != name.removesuffix("/")
                    or ".." in name.split("/")):
                raise ValueError("Unsafe archive")
            names.add(name)

        def xml(name):
            if name in used or name not in names:
                raise ValueError("Repeated or unknown part")
            used.add(name)
            return fromstring(archive.read(name), forbid_dtd=True)

        def link(base, href):
            path = unquote(href)
            if ":" in path or path.startswith("//"):
                raise ValueError("Invalid part URI")
            return posixpath.normpath(posixpath.join(posixpath.dirname(base), path)).removeprefix("/")

        if kind == ".ofd":
            root, = xml("OFD.xml").findall(".//{*}DocRoot")
            doc = link("", root.text.strip())
            for i, page in enumerate(xml(doc).findall("./{*}Pages/{*}Page"), 1):
                path = link(doc, page.attrib["BaseLoc"])
                add(f"OFD page {i} {path}", "\n".join(
                    e.text or "" for e in xml(path).iterfind(".//{*}TextCode")))
        elif kind == ".epub":
            package, = xml("META-INF/container.xml").findall(".//{*}rootfile")
            doc = package.attrib["full-path"]
            book = xml(doc)
            items = {}
            for e in book.findall("./{*}manifest/{*}item"):
                key = e.attrib["id"]
                if key in items:
                    raise ValueError("Duplicate manifest id")
                items[key] = e.attrib["href"]
            for i, ref in enumerate(book.findall("./{*}spine/{*}itemref"), 1):
                path = link(doc, items[ref.attrib["idref"]])
                body, = xml(path).findall("./{*}body")
                add(f"EPUB chapter {i} {path}", document_text(body))
        elif kind == ".wps":
            add("WPS word/document.xml", document_text(xml("word/document.xml"), word=True))
        else:
            for entry in entries:
                if not entry.is_dir():
                    if Path(entry.filename).suffix.lower() not in (".txt", ".md", ".csv"):
                        raise ValueError("Expected a flat text archive")
                    add("ZIP " + entry.filename, archive.read(entry).decode("utf-8-sig"))
    if not sections:
        raise ValueError("No readable sections")
    return ["\n\n".join(sections)]


def digital_text(layer):
    """Preserve PDFium's visual lines and remove only overlapping synthetic glyph gaps."""
    import re
    text = layer.get_text_range()
    if not text:
        return ""
    if layer.count_chars() == len(text):
        # A negative offset on the inserted space is typical of interrupted ff/fi ligatures.
        chars = list(text)
        for match in re.finditer(r"(?<=[a-z]f) (?=f[iIl][a-z])", text):
            i = match.start()
            left, _, right, _ = layer.get_charbox(i)
            if left == right and left < layer.get_charbox(i - 1)[2]:
                chars[i] = ""
        for match in re.finditer(r"(?<=[一-鿿。，；：]) (?=[一-鿿])", text):
            i = match.start()
            left, _, right, _ = layer.get_charbox(i)
            prev = layer.get_charbox(i - 1)
            following = layer.get_charbox(i + 1)
            gap = following[0] - prev[2]
            punctuation = text[i-1] in "。，；："
            limit = 1.4 * (following[3] - following[1]) if punctuation else .6 * (prev[3] - prev[1])
            if left == right and 0 <= gap < limit:
                chars[i] = ""
        text = "".join(chars)
    return "\n".join(line.strip() for line in text.splitlines() if line.strip())


def layout_rows(boxes):
    """Group by baseline, then order cells horizontally. Ignore isolated rule fragments."""
    from statistics import median
    cells = []
    for quad, word, score in boxes:
        word = word.strip()
        if not word or (len(word) <= 3 and all(c in "!！|丨·" for c in word)):
            continue
        xs, ys = zip(*quad)
        height = max(ys) - min(ys)
        if height <= 0:
            continue
        threshold = .85 if any(c.isdigit() for c in word) else .7
        if score < threshold and word != "待核":
            word += "〔待核〕"
        cells.append(((min(ys) + max(ys)) / 2, (min(xs) + max(xs)) / 2, word, height))
    if not cells:
        return []
    tolerance = .55 * median(cell[3] for cell in cells)
    rows = []
    for y, x, word, _ in sorted(cells):
        if not rows or y - anchor > tolerance:
            anchor = y
            rows.append([])
        rows[-1].append((x, word))
    return [sorted(row) for row in rows]


def horizontal_rules(binary):
    import cv2
    import numpy as np
    width = binary.shape[1]
    joined = cv2.morphologyEx(binary, cv2.MORPH_CLOSE, np.ones((1, max(3, width // 125)), np.uint8))
    rules = cv2.morphologyEx(joined, cv2.MORPH_OPEN, np.ones((1, max(12, width // 9)), np.uint8))
    indices = np.flatnonzero(rules.sum(1) > .46 * width)
    return [int(np.median(g)) for g in np.split(indices, np.where(np.diff(indices) > 8)[0] + 1) if len(g)]


def column_rules(binary, boxes):
    import numpy as np
    h, w = binary.shape
    # Vote for persistent narrow strokes along several possible scan slopes.
    best = np.zeros(w)
    for slope in range(-10, 11):
        shifts = np.rint((np.arange(h) - h / 2) * slope / 500).astype(int)
        profile = np.zeros(w)
        for shift in np.unique(shifts):
            profile += np.roll(binary[shifts == shift].sum(0), -shift)
        best = np.maximum(best, profile)
    indices = np.flatnonzero(best > h * .28)
    cuts = []
    for group in np.split(indices, np.where(np.diff(indices) > 10)[0] + 1):
        if not len(group):
            continue
        x = int(group[best[group].argmax()])
        # A weak stroke through text is more likely a stack of glyphs than a separator.
        if best[x] > h * .38 or not any(q[0][0] + 8 < x < q[1][0] - 8 for q, _, _ in boxes):
            cuts.append(x)
    return cuts


def inner_rules(binary, top, bottom, cuts):
    """Exclude a frame only where both horizontal rules terminate at that stroke."""
    import numpy as np
    import cv2
    width = binary.shape[1]
    edges = []
    for y in (top, bottom):
        strip = binary[max(0, y-4):y+5].max(axis=0, keepdims=True)
        rule = cv2.morphologyEx(strip, cv2.MORPH_OPEN, np.ones((1, width//8), np.uint8))
        ink = np.flatnonzero(rule)
        if not len(ink):
            return cuts
        edges.append((ink[0], ink[-1]))
    tolerance = max(5, width//100)
    return [x for x in cuts if not any(all(abs(x-pair[i]) <= tolerance for pair in edges) for i in (0, 1))]


def glyphs(ocr, crop):
    """CTC evidence from the pinned RapidOCR recognizer, in crop pixel coordinates."""
    import numpy as np
    height, width = crop.shape[:2]
    if not height or not width or width > height * 80:
        return []
    rec = ocr.text_rec
    normalized = rec.resize_norm_img(crop, width / height)
    logits = rec.session(normalized[None].astype(np.float32))[0][0]
    ids = logits.argmax(1)
    labels = rec.postprocess_op.character
    chars = []
    for k, idx in enumerate(ids):
        if not idx or (k and ids[k - 1] == idx):
            continue
        row = logits[k]
        second = np.argpartition(row, -2)[-2]
        chars.append((labels[idx], (k + .5) * width / len(ids), row[idx], labels[second], row[second]))
    return chars


def latin_spacing(word, crop, ocr):
    import re
    if not re.search(r"[A-Za-z]{8}", word):
        return word
    chars = glyphs(ocr, crop)
    if "".join(g[0] for g in chars) != word:
        return word
    h = crop.shape[0]
    ink = (crop < 155).any(axis=(0, 2))
    result = []
    for i, (letter, x, *_) in enumerate(chars):
        if i and re.fullmatch("[A-Za-z]{2}", word[i-1:i+1]):
            prev = chars[i-1][1]
            if x - prev > .82 * h and not ink[int((prev+x)/2-.12*h):int((prev+x)/2+.12*h)].any():
                result.append(" ")
        result.append(letter)
    return "".join(result)


def header_reading(word, image, rect, ocr):
    """Check ambiguous CJK labels against independent padded glyph crops."""
    import re
    x, y, r, b = rect
    h = b - y
    step = (r - x) / len(word)
    if not (.8 * h <= step <= 1.25 * h and re.fullmatch("[一-鿿]{2,12}", word)):
        return word
    chars = glyphs(ocr, image[y:b, x:r])
    if "".join(g[0] for g in chars) != word:
        return word
    result = list(word)
    for i, (_, center, score, other, probability) in enumerate(chars):
        if score > .89 or probability < .12 or not re.fullmatch("[一-鿿]", other):
            continue
        if abs(center - (i + .5) * step) > .28 * step:
            continue
        votes = []
        for pad in (.08, .11, .15):
            dx, dy = round(pad * step), round(.15 * h)
            crop = image[max(0, y-dy):b+dy, max(0, x+round(i*step)-dx):x+round((i+1)*step)+dx]
            reading, _ = ocr(crop, use_det=False, use_cls=False)
            if reading and reading[0][0] == other:
                votes.append(reading[0][1])
        if len(votes) == 3 and max(votes) > .9:
            result[i] = other
    return "".join(result)


def decimal_reading(quad, word, image, ocr):
    import cv2
    import re
    from collections import Counter
    # Use the common horizontal extent of both edges to exclude skewed margins.
    a, b, c, d = quad
    x, r = int(max(a[0], d[0])), int(min(b[0], c[0]))
    crop = image[max(0, int(min(a[1], b[1]))):int(max(c[1], d[1])), max(0, x):r]
    if not crop.size:
        return word
    votes = Counter()
    for scale in (1., .75, 1.35, 1.75):
        view = cv2.resize(crop, None, fx=scale, fy=1)
        readings, _ = ocr(view, use_det=False, use_cls=False)
        if readings:
            value, score = readings[0]
            if score >= .8 and re.fullmatch(r"\d+\.\d+", value) and value.index(".") == word.index("."):
                if len(value) == len(word) and sum(a != b for a, b in zip(value, word)) == 1:
                    votes[value] += 1
    return next((v for v, n in votes.items() if n >= 3), word)


def caption_boxes(items, image, ocr):
    """Re-read widely tracked captions as a line, including undetected end glyphs."""
    import re
    import numpy as np
    if not items:
        return items
    bottom = max(sum(p[1] for p in q)/4 for q, _, _ in items)
    line = [item for item in items if abs(sum(p[1] for p in item[0])/4 - bottom) < 18]
    line.sort(key=lambda item: item[0][0][0])
    if len(line) < 4 or not re.fullmatch(r"(?:表|Table)\s*\d+[.．]?", line[0][1], re.I):
        return items
    fragments = line[1:]
    xs, ys = zip(*(p for q, _, _ in fragments for p in q))
    y, b = int(min(ys)), int(max(ys))
    h = b - y
    if h < 8 or y < 0:
        return items
    x = max(int(line[0][0][1][0])+1, int(min(xs))-3*h)
    r = min(image.shape[1], int(max(xs))+3*h)
    strip = image[y:b, x:r]
    ink = np.flatnonzero((strip < 160).any(2).sum(0) >= .1*h)
    if not len(ink):
        return items
    left, right = x+int(ink[0]), x+int(ink[-1])+1
    results, _ = ocr(image[y:b, left:right], use_det=False, use_cls=False)
    original = re.sub(r"\W", "", "".join(w for _, w, _ in fragments))
    if not results or not original:
        return items
    title, score = results[0]
    if score < .9 or original not in title or len(title) > len(original)+3:
        return items
    quad = [(left, y), (right, y), (right, b), (left, b)]
    return [item for item in items if item not in fragments] + [(quad, title, score)]


def line_spans(items, width):
    """Estimate line extents, keeping original boxes for final transcription."""
    from statistics import median
    height = median(q[2][1]-q[0][1] for q, _, _ in items)
    if height <= 0:
        return []
    spans = []
    for side in (0, 1):
        fragments = []
        for q, _, _ in items:
            x, y = zip(*q)
            if (side == 0 and max(x) < width/2) or (side == 1 and min(x) > width/2):
                fragments.append((sum(y)/4, min(x), max(x)))
        lines = []
        for y, x, r in sorted(fragments):
            if not lines or y-lines[-1][0] > .5*height:
                lines.append((y, []))
            lines[-1][1].append((x, r))
        for y, intervals in lines:
            start = end = None
            for x, r in sorted(intervals):
                if start is None or x-end > 1.5*height:
                    start = x
                end = max(end or r, r)
                if end-start >= .23*width:
                    spans.append((side, y, start, end))
                    break
    return spans


def reading_blocks(items, width):
    """Separate sustained two-column text below a shared title and above a footer."""
    from statistics import median
    if len(items) < 8:
        return [items]
    mid = width / 2
    def center(item):
        return sum(p[1] for p in item[0])/4

    spans = line_spans(items, width)
    left = [s for s in spans if s[0] == 0]
    right = [s for s in spans if s[0] == 1]
    if min(len(left), len(right)) < 4:
        return [items]
    gutter = min(s[2] for s in right) - max(s[3] for s in left)
    height = median(q[2][1]-q[0][1] for q, _, _ in items)
    if gutter < .65 * height or height <= 0:
        return [items]
    top, end = min(s[1] for s in spans)-height/2, max(s[1] for s in spans)+height/2
    overlap = min(left[-1][1], right[-1][1]) - max(left[0][1], right[0][1])
    if overlap < 2*height:
        return [items]
    body = [i for i in items if top <= center(i) <= end]
    if any(i[0][0][0] < mid < i[0][1][0] for i in body):
        return [items]
    return [[i for i in items if center(i) < top], [i for i in body if i[0][1][0] <= mid],
            [i for i in body if i[0][1][0] > mid], [i for i in items if center(i) > end]]


def column_reading(word, image, rect, ocr, peers):
    """Use repeated values in the same column only if padded OCR confirms them."""
    import re
    x, y, r, b = rect
    label = re.fullmatch("[一-鿿]{2,12}", word)
    mixed = re.fullmatch(r"(?=.*\d)(?=.*[A-Za-z])[A-Za-z0-9]+", word)
    if not label and len(word) != 1 and not mixed:
        return word
    votes = []
    for ratio in (0, .07, .13, .2):
        pad = round((b-y) * ratio)
        crop = image[max(0, y-pad):b+pad, max(0, x-pad):r+pad]
        if not crop.size:
            continue
        result, _ = ocr(crop, use_det=False, use_cls=False)
        if not result:
            continue
        value, certainty = result[0]
        if len(value) != len(word) or sum(a != b for a, b in zip(value, word)) != 1:
            continue
        if mixed and value.isdecimal() and certainty >= .7 and peers.count(value) >= 2:
            votes.append(value)
        elif certainty >= .94 and (peers.count(value) >= 2 or (label and re.fullmatch("[一-鿿]+", value))):
            votes.append(value)
    required = 2 if mixed else 3
    return next((v for v in votes if votes.count(v) >= required), word)


def cell_boxes(boxes, cuts, image, ocr):
    """Re-read numeric runs spanning ruled cells, never divide a string by character count."""
    import cv2
    import re
    from bisect import bisect_left
    columns = [[] for _ in range(len(cuts)+1)]
    for q, value, confidence in boxes:
        if confidence >= .85:
            columns[bisect_left(cuts, sum(p[0] for p in q)/4)].append(value)
    header_bottom = min((q[0][1] for q, _, _ in boxes), default=0) + 32
    for quad, word, score in boxes:
        xs, ys = zip(*quad)
        left, right = int(min(xs)), int(max(xs))
        top, bottom = max(0, int(min(ys))), int(max(ys))
        interior = [x for x in cuts if left + 18 < x < right - 18]
        numeric = any(c.isdigit() for c in word)
        touching = numeric and any(abs(x - left) < 9 or abs(x - right) < 9 for x in cuts)
        if not numeric or not (interior or touching):
            if score < .9 and word and not word.isdecimal():
                peers = columns[bisect_left(cuts, (left+right)/2)]
                word = column_reading(word, image, (left, top, right, bottom), ocr, peers)
            if not numeric and word and top <= header_bottom and score < .99:
                word = header_reading(word, image, (left, top, right, bottom), ocr)
            if score < .85 and re.fullmatch(r"\d+\.\d+", word):
                word = decimal_reading(quad, word, image, ocr)
            yield quad, word, score
            continue
        edges = [max([left - 5, *(x for x in cuts if x <= left + 12)]), *interior,
                 min([right + 5, *(x for x in cuts if x >= right - 12)])]
        for a, b in zip(edges, edges[1:]):
            crop = image[top:bottom, max(0, a + 5):b - 5]
            if not crop.size:
                continue
            padded = cv2.copyMakeBorder(crop, 3, 3, 4, 4, cv2.BORDER_CONSTANT, value=(255, 255, 255))
            results, _ = ocr(padded, use_det=False, use_cls=False)
            value, confidence = results[0] if results else ("", 0)
            points = [(a, top), (b, top), (b, bottom), (a, bottom)]
            yield points, value if confidence >= .6 else "待核", confidence


def render_grid(rows, cuts):
    from bisect import bisect_left
    grid = []
    for row in rows:
        slots = [[] for _ in range(len(cuts) + 1)]
        for x, value in row:
            slots[bisect_left(cuts, x)].append(value.replace("|", r"\|"))
        if len(row) == 1 and grid:
            # Wrapped notes remain in their own column.
            col = bisect_left(cuts, row[0][0])
            grid[-1][col] = (grid[-1][col] + " " + slots[col][0]).strip()
        else:
            grid.append([" ".join(slot) for slot in slots])
    if len(grid) < 2:
        return ""
    grid.insert(1, ["---"] * (len(cuts) + 1))
    return "\n".join("| " + " | ".join(row) + " |" for row in grid)


def grid_confirms(grid, text, original, candidate):
    """Require a unique percentage in a rate column and its paired observation in prose."""
    import re
    rows = [[c.strip().replace(" ", "") for c in line.strip("|").split("|")] for line in grid.splitlines()]
    if len(rows) < 3 or not re.search(r"率[^\d]{0,4}" + re.escape(original), text):
        return False
    rates = [(i, j) for i, row in enumerate(rows[2:], 2) for j, v in enumerate(row)
             if re.fullmatch(r"\d+(?:\.\d+)?[%％]", v)]
    if len(rates) != 1:
        return False
    i, j = rates[0]
    if not 0 < j < len(rows[0]) or rows[i][j] != candidate:
        return False
    heading = rows[0][j]
    if not heading.endswith("率") or len(heading) < 2 or heading[-2:] not in text:
        return False
    return any(value == candidate[:-1] and key.isdecimal() and key in re.findall(r"\d+", text)
               for key, value in zip(rows[0][:j], rows[i][:j]))


def upper_mark(image, right, top, height):
    """Look for a small raised mark cut off at the end of a title box."""
    import cv2
    region = image[max(0, top-height//5):top+height//2, max(0, right-height//4):right+height//3]
    if not region.size:
        return False
    stats = cv2.connectedComponentsWithStats((region[:, :, 0] < 155).astype("uint8"))[2]
    for x, y, w, h, area in stats[1:]:
        if x == 0 or y == 0 or x+w >= region.shape[1] or y+h >= region.shape[0]:
            continue
        if .14*height < h < .42*height and .75*h < w < 1.35*h and .35 < area/(w*h) < .78:
            return True
    return False


def repeated_terms(pages):
    """Index recurring three-character contexts in previously read prose."""
    import re
    from collections import Counter
    counts = Counter()
    for page in pages[-12:]:
        for line in page.splitlines():
            if not line.startswith("|"):
                counts.update(re.findall(r"(?=([一-鿿]{3}))", line))
    contexts = {}
    for token, count in counts.most_common(512):
        if count < 6:
            break
        key = token[0]+token[2]
        contexts[key] = token[1] if key not in contexts else None
    return contexts


def verify_term(word, contexts, crop, ocr):
    """A frequent spelling must also be a visual runner-up for the disputed glyph."""
    candidates = []
    for i in range(1, len(word)-1):
        other = contexts.get(word[i-1]+word[i+1])
        if other and other != word[i] and "一" <= word[i] <= "鿿":
            candidates.append((i, other))
    if not candidates:
        return word
    chars = glyphs(ocr, crop)
    result = list(word)
    for i, other in candidates:
        if "".join(c[0] for c in chars[i-1:i+2]) != word[i-1:i+2]:
            continue
        if chars[i][3] == other and chars[i][4] >= .03:
            result[i] = other
    return "".join(result)


def heading_number(word, crop, ocr):
    """Thin ink spread in a suspected list prefix. Preserve the entire label."""
    import cv2
    import numpy as np
    import re
    votes = []
    for fraction in (.04, .06, .08):
        size = max(2, round(crop.shape[0]*fraction))
        thin = cv2.dilate(crop, np.ones((size, size), np.uint8))
        values, _ = ocr(thin, use_det=False, use_cls=False)
        if values:
            value, score = values[0]
            if score >= .92 and re.fullmatch("[一二三四五六七八九十]、.+", value) and value[1:] == word[1:]:
                votes.append(value)
    return votes[0] if len(votes) >= 2 and len(set(votes)) == 1 else word


def prose_marks(boxes, image, ocr, layer, contexts=None):
    import re
    from statistics import median
    height = median((q[2][1]-q[0][1] for q, _, _ in boxes)) if boxes else 0
    has_note = any(w.startswith("*") for _, w, _ in boxes)
    native = "".join(layer.split())
    for q, word, score in boxes:
        xs, ys = zip(*q)
        x, y, r, b = int(min(xs)), int(min(ys)), int(max(xs)), int(max(ys))
        if has_note and word.endswith(("?", "？")) and b-y > 1.35*height and upper_mark(image, r, y, b-y):
            word = word[:-1] + "*"
        if contexts and len(word) >= 8:
            word = verify_term(word, contexts, image[max(0, y):b, max(0, x):r], ocr)
        if score < .94 and re.fullmatch("[一-鿿]、.{2,22}", word) and word[0] not in "一二三四五六七八九十":
            pad = round(.12*(b-y))
            word = heading_number(word, image[max(0, y-pad):b+pad, max(0, x-pad):r+pad], ocr)
        # Some PDFium deployments cannot decode the hidden CJK layer. Require
        # three agreeing padded views when no native characters are available.
        if re.search("[一-鿿]-[一-鿿]", word):
            views = []
            for ratio in (.15, .2, .25):
                pad = round(ratio*(b-y))
                crop = image[max(0, y-pad):b+pad, max(0, x-pad):r+pad]
                results, _ = ocr(crop, use_det=False, use_cls=False)
                if results and results[0][1] >= .94:
                    views.append(results[0][0])
            for match in re.finditer("[一-鿿]{2}-[一-鿿]{2}", word):
                candidate = match[0].replace("-", "" if match[0][3] == "一" else "一")
                votes = sum(candidate in view for view in views)
                if (votes and candidate in native) or (votes == 3 and match[0] not in native):
                    word = word.replace(match[0], candidate, 1)
        yield q, word, score


def expand_corner(items, cut, top, image, ocr):
    """Re-read a lone first-row character above a diagonally divided corner cell."""
    import re
    if not items:
        return items
    corner = [(q, w) for q, w, _ in items if q[1][0] < cut and q[0][1] < top+(q[2][1]-q[0][1])]
    if len(corner) != 1:
        return items
    q, original = corner[0]
    if not re.fullmatch("[一-鿿]", original):
        return items
    h = round(q[2][1]-q[0][1])
    left, right = round(q[0][0]-.15*h), cut-6
    if h < 12 or not 2*h < right-left < 6*h:
        return items
    # A lower-left label and an empty upper-right gap distinguish a split corner.
    if not any(p[0][0] < left-h and q[2][1] <= p[0][1] < top+3*h for p, _, _ in items):
        return items
    if any(p[0][0] < right and p[1][0] > q[1][0] and p[0][1] < top+2*h for p, _, _ in items):
        return items
    votes = []
    for pad in (.12, .22, .32):
        start = max(top+4, round(q[0][1]-h*pad))
        crop = image[start:start+round(1.62*h), max(0, left):right]
        if not crop.size:
            continue
        values, _ = ocr(crop, use_det=False, use_cls=False)
        if values:
            value, score = values[0]
            if score > .9 and value.startswith(original) and re.fullmatch("[一-鿿]{2,3}", value):
                votes.append(value)
    if len(votes) != 3 or len(set(votes)) != 1:
        return items
    return [(p, votes[0] if p == q else w, s) for p, w, s in items]


def merged_punctuation(ocr, crop, text, rate):
    """Ignore weak punctuation sharing a CTC position interval with a recovered digit."""
    chars = glyphs(ocr, crop)
    if "".join(g[0] for g in chars) != text:
        return text
    at = text.find(rate)
    if at < 1 or text[at-1] not in ":：":
        return text
    mark, digit = chars[at-1], chars[at]
    if mark[2] < .65 and digit[2] < .6 and digit[1]-mark[1] < .23*crop.shape[0]:
        return text[:at-1] + text[at:]
    return text


def check_percentages(items, image, ocr, previous_grid=""):
    """Expose conflicting numeric readings without silently substituting a guess."""
    import re
    pattern = r"\d+(?:[.．]\d+)?[%％]"
    for quad, word, score in items:
        if re.search("[A-Za-z]{8}", word):
            xs, ys = zip(*quad)
            crop = image[max(0, int(min(ys))):int(max(ys)), max(0, int(min(xs))):int(max(xs))]
            word = latin_spacing(word, crop, ocr)
        values = re.findall(pattern, word)
        if values and len(word) > 8:
            xs, ys = zip(*quad)
            crop = image[max(0, int(min(ys))):int(max(ys)), max(0, int(min(xs))):int(max(xs))]
            if crop.size:
                results, _ = ocr(crop, use_det=False, use_cls=False)
                if results:
                    alternate, confidence = results[0]
                    other = re.findall(pattern, alternate)
                    if (confidence >= .9 and other != values and len(values) == len(other)
                            and re.sub(pattern, "", alternate) == re.sub(pattern, "", word)):
                        changes = [(a, b) for a, b in zip(values, other) if a != b]
                        if len(changes) == 1 and grid_confirms(previous_grid, word, *changes[0]):
                            word = merged_punctuation(ocr, crop, alternate, changes[0][1])
                        else:
                            word += "〔百分比待核，复读为 " + "、".join(other) + "〕"
        yield quad, word, score


SERVER_HASH = "e09385400eaaaef34ceff54aeb7c4f0f1fe014c27fa8b9905d4709b65746562a"
SERVER_FILE = "ch_PP-OCRv5_rec_server.onnx"


def server_model(ocr, path):
    """Use only the deployment's pinned, self-contained model and CTC alphabet."""
    from types import SimpleNamespace
    with path.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != SERVER_HASH:
            raise ValueError("Unexpected OCR recognition model")
    recognizer = type(ocr.text_rec)(dict(model_path=str(path), intra_op_num_threads=3,
                                         inter_op_num_threads=1, rec_img_shape=[3, 48, 320], rec_batch_num=1))
    return SimpleNamespace(text_rec=recognizer)


def second_reading(model, image):
    if not image.size or image.shape[1] > 48*image.shape[0] or image.shape[0] > 8*image.shape[1]:
        return "", 0.
    text, score = model.text_rec([image])[0][0]
    return text.strip(), float(score)


def reconcile_heading(word, chars):
    """Only revise aligned Han glyphs. A weak rare glyph needs repeated local support."""
    import re
    import unicodedata
    proposal = "".join(g[0] for g in chars)
    if len(proposal) not in (len(word), len(word)+1):
        return word
    boundary = re.search("[：:]", word)
    if not boundary or proposal[boundary.start()] not in ":：":
        return word
    normalize = lambda c: unicodedata.normalize("NFKC", c)
    changes = [i for i, c in enumerate(word) if normalize(c) != normalize(proposal[i])]
    if len(changes) > max(3, len(word)//6):
        return word
    output = list(word)
    for i in changes:
        c = proposal[i]
        if not re.fullmatch("[一-鿿]{2}", word[i]+c):
            continue
        repeated = (i > 0 and proposal.count(proposal[i-1:i+1]) >= 2 and
                    any(j != i and g[0] == c and g[2] >= .9 for j, g in enumerate(chars)))
        if repeated or (i < boundary.start() and chars[i][2] >= .97 and c in word[:boundary.start()]):
            output[i] = c
    if len(proposal) > len(word) and chars[-1][2] >= .9 and proposal[-1] in output[:boundary.start()]:
        output.append(proposal[-1])
    # The same term may close several clauses. Require the heading and a
    # high-confidence occurrence in the body before reconciling a damaged one.
    for i in changes:
        if i <= boundary.start() or chars[i][2] >= .5 or i+1 >= len(word) or word[i+1] not in "，。；":
            continue
        if not re.fullmatch("[一-鿿]{2}", word[i-1:i+1]):
            continue
        matches = {output[k] for k in range(1, boundary.start()) if output[k-1] == word[i-1]
                   and any(j != i and g[2] >= .95 and proposal[j-1:j+1] == word[i-1]+output[k]
                           for j, g in enumerate(chars) if j > boundary.start())}
        if len(matches) == 1 and len(proposal) > len(word) and proposal[-1] in matches:
            output[i] = proposal[-1]
    return "".join(output)


def resolve_readings(word, score, readings):
    """Do not accept changes to existing digits or infer a missing decimal from confidence alone."""
    import re
    import unicodedata
    def normalized(s):
        return unicodedata.normalize("NFKC", s).replace(" ", "")
    def digits(s):
        return re.sub(r"\D", "", s)
    original = normalized(word)
    for value, trust in readings:
        if normalized(value) == original and trust >= .85:
            return word, max(score, trust)
        if re.fullmatch(r"0\.\d+", original) and normalized(value) == original[1:] and trust >= .85:
            return word, trust
    if len(readings) < 2:
        return word, score
    (first, a), (second, b) = readings[:2]
    value = normalized(first)
    if not value or value != normalized(second) or min(a, b) < .75 or max(a, b) < .85:
        return word, score
    if digits(original):
        if digits(value) != digits(original):
            # A letter in a digit position can be recovered, but existing digits are immutable.
            if not (len(original) == len(value) and min(a, b) >= .92 and
                    all(u == v or (u.isalpha() and v.isdigit()) for u, v in zip(original, value))):
                return word, score
        if not re.fullmatch(r"\d+(?:[.×-]\d+)?", value):
            return word, score
        if re.fullmatch(r"\d+(?:[.×-]\d+)?", original):
            return word, score
        if "." in value and not any(p in original for p in ".,"):
            return word, score
    elif not (len(original) == len(value) == 1 and re.fullmatch("[一-鿿]", value)) and not (
            min(a, b) >= .96 and len(original) == len(value) and re.fullmatch("[一-鿿]{2,6}", value)
            and sum(x != y for x, y in zip(original, value)) == 1):
        return word, score
    return first, max(a, b)


def read_scale(crop, model):
    """Recover a fused arithmetic scale only when every printed tick can be read."""
    import numpy as np
    import re
    h, width = crop.shape[:2]
    mask = crop[:, :, 0] < 160
    lines = np.flatnonzero(mask.sum(1) > .44*width)
    if len(lines) and lines[-1] < .55*h:
        crop = crop[lines[-1]+1:]
        mask = crop[:, :, 0] < 160
        h = len(crop)
    ink = np.flatnonzero(mask.sum(0) >= 2)
    groups = [p for p in np.split(ink, np.where(np.diff(ink) > max(4, .3*h))[0]+1)
              if len(p) >= max(4, .12*h)]
    if not 4 <= len(groups) <= 18:
        return None
    positions = [(p[0]+p[-1])/2 for p in groups[:-1]]
    gaps = np.diff(positions)
    if min(gaps) <= 0 or max(gaps) > 1.5*min(gaps):
        return None
    parts = [second_reading(model, crop[:, max(0, p[0]-4):p[-1]+5]) for p in groups]
    if min(score for _, score in parts) < .8 or not re.fullmatch("[一-鿿]{1,6}", parts[-1][0]):
        return None
    ticks = [value for value, _ in parts[:-1]]
    if not all(re.fullmatch("[0-9]{1,6}", s) for s in ticks):
        return None
    steps = np.diff([int(s) for s in ticks])
    if not steps[0] or len(set(steps)) != 1:
        return None
    return " ".join(value for value, _ in parts), sum(s for _, s in parts)/len(parts)


def partial_cell(items):
    """Ignore an undecoded border sliver already covered by a wider cell on the same row."""
    for q, word, score in items:
        if word == "待核":
            x, y = q[0]
            r, b = q[2]
            if r-x <= 1.1*(b-y) and any(
                    other != word and confidence >= .7 and p[0][0] < x and p[1][0] >= r-.35*(b-y)
                    and p[0][1] <= y+.3*(b-y) and p[2][1] >= b-.3*(b-y)
                    for p, other, confidence in items):
                continue
        yield q, word, score


def vertical_close(items, q, crop):
    """Confirm a vertical closing parenthesis by the preceding open unit and bowl shape."""
    import numpy as np
    x, y = q[0]
    r, b = q[2]
    if not any(w.startswith(("（", "(")) and len(w) > 1 and abs(p[0][0]-x) < (r-x)/2
               and abs(p[2][1]-y) < b-y and s >= .9 for p, w, s in items):
        return False
    mask = crop[:, :, 0] < 160
    thirds = [np.nonzero(part)[0] for part in np.array_split(mask, 3, axis=1)]
    return all(len(a) for a in thirds) and np.mean(thirds[1]) > max(np.mean(thirds[0]), np.mean(thirds[2]))+1


def axis_decimal(items, quad, readings):
    """Restore a faint point only when the server reads the digits and both anchors agree."""
    from decimal import Decimal
    import re
    x, y = (sum(p[j] for p in quad)/4 for j in (0, 1))
    h = max(p[1] for p in quad)-min(p[1] for p in quad)
    anchors = []
    for q, text, confidence in items:
        if confidence < .85 or not re.fullmatch(r"\d\.\d", text):
            continue
        offset = sum(p[1] for p in q)/4-y
        if abs(sum(p[0] for p in q)/4-x) < .7*h and h < abs(offset) < 10*h:
            anchors.append((offset, Decimal(text), confidence))
    if len(anchors) != 2:
        return None
    (a, start, c1), (b, end, c2) = sorted(anchors)
    if not a < 0 < b or start == end:
        return None
    fraction = -a/(b-a)
    offsets = sorted(sum(p[1] for p in q)/4-y for q, _, _ in items
                     if abs(sum(p[0] for p in q)/4-x) < .7*h and a <= sum(p[1] for p in q)/4-y <= b)
    steps = len(offsets)-1
    if not 2 <= steps <= 6 or any(abs((v-a)*steps/(b-a)-k) > .12 for k, v in enumerate(offsets)):
        return None
    value = start + (end-start)*round(fraction*steps)/steps
    if value != value.quantize(Decimal(".1")):
        return None
    label = format(value, ".1f")
    for candidate, trust in readings:
        if candidate == label.replace(".", "") and trust >= .93:
            return label, min(c1, c2, trust)
    return None


def footer_reading(crop, word, model):
    import re
    chars = glyphs(model, crop)
    digits = [(c, score) for c, _, score, *_ in chars if c.isdecimal()]
    if (digits and "".join(c for c, _ in digits) == re.sub(r"\D", "", word)
            and all(c.isdecimal() or not c.isalnum() or score < .3 for c, _, score, *_ in chars)):
        return min(score for _, score in digits)
    return 0


def integer_scale(items, q, word, model, image):
    """Require matching neighbors, equal spacing and an independent read of all digits."""
    x, y = (sum(p[j] for p in q)/4 for j in (0, 1))
    h = max(p[1] for p in q)-min(p[1] for p in q)
    anchors = sorted((sum(p[1] for p in points)/4, int(label))
                     for points, label, _ in items if label.isdecimal() and len(label) <= 4
                     and abs(sum(p[0] for p in points)/4-x) < h*.5 and 0 < y-sum(p[1] for p in points)/4 < 6*h)
    if len(anchors) < 2:
        return None
    (a, first), (b, second) = anchors[-2:]
    if first == second or second-first != int(word)-second or abs((y-b)-(b-a)) > .25*(b-a):
        return None
    xs, ys = zip(*q)
    pad = round(.2*h)
    area = image[max(0, int(min(ys))-pad):int(max(ys))+pad, max(0, int(min(xs))-pad):int(max(xs))+pad]
    import cv2
    return second_reading(model, cv2.resize(area, None, fx=1.3, fy=1))


def recurring_pairs(pages):
    """Candidate vocabulary for figure legends from the preceding prose only."""
    from collections import Counter
    import re
    counts = Counter()
    for page in pages[-2:]:
        for line in page.splitlines():
            if len(line) > 12 and not line.startswith("|"):
                counts.update(re.findall(r"(?=([一-鿿]{2}))", line))
    return [pair for pair, count in counts.most_common(256) if count >= 2]


def legend_candidate(model, crop, pairs):
    """A constrained hypothesis, never grounds for clearing a review flag."""
    import numpy as np
    rec = model.text_rec
    data = rec.resize_norm_img(crop, crop.shape[1]/crop.shape[0])
    probabilities = rec.session(data[None].astype(np.float32))[0][0]
    alphabet = {c: i for i, c in enumerate(rec.postprocess_op.character)}
    candidates = []
    for pair in pairs:
        if any(c not in alphabet for c in pair):
            continue
        left, right = (probabilities[:, alphabet[c]] for c in pair)
        if left.argmax()+1 >= right.argmax() or min(left.max(), right.max()) < .003:
            continue
        candidates.append((left.max()*right.max(), pair))
    candidates.sort(reverse=True)
    if not candidates or candidates[0][0] < .0008:
        return None
    if len(candidates) > 1 and candidates[0][0] < 4*candidates[1][0]:
        return None
    return candidates[0][1]


def restore_omission(word, terms, readings):
    """Accept a single missing Han glyph, with no substitutions or numeric edits."""
    if len(readings) < 2 or len({s for s, _ in readings}) != 1 or min(p for _, p in readings) < .96:
        return word
    longer = readings[0][0]
    if len(longer) != len(word)+1:
        return word
    for i, c in enumerate(longer):
        if (c in terms and "一" <= c <= "鿿" and longer[:i]+longer[i+1:] == word
                and (not i or longer[i-1] != c) and longer[i+1:i+2] != c):
            return longer
    return word


def cross_read(boxes, image, model, pairs=()):
    import cv2
    import re
    boxes = list(boxes)
    terms, lines_left = set(), 0
    for quad, word, score in boxes:
        weak = score < (.85 if any(c.isdigit() for c in word) else .7)
        heading = re.match(r"^[（(][一二三四五六七八九十\d]+[）)][一-鿿]{4,16}[:：]", word)
        if re.match(r"^[（(][一-鿿\d]+[）)]", word):
            terms, lines_left = set(), 0
        follow_up = terms and lines_left > 0 and len(word) >= 8
        if follow_up:
            lines_left -= 1
        if model is None or not (weak or heading or follow_up):
            yield quad, word, score
            continue
        xs, ys = zip(*quad)
        x, y, r, b = int(min(xs)), int(min(ys)), int(max(xs)), int(max(ys))
        crop = image[max(0, y):b, max(0, x):r]
        if not crop.size:
            yield quad, word, score
            continue
        if heading:
            restored = reconcile_heading(word, glyphs(model, crop))
            # Only a novel glyph with repeated support can trigger a short look-ahead.
            terms = {c for c in restored[:heading.end()] if c not in word and restored.count(c) >= 2}
            lines_left = 4
            word = restored
        elif follow_up and not weak:
            first = second_reading(model, crop)
            if len(first[0]) == len(word)+1 and first[1] >= .96:
                margin = max(2, round((b-y)*.1))
                larger = image[max(0, y-margin):b+margin, max(0, x-margin):r+margin]
                word = restore_omission(word, terms, [first, second_reading(model, larger)])
        elif weak:
            if y > image.shape[0]*.9 and re.fullmatch(r"[.·]\s*\d{1,5}\s*[·.]?", word):
                confidence = footer_reading(crop, word, model)
                if confidence >= .85:
                    yield quad, word, confidence
                    continue
            if word in ("（", "(") and vertical_close(boxes, quad, crop):
                import numpy as np
                margin = max(2, round((b-y)/4))
                expanded = image[max(0, y-margin):b+margin, max(0, x-margin):r+margin]
                mark, confidence = second_reading(model, cv2.resize(np.rot90(expanded), None, fx=.7, fy=1))
                if mark in (")", "）"):
                    word = "）"
                    score = max(score, confidence)
                    if score >= .7:
                        yield quad, word, score
                        continue
            if r-x > 5*(b-y) and any(c.isdigit() for c in word):
                scale = read_scale(crop, model)
                if scale:
                    yield quad, *scale
                    continue
            readings = [second_reading(model, crop)]
            if re.fullmatch("[0-9a-zA-Z]{2}", word) and len(boxes) >= 4:
                if word.startswith("0"):
                    readings.append(second_reading(model, cv2.resize(crop, None, fx=.7, fy=1)))
                axis = axis_decimal(boxes, quad, readings)
                if axis:
                    yield quad, *axis
                    continue
            value, trust = resolve_readings(word, score, readings)
            if trust == score:
                pad = max(3, round(min(b-y, r-x)*.1))
                expanded = image[max(0, y-pad):b+pad, max(0, x-pad):r+pad]
                readings.append(second_reading(model, expanded))
                value, trust = resolve_readings(word, score, readings)
            if trust == score and word.isdecimal() and len(word) <= 3:
                wider = image[max(0, y-6):b+6, max(0, x-6):r+6]
                extra = second_reading(model, wider)
                value, trust = resolve_readings(word, score, [extra, *readings])
                if (len(word) > 1 and extra[0] == readings[-1][0] and min(extra[1], readings[-1][1]) > .95
                        and re.fullmatch(word[:-1]+"[一-鿿]", extra[0]) and extra[0] == readings[0][0]):
                    value, trust = extra
                if trust == score:
                    verified = integer_scale(boxes, quad, word, model, image)
                    if verified and verified[0] == word and verified[1] >= .85:
                        value, trust = verified
            if trust == score and re.fullmatch("[一-鿿][。！？]", word):
                # A final glyph wrapped onto a line of its own often lacks context.
                margin = round((b-y)*.24)
                region = image[max(0, y-margin):b+margin, max(0, x-margin):r+margin]
                last, certainty = second_reading(model, region)
                if (certainty >= .85 and len(last) == 2 and last[1] == word[1]
                        and all(v == last and s >= .65 for v, s in readings)):
                    value, trust = last, certainty
            if trust == score and r-x > 4*(b-y) and "-" in word:
                import numpy as np
                ink = np.flatnonzero((crop[:, :, 0] < 160).sum(0) > 1)
                if len(ink) and max(np.diff(ink), default=0) > .3*(b-y):
                    edge = ink[np.argmax(np.diff(ink))+1]
                    right = crop[:, max(0, edge-4):]
                    value, trust = resolve_readings(word, score, [second_reading(model, right), *readings])
            if trust == score and pairs and re.fullmatch("[一-鿿]{1,2}", word) and 1.6 < (r-x)/(b-y) < 3.5:
                candidate = legend_candidate(model, crop, pairs)
                if candidate:
                    value = candidate
            word, score = value, trust
        yield quad, word, score


def layout_markdown(boxes, image, ocr, layer="", contexts=None, model=None, pairs=()):
    import cv2
    binary = (cv2.cvtColor(image, cv2.COLOR_BGR2GRAY) < 185).astype("uint8")
    rules = horizontal_rules(binary)
    if len(rules) > 200 or len(boxes) > 5000:
        raise ValueError("Excessive page layout complexity")
    boxes = list(prose_marks(boxes, image, ocr, layer, contexts))
    bands = []
    for top, bottom in zip(rules, rules[1:]):
        if bottom - top < 45:
            continue
        strip = binary[top + 4:bottom - 4]
        # Text between separate tables must not be incorporated into either grid.
        if any(q[1][0] - q[0][0] > image.shape[1] * .55 and top < q[0][1] < bottom
               for q, _, _ in boxes):
            continue
        if len(column_rules(strip, boxes)) < 2:
            continue
        if bands and top == bands[-1][1]:
            bands[-1] = (bands[-1][0], bottom)
        else:
            bands.append((top, bottom))

    previous = ""

    def prose(items):
        checked = list(cross_read(check_percentages(items, image, ocr, previous), image, model, pairs))
        blocks = reading_blocks(checked, image.shape[1])
        return "\n".join("  ".join(word for _, word in row) for block in blocks for row in layout_rows(block))

    def center(item):
        return sum(p[1] for p in item[0]) / 4

    parts = []
    for top, bottom in bands:
        items = [box for box in boxes if top < center(box) < bottom]
        cuts = inner_rules(binary, top, bottom, column_rules(binary[top + 5:bottom - 5], items))
        if not 2 <= len(cuts) <= 39:
            continue
        # Discard narrow OCR detections of a vertical separator itself.
        clean = [item for item in items if not any(
            item[0][0][0] - 5 <= x <= item[0][1][0] + 5 and item[0][1][0] - item[0][0][0] < 32
            for x in cuts)]
        clean = expand_corner(clean, cuts[0], top, image, ocr)
        cells = cell_boxes(clean, cuts, image, ocr)
        if model is not None:
            cells = partial_cell(list(cells))
        grid = render_grid(layout_rows(cross_read(cells, image, model)), cuts)
        if grid:
            before = [box for box in boxes if center(box) <= top]
            parts.extend([prose(caption_boxes(before, image, ocr)), grid])
            previous = grid
            boxes = [box for box in boxes if center(box) >= bottom]
    parts.append(prose(boxes))
    return "\n\n".join(part for part in parts if part).strip()


def pdf_layout(source, count, dual=False):
    from contextlib import closing
    import math
    import pypdfium2 as pdfium
    from rapidocr_onnxruntime import RapidOCR
    if version("rapidocr-onnxruntime") != "1.3.24":
        raise ValueError("OCR deployment changed")

    def engine():
        return RapidOCR(intra_op_num_threads=3, inter_op_num_threads=1,
                        det_limit_side_len=1900, det_limit_type="max", text_score=.3)

    if source is None:
        instance = engine()
        if dual:
            server_model(instance, Path(__file__).with_name(SERVER_FILE))
        return
    if not count:
        raise ValueError("Expected PDF snapshot")
    output, scanned = [], []
    ocr = model = None
    size = 0
    with pdfium.PdfDocument(source) as doc:
        if len(doc) != count:
            raise ValueError("Unexpected PDF page count")
        for index in range(count):
            with closing(doc[index]) as page:
                w, h = page.get_size()
                if not (0 < w <= 20000 and 0 < h <= 20000):
                    raise ValueError("Invalid page size")
                with closing(page.get_textpage()) as layer:
                    if layer.count_chars() > 1_000_000:
                        raise ValueError("Oversized text layer")
                    text = digital_text(layer)
                # A full-page scan can have a non-empty but severely corrupted hidden text layer.
                images = page.get_objects(filter=[pdfium.raw.FPDF_PAGEOBJ_IMAGE])
                scan = any((r - l) * (t - b) >= .75 * w * h
                           for l, b, r, t in (obj.get_bounds() for obj in images))
                if scan or not text or "\ufffd" in text:
                    scale = min(3.5, 2800 / max(w, h))
                    if math.ceil(w * scale) * math.ceil(h * scale) > 8_000_000:
                        raise ValueError("Oversized OCR page")
                    if ocr is None:
                        ocr = engine()
                        if dual:
                            model = server_model(ocr, Path(__file__).with_name(SERVER_FILE))
                    with closing(page.render(scale=scale)) as raster:
                        image = raster.to_numpy().copy()
                        boxes, _ = ocr(image, use_cls=False)
                    pairs = recurring_pairs(output) if model is not None else ()
                    text = layout_markdown(boxes or [], image, ocr, text, repeated_terms(output), model, pairs)
                    scanned.append(index)
                size += len(text.encode("utf-8")) + 2
                if size > 8 * 1024 * 1024:
                    raise ValueError("Oversized PDF output")
                output.append(text)
    return output, scanned


def recover_pages(source, count, pages):
    """Keep successful table/text pages verbatim. Return zero-based OCR attempts."""
    if count != len(pages) or not count:
        raise ValueError("Expected PDF page evidence")
    missing = [i for i, text in enumerate(pages) if not text.strip()]
    if missing:
        recovered = paddleocr(source, count, selected=missing)
        for i, text in zip(missing, recovered, strict=True):
            if text.strip():
                pages[i] = text
    return missing


def response(req, pages, count):
    if len(pages) != (count or 1):
        raise ValueError("Wrong page count")
    parts, evidence, offset = [], [], 0
    for number, text in enumerate(pages, 1):
        text = text.strip()
        if parts:
            offset += 2
        end = offset + len(text.encode("utf-16-le")) // 2
        evidence.append(dict(number=number, state="PROCESSED_NONEMPTY" if text else "EMPTY_OR_UNEXTRACTED",
                             markdownRange=dict(start=offset, end=end) if text else None))
        parts.append(text)
        offset = end
    if not any(parts):
        raise ValueError("Empty extraction")
    return dict(version=15, inputSha256=req["inputSha256"], markdown="\n\n".join(parts),
                pdfPageCoverage=dict(expectedPages=count, pages=evidence) if count else None,
                diagnostics=dict(warningCount=0, warnings=[], ocrFailureCount=0, ocrFailures=[]),
                docxPageHints=[], pptxSlideCoverage=None, xlsxSheets=[], structure=None, columnBreaks={})


def main(name, digest, mode):
    package = {"bundle": "defusedxml", "pdf-tables": "pymupdf", "pdf-recover": "pymupdf", "mineru-text": "mineru", "paddleocr-photo": "paddleocr", "paddleocr-diagram": "paddleocr"}.get(name, name)
    layout = name in ("pdf-layout", "pdf-layout-dual")
    if layout:
        package = "pypdfium2"
    if hashlib.sha256(Path(__file__).read_bytes()).hexdigest() != digest or version(package) != VERSIONS[package]:
        raise ValueError("Parser deployment changed")
    os.environ.update(NO_ALBUMENTATIONS_UPDATE="1", HF_HUB_OFFLINE="1", TRANSFORMERS_OFFLINE="1", HF_HUB_DISABLE_TELEMETRY="1")
    from functools import partial
    recovered = []
    reactions = set()
    backend = {"defusedxml": bundle, "pypdfium2": pdf_layout, "pymupdf": pdf_tables, "docling": docling, "paddleocr": partial(paddleocr, photo=name == "paddleocr-photo", diagram=name == "paddleocr-diagram"),
               "mineru": partial(mineru, formula=name == "mineru", recovered=recovered, reactions=reactions)}[package]
    if layout:
        backend = partial(pdf_layout, dual=name == "pdf-layout-dual")
    if name == "pdf-recover" and version("paddleocr") != VERSIONS["paddleocr"]:
        raise ValueError("OCR deployment changed")
    if mode == "probe":
        if name == "pdf-recover":
            paddleocr(None, 0)
        backend(None, 0)
        return
    req = json.loads(Path("request.json").read_bytes())
    source = Path(req["inputPath"])
    if mode != "parse" or req["version"] != 15 or source.stat().st_size != req["sizeBytes"]:
        raise ValueError("Invalid request")
    with source.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != req["inputSha256"]:
            raise ValueError("Snapshot mismatch")
    count = 0
    if source.suffix.lower() == ".pdf":
        import pypdfium2 as pdfium
        with pdfium.PdfDocument(source) as pdf:
            count = len(pdf)
        if not 1 <= count <= 2000:
            raise ValueError("Invalid page count")
    parsed = backend(source, count)
    attempted = recover_pages(source, count, parsed) if name == "pdf-recover" else []
    if layout:
        parsed, attempted = parsed
    if name == "paddleocr" and source.suffix.lower() == ".pptx":
        text, slides = parsed
        result = response(req, [text], 0)
        result.update(markdown=text, pptxSlideCoverage=slides)
        result["diagnostics"].update(warningCount=1, warnings=[dict(
            source="paddleocr", message="Review chart caches, diagram relationships and image-only slide OCR",
            impact="REVIEW", shortened=False)])
    else:
        result = response(req, parsed, count)
    if name == "bundle":
        result["diagnostics"].update(warningCount=1, warnings=[dict(
            source="bundle", message="Review extracted text, omitted attachments, media and layout",
            impact="REVIEW", shortened=False)])
    if layout:
        result["diagnostics"].update(warningCount=1, warnings=[dict(
            source=name, message="Check reading order, uncertain OCR labels and column alignment against original pages",
            impact="REVIEW", shortened=False)])
    if name in ("pdf-tables", "pdf-recover"):
        result["diagnostics"].update(warningCount=1, warnings=[dict(
            source="pdf-tables", message="Compare column order, supplemental grid and continuation evidence to source pages",
            impact="REVIEW", shortened=False)])
    if attempted:
        diagnostics = result["diagnostics"]
        diagnostics["warningCount"] += len(attempted)
        for i in attempted[:63]:
            ok = bool(parsed[i].strip())
            diagnostics["warnings"].append(dict(source=name, shortened=False,
                message=f"Page {i + 1} OCR " + ("recovered" if ok else "unresolved"),
                impact="REVIEW" if ok else "INCOMPLETE_CONTENT"))
    if name == "paddleocr-diagram":
        result["diagnostics"].update(warningCount=1, warnings=[dict(
            source="paddleocr", message="Check detected chart labels and node groups against the original image",
            impact="REVIEW", shortened=False)])
    if recovered:
        result["diagnostics"].update(warningCount=len(recovered), warnings=[
            dict(source="mineru", message=f"Using PDF text layer for omitted page {page}",
                 impact="REVIEW", shortened=False) for page in recovered[:64]])
    if reactions:
        diagnostics = result["diagnostics"]
        diagnostics["warningCount"] += len(reactions)
        diagnostics["warnings"].extend(dict(source="mineru", impact="REVIEW", shortened=False,
                                             message=f"Supplemental reaction LaTeX from text layer on page {n}")
                                       for n in sorted(reactions)[:64 - len(diagnostics["warnings"])])
    # Page-level observations only. Never infer a table or section tree from flat text.
    nodes = []
    for page in (result["pdfPageCoverage"] or {}).get("pages", []):
        if page["markdownRange"]:
            number = page["number"]
            nodes.append(dict(id=f"page-{number}", type="source-page", parent=None, children=[],
                              text=None, nativePage=number, nativePageEnd=number, headingLevel=None,
                              grid=None, imageIndex=None))
    if count:
        result["structure"] = dict(mimeType="application/pdf", parser="external:" + name,
                                   metadata=None, nodes=nodes, tables=[], formulas=[], attachmentCount=0,
                                   resources=None, wordSource=None)
    data = json.dumps(result, ensure_ascii=False).encode()
    if len(data) > req["maxResultBytes"]:
        raise ValueError("Result too large")
    with Path("result.json").open("xb") as out:
        out.write(data)


if __name__ == "__main__":
    main(*sys.argv[1:])
