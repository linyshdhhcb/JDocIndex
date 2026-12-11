---
name: jdocindex-tdd
description: Turn a JDocIndex feature, bug fix or behavior contract into a focused Java regression with an appropriate real component or test double.
---

# Develop against observable behavior

1. Pick the public or production-shaped entry and pin the expected output, error, or visible state before the fix. Run the focused test and confirm the failure has the intended cause, where practical.
2. Use deterministic unit cases for pure mapping, cleanup, chunk IDs and vector validation. Use controlled fakes for failure responses. Use real pinned components for claims about Xberg/OCR, real embedding, PostgreSQL locking, pgvector and db-scheduler behavior.
3. Implement the smallest change that makes the focused test pass. Run it again with the nearest relevant regressions, and use the Maven Wrapper for the final gate once P0 is present.
4. For a race or crash window, fix the event order with a barrier or fault point. Assert durable state and the reader result on both sides of the boundary.
