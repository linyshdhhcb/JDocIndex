---
name: jdocindex-parser-quality
description: Implement or review JDocIndex Xberg integration, IR, provenance, OCR, cleaning, chunking, embedding and fixture-based quality checks.
---

# Verify the parser and quality pipeline

1. Read blueprint sections 6–10 and the relevant fixture and platform clauses in sections 18, 21 and 22. Confirm actual fields against the pinned Java binding.
2. Trace the verified input snapshot to raw output, `parsed.json`, `document.md`, frozen `chunks.jsonl` and the quality report. Record child exit, schema validation, page coverage and resource boundary evidence.
3. Keep proven native locations, approximate hints and unknown locations distinct. Assert semantic preservation for the fixture's CJK text, critical values, units, formulas and order as applicable. Freeze chunk text, IDs and order by fingerprint.
4. Demonstrate the actual model profile, input bounds and vector output checks. Assert that failed quality gates and incomplete resources produce the expected failure or review state. Record unsupported and unrun scenarios explicitly.
