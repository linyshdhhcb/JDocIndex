"""Optional JDocIndex v15 process adapter. Use a separate pinned environment per backend."""
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
from importlib.metadata import version

VERSIONS = {"docling": "2.48.0", "paddleocr": "2.9.1", "mineru": "2.5.4"}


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


def paddleocr(source, count):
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
    engine = PaddleOCR(lang="ch", use_gpu=False, use_angle_cls=True, show_log=False, **dirs)
    if source is None:
        return

    def recognize(image):
        if image.width * image.height > 25_000_000:
            raise ValueError("Oversized OCR page")
        bgr = np.asarray(image.convert("RGB"))[:, :, ::-1].copy()
        lines = engine.ocr(bgr, cls=True)[0] or []
        return "\n".join(line[1][0] for line in lines)

    if source.suffix.lower() == ".pptx":
        return presentation(source, recognize)
    if count:
        import pypdfium2 as pdfium
        pages = []
        with pdfium.PdfDocument(source) as pdf:
            for page in pdf:
                if page.get_width() * page.get_height() * 4 > 25_000_000:
                    raise ValueError("Oversized OCR page")
                bitmap = page.render(scale=2)
                try:
                    pages.append(recognize(bitmap.to_pil()))
                finally:
                    bitmap.close()
                    page.close()
        return pages
    if source.suffix.lower() not in (".jpg", ".jpeg", ".png"):
        raise ValueError("Expected PDF, JPEG or PNG")
    with Image.open(source) as image:
        return [recognize(image)]


def mineru(source, count, *, formula, recovered):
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
        return output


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
    package = "mineru" if name == "mineru-text" else name
    if hashlib.sha256(Path(__file__).read_bytes()).hexdigest() != digest or version(package) != VERSIONS[package]:
        raise ValueError("Parser deployment changed")
    os.environ.update(NO_ALBUMENTATIONS_UPDATE="1", HF_HUB_OFFLINE="1", TRANSFORMERS_OFFLINE="1", HF_HUB_DISABLE_TELEMETRY="1")
    from functools import partial
    recovered = []
    backend = {"docling": docling, "paddleocr": paddleocr,
               "mineru": partial(mineru, formula=name == "mineru", recovered=recovered)}[package]
    if mode == "probe":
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
    if name == "paddleocr" and source.suffix.lower() == ".pptx":
        text, slides = parsed
        result = response(req, [text], 0)
        result.update(markdown=text, pptxSlideCoverage=slides)
        result["diagnostics"].update(warningCount=1, warnings=[dict(
            source="paddleocr", message="Review chart caches, diagram relationships and image-only slide OCR",
            impact="REVIEW", shortened=False)])
    else:
        result = response(req, parsed, count)
    if recovered:
        result["diagnostics"].update(warningCount=len(recovered), warnings=[
            dict(source="mineru", message=f"Using PDF text layer for omitted page {page}",
                 impact="REVIEW", shortened=False) for page in recovered[:64]])
    data = json.dumps(result, ensure_ascii=False).encode()
    if len(data) > req["maxResultBytes"]:
        raise ValueError("Result too large")
    with Path("result.json").open("xb") as out:
        out.write(data)


if __name__ == "__main__":
    main(*sys.argv[1:])
