---
name: jdocindex-verify
description: Verify a JDocIndex change, development harness or milestone, and prepare evidence for review or handoff.
---

# Verify a change

1. Read the current milestone and changed paths. Run the affected focused checks and `python scripts/check/check-harness.py` for Agent configuration changes. Report pre-P0 tooling checks as preparation evidence.
2. Once there is a P0 build, use `mvnw.cmd verify` on Windows or `./mvnw verify` on Linux. For build and packaging changes, capture the effective POM, full dependency tree and the standalone consumer proof. Check Enforcer's transitive Spring ban and dependency convergence.
3. Run the real-component checks applicable to the changed contract from the blueprint. Review the diff for input bounds, namespace isolation, secrets, release provenance and documentation drift. Use an independent domain review for changes touching risky boundaries when available.
4. Record each command, exit status, platform and evidence path. Separate verified behavior, failures and unrun cases. Update the handoff for a completed milestone or a resumable interruption.
