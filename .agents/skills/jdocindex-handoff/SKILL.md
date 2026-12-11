---
name: jdocindex-handoff
description: Save or resume JDocIndex task context across sessions, context compaction or milestones using the repository handoff and evidence.
---

# Save or resume JDocIndex work

- On resume, read `docs/development/handoff.md`, inspect the current working tree and confirm the active objective against the latest user message. Follow the linked blueprint sections and reproduce the smallest pending check.
- On pause or milestone completion, update the handoff with the current phase, completed behavior, changed boundaries, evidence paths and exact commands, blockers and the next runnable step. Preserve the reason behind material architecture decisions by linking to a durable decision record when one exists.
- Keep the handoff brief, current and free of secrets, customer data and conversation logs. Use local ignored `.build/evidence/` for bulky logs and link paths only when they correspond to actual evidence.
