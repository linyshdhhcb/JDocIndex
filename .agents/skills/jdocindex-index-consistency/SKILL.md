---
name: jdocindex-index-consistency
description: Implement or review JDocIndex PostgreSQL transactions, request idempotency, outbox, worker recovery, generation publishing and reader visibility.
---

# Verify index lifecycle and consistency

1. Read blueprint sections 11–15 and 23. Write down the transaction owners, lock order and initial business and queue state for the change.
2. Check request and outbox atomicity, immutable checkpoint references and current dispatch, claim and attempt ownership before writes. Use the same JDBC connection within each business transaction.
3. Trace failure immediately before and after the relevant commit or queue operation. Verify old active visibility until validated publication, idempotent terminal re-entry and absence of stale mutation after claim loss.
4. Run the affected interleavings against PostgreSQL, pgvector and db-scheduler as applicable. Assert durable business rows, queue outcome and reader results from real entry points.
