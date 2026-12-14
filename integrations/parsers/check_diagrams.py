"""Small public sample checks. Compare chart evidence to reference answers, never pass answers to OCR."""
import argparse
import json
import os
from decimal import Decimal
from pathlib import Path
from check_photos import process

parser = argparse.ArgumentParser()
parser.add_argument("samples", type=Path)
parser.add_argument("--classpath", required=True)
args = parser.parse_args()
if os.environ.get("DOCINDEX_PARSER") != "paddleocr-diagram" or not __debug__:
    parser.error("Use paddleocr-diagram and enable assertions")
chart = json.loads((args.samples / "hfrows.json").read_bytes())["rows"]
flow = json.loads((args.samples / "flowrows.json").read_bytes())["rows"]
for i in (0, 2):
    text = process(args.classpath, args.samples / f"chart{i}.jpg")
    values = {}
    for line in text.rsplit("Horizontal bars detected: ", 1)[1].splitlines()[1:]:
        if " = " in line:
            key, amount = line.rsplit(" = ", 1)
            values[key] = Decimal(amount.rstrip("%"))
    assert len(values) == int(chart[i]["row"]["label"][0])
    if i == 0:
        assert abs(values["Lamb"] - values["Corn"]) == Decimal(chart[1]["row"]["label"][0])
    else:
        assert ("Yes" if values["Madagascar"] > values["Fiji"] else "No") == chart[3]["row"]["label"][0]
    print(i, "count and derived answer passed", flush=True)
for i in range(3):
    text = process(args.classpath, args.samples / f"flow{i}.png")
    if i == 0:
        assert "Parallel nodes detected: " + flow[i]["row"]["answer"][0] in text
        assert "审批" in text
    else:
        assert "Parallel nodes detected" not in text
        import re
        if i == 1:
            group = re.findall(r"Vertical group \[([^\]]*市外[^\]]*)\] : ([^\n]+)", text)
            assert group and not any("自负费用" in body for _, body in group)
            answer = "A" if any("垫付全部费用" in body for _, body in group) else None
        else:
            roles = re.findall(r"Column header \[([^\]]+)\] : [0-9 ]*付款", text)
            role, = roles
            answer = dict(zip("会计 出纳 科长 处长".split(), "ABCD"))[role]
        assert answer == flow[i]["row"]["answer"][0]
    print(i, "flow evidence passed", flush=True)
