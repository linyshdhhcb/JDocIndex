# Compatibility and release checks

| Component | Baseline | Evidence |
|---|---|---|
| HTTP client | Java 17, 21 | Live publish, retrieval and delete against Java 25 |
| Server and embedded SDK | JDK 25 | Windows x64, no Java preview flags |
| Python client | Python 3.9+ syntax, 3.12 tested | Local wheel and mypy |
| Storage | H2 or PostgreSQL 17, optional remote vectors | [Task contracts](jdbc-jobs.md) |
| Models | Local, Ollama, OpenAI-compatible | [Configuration](guide.md) |
| Other platforms | Linux x64 container, ARM64 hardware pending | macOS deferred |

Run `python scripts/release/rehearse.py v0.1.0 ARCHIVE.zip` with Python 3.11+ and cryptography. It checks Maven parent metadata, archive and file digests, CycloneDX inventory and a disposable signature including tampering. A public release still needs a trusted publisher signature, release coordinates and independent Central resolution. Never distribute rehearsal keys.

Set DOCINDEX_APP_IMAGE to the locally loaded application image. Check `docker compose -f compose.quickstart.yaml config --images` and verify each with `docker image inspect`. Reuse the same project and its populated models volume. Use `up --no-build --pull never` only after confirming all-minilm:22m with ollama show. Image pull policy alone cannot block model downloads.

To save a rehearsal signature, append `--proof NEW_DIRECTORY`. Record the displayed fingerprint separately. Run the same command with `--verify DIRECTORY --fingerprint SHA256` in a fresh process. The ephemeral private key is discarded. This checks the exact tag, archive name and digest and does not establish maintainer identity.
