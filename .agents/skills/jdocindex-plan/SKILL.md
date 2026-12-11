---
name: jdocindex-plan
description: Plan a JDocIndex milestone, cross-module implementation, migration or risky change from the blueprint and current handoff.
---

# Plan a JDocIndex change

1. Read `AGENTS.md`, `docs/development/handoff.md` and the relevant blueprint sections. For P0, use `docs/development/p0-kickoff.md`.
2. Write the target behavior as an observable journey through the SDK, CLI, worker or HTTP entry point. List the touched modules, ownership and failure states.
3. Choose the smallest runnable slice that exercises the risk. For new integration contracts, specify the pinned upstream behavior to verify first.
4. State the exact positive and failure cases, required environment and artifact paths. Identify any change to the blueprint, schema or protocol and capture the decision in the handoff or a linked decision record.
