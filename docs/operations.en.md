# Deploying JDocIndex

Start with the [quickstart](quickstart.md) and check the [current verification record](acceptance.md) before choosing an archive. Use JDK 25. The H2 archive supports a local task catalog without PostgreSQL. Use a separate data directory for every deployment.

## Choose a path

| Workload | Public entry | State and recovery |
|---|---|---|
| File-backed retrieval | `RagIndex` | One writer per directory. Reopen with the same model and vector store. Lazy loading reduces body residency for vector lookups. Hybrid queries can still materialize the corpus. |
| Shared retrieval | `JdbcRagIndex` | Install the catalog and grants on a shared primary. Each warmed instance defaults to a 64 MiB scan cache. Use `-Ddocindex.scan.mib=0` to disable retention. |
| Reviewed ingestion | `JDocIndex` | SDK, CLI and HTTP use the task service. Workers read immutable inputs, record evidence, wait for the configured review policy and publish a complete revision. The scheduler uses JDBC. |

The `RevisionStore` contract covers put, delete and search. It does not supply a worker queue. A host that passes in an HTTP client, database pool or model retains responsibility for closing it. Close readers before their host. Stop workers and inspect `shutdownStatus()` before shutting down shared dependencies.

## Configure and verify

1. Set `DOCINDEX_DATA_DIR`, `DOCINDEX_JDBC_URL`, `DOCINDEX_JDBC_USER` and `DOCINDEX_JDBC_PASSWORD` through the deployment environment. Keep credentials out of shell history and logs. Set `DOCINDEX_EMBEDDING_PROVIDER=local` for an offline smoke test. Changing the embedding identity or dimension requires rebuilding vectors.
2. Back up existing data, drain old workers and run `docindex migrate` once. For this snapshot the Xberg parser profile is v17. Run `docindex doctor` with the same user and environment as the worker. From a source checkout, `python scripts/check/diagnostics.py --classpath "/path/to/lib/*"` emits only readiness flags. The probe can use a model request.
3. Configure OCR with `DOCINDEX_OCR_TESSDATA_DIR` and `DOCINDEX_OCR_LANGUAGES`. To reuse successful OCR pages after a restart, pre-create a private directory and set `DOCINDEX_PDF_CACHE_DIR`. This is plaintext data. Isolate trust domains, enforce disk quotas and remove expired entries while workers are stopped. A cache hit never approves a document.
4. Use `DOCINDEX_HTTP_AUTH=jdbc` for shared grants. Issue short-lived credentials per tenant and collection. Deliver tokens once over a protected channel. Test denial, revoke the grant and verify denial on a second replica. All replicas must see the same primary database. Review [grant and quota settings](shared-authorization.md). A client timeout can leave a remote inference request running.
5. For H2 vector acceleration, provide the Lucene integration and its matching Lucene core on the runtime path. Set `DOCINDEX_LUCENE_DIR` to a private local directory per process or call `enableProjections(path)`. Stale projections fall back to exact search. Advanced search uses the authorized snapshot and can cost more than a simple vector query. Test filters and tail latency on your corpus.

Exact scans retain an estimated 64 MiB per warmed instance by default. Use `-Ddocindex.scan.mib` for standalone retrieval and `-Ddocindex.task.scan.mib` for tasks. Normalized single-segment Lucene readers without deletions can retain another 32 MiB of vectors per reader via `-Ddocindex.lucene.resident.mib`. Set any limit to zero to disable that cache. Budget for concurrent writers (96 MiB flush threshold each) and overlapping readers during refresh. These estimates do not cap total heap usage. Each query still checks grants and generation.

On a full JDK 25 runtime, `--add-modules=jdk.incubator.vector` optionally accelerates dot products for resident vectors. This incubating module is off by default. Floating-point rounding can affect the candidate order. JDBC rescores candidates using the original stored vectors.

New Lucene graphs use 32 maximum connections and a construction beam width of 100. Allow for larger graph files and longer initial builds. Existing graphs retain their search width. To switch, keep the old directory, build in a separate empty directory and verify retrieval before changing paths.

## Recovery drill

Stop writes. Save the matching database, input snapshots, artifacts, configuration and model identity together. Run a restore into a separate empty environment. Compare active revisions, source evidence and representative queries before reopening writes. Verify quota settings and issue fresh grants after PostgreSQL restore. Keep the old deployment read-only until cutover checks pass. Use `migrate --from-postgres COLLECTION` for an empty H2 destination. For the reverse direction provision an empty PostgreSQL collection with an identical model profile, then run `migrate --from-h2 COLLECTION` with both drivers installed. Set DOCINDEX_SOURCE_JDBC_URL, DOCINDEX_SOURCE_JDBC_USER, DOCINDEX_SOURCE_JDBC_PASSWORD and DOCINDEX_SOURCE_DATA_DIR separately from the destination. Stop writers and drain reviews. Repeat to sync changed published heads, tombstones and quota settings. Historical aliases, earlier revisions and tokens are outside that snapshot. Reissue grants. After accepting new writes, roll back by restoring into a new empty H2 deployment first.

For a dedicated external vector collection, preview discrepancies with `verifyVectors(false)`. This recomputes embeddings and may incur charges. Back up the store before repair. Only use `verifyVectors(true)` under exclusive ownership because it can remove orphan vectors. Recheck the result and investigate any mismatch before accepting traffic.

See the [module map](architecture.md), [task storage](jdbc-jobs.md), [HTTP contract](../apps/docindex-server/src/main/resources/http/openapi.json) and [security policy](../SECURITY.md).
