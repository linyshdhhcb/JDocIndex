"""Check project-scoped Codex configuration without launching a model session."""

import json
import re
import shlex
import subprocess
import sys
import tomllib
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
CODEX = ROOT / ".codex"
NAME_PATTERN = r"jdocindex-[a-z]+(?:-[a-z]+)*"


def check_agents():
    config = tomllib.loads((CODEX / "config.toml").read_text(encoding="utf-8"))
    if config["agents"]["max_depth"] != 1:
        raise ValueError("Expected one level of JDocIndex agents")

    role_files = sorted((CODEX / "agents").glob("*.toml"))
    if not role_files:
        raise ValueError("Codex agent role files are missing")
    for path in role_files:
        role = tomllib.loads(path.read_text(encoding="utf-8"))
        if role["name"] != path.stem or not re.fullmatch(NAME_PATTERN, role["name"]):
            raise ValueError(f"Invalid or mismatched agent name in {path}")
        for field in ("description", "developer_instructions"):
            if not role[field].strip():
                raise ValueError(f"Missing {field} in {path}")
    return [path.stem for path in role_files]


def check_skills():
    skills_root = ROOT / ".agents" / "skills"
    skill_dirs = sorted(path for path in skills_root.iterdir()
                        if path.is_dir() and path.name.lower().startswith("jdocindex-"))
    workflow = (ROOT / "docs/development/workflow.md").read_text(encoding="utf-8")
    registered = set(re.findall(rf"`\$({NAME_PATTERN})`", workflow))
    missing = registered.difference(folder.name for folder in skill_dirs)
    if missing:
        raise ValueError(f"Missing project skills: {sorted(missing)}")
    if not skill_dirs:
        raise ValueError("JDocIndex project skills are missing")
    for folder in skill_dirs:
        path = folder / "SKILL.md"
        match = re.match(
            rf"^---\nname: ({NAME_PATTERN})\ndescription: ([^\n]+)\n---\n",
            path.read_text(encoding="utf-8"),
        )
        if not match or match[1] != folder.name or not match[2].strip():
            raise ValueError(f"Invalid skill frontmatter in {path}")
    return [folder.name for folder in skill_dirs]


def check_hook():
    config = json.loads((CODEX / "hooks.json").read_text(encoding="utf-8"))
    events = config["hooks"]["SessionStart"]
    for source in ("startup", "resume", "compact", "fork"):
        matches = [event for event in events if re.search(event["matcher"], source)]
        if len(matches) != 1 or len(matches[0]["hooks"]) != 1:
            raise ValueError(f"Expected one SessionStart command for {source}")
        hook = matches[0]["hooks"][0]
        output = subprocess.run(
            shlex.split(hook["command"]),
            input=json.dumps({"hook_event_name": "SessionStart", "source": source}),
            capture_output=True,
            text=True,
            cwd=ROOT / "docs" if source == "resume" else ROOT,
            timeout=hook["timeout"],
            check=True,
        ).stdout
        if "AGENTS.md" not in output or "docs/development/handoff.md" not in output:
            raise ValueError(f"SessionStart did not return project pointers for {source}")


def check_docs(roles, skills):
    development = ROOT / "docs" / "development"
    docs = [ROOT / name for name in (
        "README.md", "README.en.md", "CHANGELOG.md", "SECURITY.md", "AGENTS.md", "CONTRIBUTING.md",
        "docs/guide.md", "docs/quickstart.md", "docs/architecture.md",
    )]
    docs.extend(sorted(development.glob("*.md")))
    docs.extend(sorted((development / "audit").glob("*.md")))
    docs.extend(ROOT / name for name in ("docs/ISSUES.md", "docs/README.md", "examples/README.md", "benchmarks/README.md"))
    for path in docs:
        for link in re.findall(r"\]\(([^)]+)\)", path.read_text(encoding="utf-8")):
            target = link.split("#", 1)[0]
            if target and "://" not in target and not (path.parent / target).exists():
                raise ValueError(f"Missing documentation target {target} in {path}")

    workflow = (development / "workflow.md").read_text(encoding="utf-8")
    if any(f"`{role}`" not in workflow for role in roles):
        raise ValueError("An agent is missing from the workflow guide")
    if any(f"`${skill}`" not in workflow for skill in skills):
        raise ValueError("A skill is missing from the workflow guide")


if __name__ == "__main__":
    try:
        roles = check_agents()
        skills = check_skills()
        check_hook()
        check_docs(roles, skills)
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        sys.exit(f"Harness check failed: {error}")
    print(f"Passed: {len(roles)} agent definitions, {len(skills)} skills, SessionStart and local documentation links.")
