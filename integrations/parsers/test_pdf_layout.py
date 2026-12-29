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
    def test_restoration_requires_consensus_and_preserves_numbers(self):
        original = "总计9件。单回收完成"
        correct = "总计9件。清单回收完成"
        restore = worker.restore_omission
        self.assertEqual(restore(original, {"清"}, [(correct, .97)]*2), correct)
        self.assertEqual(restore(original, set(), [(correct, .97)]*2), original)
        self.assertEqual(restore(original, {"清"}, [(correct, .97), (original, .98)]), original)
        self.assertEqual(restore(original, {"清"}, [(correct.replace("9", "3"), .98)]*2), original)
        self.assertEqual(restore(original, {"清"}, [(correct, .94)]*2), original)

    def test_context_candidate_cannot_clear_the_flag(self):
        import numpy as np
        image = np.zeros((50, 140, 3), np.uint8)
        sample = box(15, 15, "雪千", .41)
        with patch.object(worker, "second_reading", return_value=("雪", .21)), \
                patch.object(worker, "legend_candidate", return_value="雪天"):
            result = list(worker.cross_read([sample], image, object(), ["雪天"]))
        self.assertEqual(layout_rows(result)[0][0][1], "雪天〔待核〕")

    def test_trailing_digit_can_be_reused_only_if_present(self):
        self.assertEqual(worker.resolve_readings("0.75", .71, [(".75", .96)]), ("0.75", .96))
        self.assertEqual(worker.resolve_readings("1.75", .71, [(".75", .96)]*2), ("1.75", .71))

    def test_context_excludes_grids_and_unrelated_pages(self):
        pages = ["过期"*10, "|表格"*10, "货架上的样品需要逐项登记，登记结果由库管确认"]
        self.assertEqual(worker.recurring_pairs(pages), ["登记"])

    def test_decimal_needs_two_anchors_equal_spacing_and_visible_digits(self):
        items = [box(20, 30*i, value) for i, value in enumerate(["1.5", "12", "09", "0.6"])]
        middle = items[1][0]
        self.assertEqual(worker.axis_decimal(items, middle, [("12", .97)]), ("1.2", .97))
        self.assertIsNone(worker.axis_decimal(items, middle, [("13", .99)]))
        self.assertIsNone(worker.axis_decimal(items[:-1], middle, [("12", .99)]))
        items[2] = box(20, 75, "09")
        self.assertIsNone(worker.axis_decimal(items, middle, [("12", .99)]))

    def test_scale_does_not_invent_missing_tick(self):
        import numpy as np
        image = np.full((36, 280, 3), 255, np.uint8)
        for x in (15, 75, 135, 195):
            image[4:28, x:x+20] = 0
        with patch.object(worker, "second_reading", side_effect=[(t, .95) for t in ["2", "4", "6", "公里"]]):
            self.assertEqual(worker.read_scale(image, None)[0], "2 4 6 公里")
        with patch.object(worker, "second_reading", side_effect=[(t, .95) for t in ["2", "4", "8", "公里"]]):
            self.assertIsNone(worker.read_scale(image, None))

    def test_uncovered_sliver_remains_unknown(self):
        unknown = tuple(box(80, 20, "待核", .1))
        self.assertEqual(list(worker.partial_cell([unknown])), [unknown])

    def test_folio_must_match_printed_number(self):
        chars = [("·", 5, .38, "", 0), ("7", 18, .98, "", 0), ("·", 28, .51, "", 0)]
        with patch.object(worker, "glyphs", return_value=chars):
            self.assertEqual(worker.footer_reading(None, "·7·", None), .98)
            self.assertEqual(worker.footer_reading(None, "·9·", None), 0)

    def test_dual_model_rejects_missing_or_corrupt_weights(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / worker.SERVER_FILE
            with self.assertRaises(FileNotFoundError):
                worker.server_model(None, path)
            path.write_bytes(b"incorrect weights")
            with self.assertRaisesRegex(ValueError, "Unexpected OCR recognition model"):
                worker.server_model(None, path)

    def test_server_checks_but_does_not_silently_drop_digits(self):
        for old, new in [("50", "5"), ("7.26", "7.28"), ("90", "9.0"), ("29", "29%"), ("17", "1")]:
            self.assertEqual(worker.resolve_readings(old, .56, [(new, .99)]*2), (old, .56))
        self.assertEqual(worker.resolve_readings("4Z", .53, [("42", .97)]*2), ("42", .97))
        self.assertEqual(worker.resolve_readings("6,4", .6, [("6.4", .98)]*2), ("6.4", .98))
        self.assertEqual(worker.resolve_readings("8", .7, [("8", .95)]), ("8", .95))
        self.assertEqual(worker.resolve_readings("甲", .6, [("乙", .99), ("丙", .97)]), ("甲", .6))

    def test_heading_changes_need_local_evidence(self):
        def evidence(text):
            return [(c, i, .99) for i, c in enumerate(text)]
        original = "（六）仓储与仓诸管理：样品编号4"
        corrected = "（六）仓储与仓储管理：样品编号4"
        self.assertEqual(worker.reconcile_heading(original, evidence(corrected)), corrected)
        self.assertEqual(worker.reconcile_heading(original, evidence(original[:-1]+"9")), original)
        self.assertEqual(worker.reconcile_heading(original, evidence("（六）其他名称")), original)

    def test_dual_skips_clean_lines_and_oversized_crops(self):
        import numpy as np
        image = np.zeros((30, 2000, 3), np.uint8)
        items = [tuple(box(20, 4, "正文内容", .99))]
        self.assertEqual(list(worker.cross_read(items, image, object())), items)
        self.assertEqual(worker.second_reading(None, image), ("", 0.))

    def test_real_ocr_fragmented_columns_above_framed_table(self):
        import cv2
        import numpy as np
        from rapidocr_onnxruntime import RapidOCR
        image = np.full((1150, 1500, 3), 255, np.uint8)

        def label(value, x, y):
            cv2.putText(image, value, (x, y), cv2.FONT_HERSHEY_SIMPLEX, 1.8, (0, 0, 0), 3)

        for i in range(5):
            for x, region in ((80, "EAST"), (820, "WEST")):
                label(f"{region} ROUTE {i+2}", x, 100+85*i)
        for x in (75, 525, 975, 1425):
            cv2.line(image, (x, 600), (x, 1050), (0, 0, 0), 3)
        for y in (600, 750, 900, 1050):
            cv2.line(image, (75, y), (1425, y), (0, 0, 0), 3)
        rows = [["AREA", "QTY", "RATE"], ["NORTH", "325", "74%"], ["SOUTH", "420", "87%"]]
        for j, row in enumerate(rows):
            for k, value in enumerate(row):
                label(value, 150+450*k, 700+150*j)
        ocr = RapidOCR(intra_op_num_threads=3, inter_op_num_threads=1,
                       det_limit_side_len=1900, det_limit_type="max", text_score=.3)
        boxes, _ = ocr(image, use_cls=False)
        text = layout_markdown(boxes, image, ocr)
        compact = "".join(text.split())
        expected = "".join(f"{region}ROUTE{i}" for region in ("EAST", "WEST") for i in range(2, 7))
        self.assertTrue(compact.startswith(expected), text)
        for row in rows:
            self.assertIn("|" + "|".join(row) + "|", compact)

    def test_split_corner_requires_lower_label_and_consensus(self):
        import numpy as np
        image = np.zeros((200, 300, 3), np.uint8)
        upper = box(110, 12, "类")
        lower = box(40, 32, "月份")
        def recognize(crop, **kwargs):
            return [("类别", .94)], None
        self.assertEqual(worker.expand_corner([upper], 178, 5, image, recognize), [upper])
        result = worker.expand_corner([upper, lower], 178, 5, image, recognize)
        self.assertEqual([i[1] for i in result], ["类别", "月份"])

    def test_dash_requires_native_context_or_unanimous_crops(self):
        import numpy as np
        image = np.zeros((80, 100, 3), np.uint8)
        def recognize(crop, **kwargs):
            return [("每月一次检查", next(confidence))], None
        items = [box(5, 12, "每月-次检查")]
        for native, expected in [("", "每月-次检查"), ("每月一次检查", "每月一次检查")]:
            confidence = iter([.97, .9, .96])
            self.assertEqual(list(worker.prose_marks(items, image, recognize, native))[0][1], expected)
        confidence = iter([.97, .97, .96])
        self.assertEqual(list(worker.prose_marks(items, image, recognize, ""))[0][1], "每月一次检查")

    def test_recurring_term_needs_visual_support_and_unique_context(self):
        context = worker.repeated_terms(["图书馆"]*8)
        self.assertIsNone(worker.repeated_terms(["图书馆", "图文馆"]*8)["图馆"])
        with patch.object(worker, "glyphs", return_value=[("图",), ("丰", 10, .6, "书", .38), ("馆",)]):
            self.assertEqual(worker.verify_term("图丰馆", context, None, None), "图书馆")
            self.assertEqual(worker.verify_term("图丰馆", {"图馆": "文"}, None, None), "图丰馆")

    def test_number_recovery_keeps_heading_body(self):
        import numpy as np
        crop = np.zeros((50, 100, 3), np.uint8)
        def recognize(image, **kwargs):
            return [("七、数据汇总", .96)], None
        self.assertEqual(worker.heading_number("匕、数据汇总", crop, recognize), "七、数据汇总")
        self.assertEqual(worker.heading_number("匕、数据分析", crop, recognize), "匕、数据分析")

    def test_raised_mark_requires_corresponding_note(self):
        import numpy as np
        image = np.full((200, 200, 3), 255, np.uint8)
        image[20:30, 87:91] = 0
        image[23:27, 84:94] = 0
        items = [[[(10, 16), (90, 16), (90, 56), (10, 56)], "标题?", .99],
                 box(20, 80, "正文"), box(20, 140, "注释")]
        self.assertEqual(list(worker.prose_marks(items, image, None, ""))[0][1], "标题?")
        items[-1][1] = "*注释"
        self.assertEqual(list(worker.prose_marks(items, image, None, ""))[0][1], "标题*")

    def test_keep_distinct_colon_before_rate(self):
        import numpy as np
        crop = np.zeros((40, 200, 3), np.uint8)
        chars = [(":", 30, .5), ("2", 49, .4), ("%", 70, .99)]
        with patch.object(worker, "glyphs", return_value=chars):
            self.assertEqual(worker.merged_punctuation(None, crop, ":2%", "2%"), ":2%")
            chars[1] = ("2", 36, .4)
            self.assertEqual(worker.merged_punctuation(None, crop, ":2%", "2%"), "2%")

    def test_frame_is_not_an_empty_column(self):
        import numpy as np
        binary = np.zeros((300, 540), np.uint8)
        binary[[40, 260], 40:501] = 1
        self.assertEqual(worker.inner_rules(binary, 40, 260, [41, 190, 360, 499]), [190, 360])
        self.assertEqual(worker.inner_rules(binary, 40, 260, [90, 360]), [90, 360])

    def test_punctuation_spacing_preserves_real_spaces(self):
        layer = Layer("， 文", False)
        self.assertEqual(digital_text(layer), "，文")
        layer.get_charbox = lambda i: (i*10, 0, i*10+9, 8)
        self.assertEqual(digital_text(layer), "， 文")

    def test_decimal_needs_three_votes_and_same_precision(self):
        import numpy as np
        image = np.zeros((80, 90, 3), np.uint8)
        quad = box(10, 15, "")[0]
        for values, expected in [(["4.76"]*3 + ["4.16"], "4.76"), (["4.76", "4.76", "47.6", "4.7"], "4.16")]:
            def read(crop, **kwargs):
                return [(values.pop(), .95)], None
            self.assertEqual(worker.decimal_reading(quad, "4.16", image, read), expected)

    def test_glyph_change_requires_unanimous_crops(self):
        import numpy as np
        image = np.zeros((80, 90, 3), np.uint8)
        evidence = [("田", 10, .81, "由", .18), ("来", 30, .98, "米", .01)]
        with patch.object(worker, "glyphs", return_value=evidence):
            for readings, expected in [(["由"]*3, "由来"), (["由", "田", "由"], "田来")]:
                def read(crop, **kwargs):
                    return [(readings.pop(), .95)], None
                self.assertEqual(worker.header_reading("田来", image, (10, 10, 50, 30), read), expected)

    def test_two_columns_keep_shared_title_and_footer(self):
        def line(x, y, word, width=120):
            item = box(x, y, word)
            item[0][1] = (x + width, y)
            item[0][2] = (x + width, y + 16)
            return item
        boxes = [line(25, 0, "Summary", 330), line(180, 180, "Page", 45)]
        for i in range(4):
            boxes.extend([line(40, 40+i*30, f"L{i}"), line(230, 41+i*30, f"R{i}")])
        blocks = worker.reading_blocks(boxes[::-1], 400)
        words = [w for block in blocks for row in layout_rows(block) for _, w in row]
        self.assertEqual(words, ["Summary", "L0", "L1", "L2", "L3", "R0", "R1", "R2", "R3", "Page"])
        boxes.append(line(12, 85, "Across", 360))
        self.assertEqual(worker.reading_blocks(boxes, 400), [boxes])

    def test_caption_must_preserve_detected_characters(self):
        import numpy as np
        image = np.full((100, 480, 3), 255, np.uint8)
        image[40:56, 130:385] = 0
        items = [box(5, 40, "表37"), box(130, 40, "月"), box(200, 40, "度"), box(270, 40, "销")]
        for result, expected in [("月度销售", ["表37", "月度销售"]), ("年度销售", ["表37", "月", "度", "销"])]:
            def recognize(crop, **kwargs):
                return [(result, .98)], None
            actual = worker.caption_boxes(items, image, recognize)
            self.assertEqual([item[1] for item in actual], expected)

    def test_conflicting_rate_requires_matching_observation_and_metric(self):
        grid = "|批次|12|合格率|\n|---|---|---|\n|数量|76|76 %|"
        def matches(text, table=grid):
            return worker.grid_confirms(table, text, "6%", "76%")
        self.assertTrue(matches("第12批合格率为6%"))
        self.assertFalse(matches("第11批合格率为6%"))
        self.assertFalse(matches("第12批退货率为6%"))
        self.assertFalse(matches("第12批合格率为6%", grid + "\n|其他|20|20%|"))
        self.assertFalse(matches("第12批合格率为6%", grid.replace("|76|", "|25|")))

    def test_mixed_code_needs_repeated_numeric_peers(self):
        import numpy as np
        image = np.zeros((80, 90, 3), np.uint8)
        def recognize(crop, **kwargs):
            return [("42", .95)], None
        for peers, expected in [([], "4Z"), (["42", "42"], "42")]:
            actual = worker.column_reading("4Z", image, (20, 20, 60, 50), recognize, peers)
            self.assertEqual(actual, expected)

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
