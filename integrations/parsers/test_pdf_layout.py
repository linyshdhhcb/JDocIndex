"""Offline regression checks for the optional PDF layout worker."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import worker
from worker import check_percentages, digital_text, layout_markdown, layout_rows, render_grid, response


def box(x, y, word, score=1.0):
    return [[(x, y), (x + 32, y), (x + 32, y + 16), (x, y + 16)], word, score]


class Layer:
    def __init__(self, text, overlaps):
        self.text = text
        self.overlaps = overlaps

    def get_text_range(self):
        return self.text

    def count_chars(self):
        return len(self.text)

    def get_charbox(self, index):
        x = index * 10
        if self.text[index] == " ":
            return x, 0, x, 0
        return x, 0, x + (11 if self.overlaps else 9), 8


class LayoutTest(unittest.TestCase):
    def test_layout_rejects_changed_worker_and_changed_snapshot(self):
        with self.assertRaisesRegex(ValueError, "deployment changed"):
            worker.main("pdf-layout", "0" * 64, "probe")
        digest = hashlib.sha256(Path(worker.__file__).read_bytes()).hexdigest()
        with tempfile.TemporaryDirectory() as folder:
            source = Path(folder) / "sample.pdf"
            source.write_bytes(b"changed")
            request = dict(inputPath=str(source), version=15, sizeBytes=7, inputSha256="0" * 64)
            read = Path.read_bytes
            def read_input(path):
                return json.dumps(request).encode() if path == Path("request.json") else read(path)
            with patch.object(Path, "read_bytes", read_input), patch.dict(worker.os.environ):
                with self.assertRaisesRegex(ValueError, "Snapshot mismatch"):
                    worker.main("pdf-layout", digest, "parse")

    def test_only_close_synthetic_chinese_spaces_are_removed(self):
        layer = Layer("文 字", False)
        layer.get_charbox = lambda i: [(0, 0, 10, 12), (10, 0, 10, 0), (14, 0, 24, 12)][i]
        self.assertEqual(digital_text(layer), "文字")
        self.assertEqual(digital_text(Layer("文 字", False)), "文 字")

    def test_percentage_conflict_keeps_both_readings(self):
        import numpy as np
        image = np.zeros((30, 60, 3), np.uint8)
        items = [box(4, 2, "本季度合格率为7%。")]
        def alternate(crop, **kwargs):
            return [("本季度合格率为97%。", .97)], None
        result = list(check_percentages(items, image, alternate))
        self.assertEqual(result[0][1], "本季度合格率为7%。〔百分比待核，复读为 97%〕")
        self.assertEqual(layout_rows([box(5, 8, "0.3", .79)])[0][0][1], "0.3〔待核〕")

    def test_overlapping_ligature_only(self):
        text = "1. Title\r\nof ficial data\r\n2. Next"
        self.assertEqual(digital_text(Layer(text, True)), "1. Title\nofficial data\n2. Next")
        self.assertIn("of ficial", digital_text(Layer(text, False)))

    def test_order_and_uncertainty(self):
        rows = layout_rows([box(90, 12, "B"), box(40, 30, "C", .4), box(10, 10, "A")])
        self.assertEqual([[s for _, s in row] for row in rows], [["A", "B"], ["C〔待核〕"]])

    def test_empty_cell_is_not_filled_by_next_value(self):
        result = render_grid([[(1, "a"), (12, "b"), (22, "c")], [(1, "x"), (22, "4|5")]], [10, 20])
        self.assertEqual(result.splitlines()[-1], r"| x |  | 4\|5 |")

    def test_rule_detection_and_split_ocr(self):
        import numpy as np
        image = np.full((300, 400, 3), 255, np.uint8)
        image[[50, 150, 250], :] = 0
        image[50:251, [120, 240]] = 0
        fused = box(150, 190, "4050")
        fused[0][1] = (310, 190)
        fused[0][2] = (310, 206)
        boxes = [box(50, 15, "标题"), box(40, 90, "地区"), box(150, 91, "甲"), box(290, 88, "乙"),
                 box(40, 190, "南"), fused, box(30, 270, "下一段")]
        values = iter(["40", "50"])

        def recognize(crop, **kwargs):
            self.assertFalse(kwargs["use_det"])
            self.assertGreater(crop.size, 0)
            return [(next(values), .95)], None

        result = layout_markdown(boxes[::-1], image, recognize)
        self.assertIn("| 南 | 40 | 50 |", result)
        self.assertTrue(result.startswith("标题\n\n| 地区 | 甲 | 乙 |"))
        self.assertTrue(result.endswith("\n\n下一段"))

    def test_empty_ocr_cannot_claim_a_page(self):
        result = response({"inputSha256": "a" * 64}, ["原文🌿", "", "末页"], 3)
        pages = result["pdfPageCoverage"]["pages"]
        self.assertEqual(pages[1]["state"], "EMPTY_OR_UNEXTRACTED")
        self.assertIsNone(pages[1]["markdownRange"])
        self.assertEqual(pages[2]["markdownRange"], {"start": 8, "end": 10})


if __name__ == "__main__":
    unittest.main()
