import json
from pathlib import Path
import tempfile
import unittest
from evidence import changes, measure, recover_pdf, validate


class EvidenceTest(unittest.TestCase):
    def test_recovery(self):
        import pymupdf
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp, "pages.pdf")
            with pymupdf.open() as pdf:
                pdf.new_page()
                pdf.new_page().insert_text((50, 50), "Sales 10kg")
                pdf.new_page()
                pdf.save(path)
            old = {1: "Title", 2: ""}
            pages, routes = recover_pdf(path, old, lambda p, i: str(i))
            self.assertEqual(pages, {1: "Title", 2: "Sales 10kg", 3: "3"})
            self.assertEqual(set(routes), {2, 3})
            self.assertEqual(changes({**old, 4: "x"}, pages),
                             {1: "unchanged", 2: "changed", 3: "added", 4: "deleted"})
            self.assertEqual(measure(pages, pages, ["10kg", "20kg"], ["Title", "Sales"]),
                             dict(character_recall=1, cell_recall=.5, ordered_fraction=1, missing_pages=0))

    def test_invalid(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            (p / "document.md").write_text("a")
            (p / "chunks.jsonl").write_text("")
            for version in (2, 3):
                (p / "parsed.json").write_text(json.dumps(dict(schemaVersion=version, blocks=[
                    dict(ordinal=0, markdownStart=0, markdownEnd=2)])))
                with self.assertRaises(ValueError):
                    validate(p)
