#!/usr/bin/env python3
"""Check a repository against the mechanical part of repo-conventions.

Usage: check-conventions.py [REPO_ROOT]    (default: the current directory)

Errors (exit 1):
  * a workflow action not pinned to a full 40-hex commit SHA;
  * a workflow without top-level `permissions` or `concurrency`, or a job without
    `timeout-minutes`;
  * a skill (skills/*/SKILL.md) whose `name` is missing or differs from its folder, whose
    `description` is empty, or whose description has no TRIGGER clause (exceptions: EXEMPT);
  * a `notion:` URL that scripts/sync-notion.py cannot map to a 32-character page id, or
    that two skills share.

  * a [[link]] that names no skill and no file in conventions/. A link inside a `code span`
    is syntax being shown, not a link, so it is skipped.

A repo with no .github/workflows or no skills folder skips that rule.
"""

import re
import sys
from pathlib import Path

# Skills that need no TRIGGER clause, with the reason.
EXEMPT_FROM_TRIGGER = {
    "working-with-alex": "always loaded by an @import, never trigger-loaded",
}

FRONTMATTER = re.compile(r"\A---\n(.*?)\n---\n", re.DOTALL)
PINNED = re.compile(r"@[0-9a-f]{40}(\s|$)")
NOTION_PAGE_ID = re.compile(r"([0-9a-f]{32})(?:[?#].*)?$")  # the same pattern as sync-notion.py
LINK = re.compile(r"\[\[([^\[\]\n]+)\]\]")
CODE_SPAN = re.compile(r"`[^`\n]*`")
BLOCK_SCALARS = {">", "|", ">-", "|-", ">+", "|+"}


def read_frontmatter_field(frontmatter: str, key: str) -> str | None:
    """Return a frontmatter value, unquoted. Join the lines of a block scalar."""
    lines = frontmatter.splitlines()
    for index, line in enumerate(lines):
        match = re.match(rf"{key}:[ \t]*(.*?)[ \t]*$", line)
        if not match:
            continue
        value = match.group(1)
        if value in BLOCK_SCALARS:
            body = []
            for following in lines[index + 1:]:
                if not following.startswith((" ", "\t")):
                    break
                body.append(following.strip())
            return " ".join(body)
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
            value = value[1:-1]
        return value
    return None


def check_workflow(path: Path, label: str) -> list[str]:
    """Line-based, so the script needs no YAML library."""
    errors = []
    lines = path.read_text().splitlines()
    for number, line in enumerate(lines, start=1):
        match = re.match(r"\s*(?:-\s+)?uses:\s*(\S+)", line)
        if not match:
            continue
        action = match.group(1)
        if action.startswith(("./", "docker://")):
            continue
        if not PINNED.search(action + " "):
            errors.append(
                f"{label}:{number}: action {action} is not pinned to a full commit SHA. "
                "Pin it as owner/repo@<40 hex> # <version>."
            )
    for key in ("permissions", "concurrency"):
        if not any(re.match(rf"{key}:", line) for line in lines):
            errors.append(f"{label}: no top-level `{key}:`.")

    jobs: dict[str, bool] = {}  # job id -> has timeout-minutes
    current = None
    in_jobs = False
    for line in lines:
        if re.match(r"jobs:\s*$", line):
            in_jobs = True
        elif in_jobs and re.match(r"\S", line):
            in_jobs = False
        if not in_jobs:
            continue
        job = re.match(r"  ([\w-]+):\s*$", line)
        if job:
            current = job.group(1)
            jobs[current] = False
        elif current and re.match(r"    timeout-minutes:", line):
            jobs[current] = True
    for job_id, has_timeout in jobs.items():
        if not has_timeout:
            errors.append(f"{label}: job `{job_id}` has no `timeout-minutes:`.")
    return errors


def check_workflows(root: Path) -> list[str]:
    errors = []
    for path in sorted((root / ".github" / "workflows").glob("*.y*ml")):
        errors += check_workflow(path, str(path.relative_to(root)))
    return errors


def check_skills(root: Path) -> list[str]:
    errors = []
    notion_ids: dict[str, str] = {}
    for path in sorted((root / "skills").glob("*/SKILL.md")):
        label = str(path.relative_to(root))
        match = FRONTMATTER.match(path.read_text())
        if not match:
            errors.append(f"{label}: no frontmatter.")
            continue
        frontmatter = match.group(1)

        name = read_frontmatter_field(frontmatter, "name")
        if not name:
            errors.append(f"{label}: `name` is missing or empty.")
        elif name != path.parent.name:
            errors.append(f"{label}: `name` is {name!r} but the folder is {path.parent.name!r}.")

        description = read_frontmatter_field(frontmatter, "description")
        if not description:
            errors.append(f"{label}: `description` is missing or empty.")
        elif "TRIGGER" not in description and path.parent.name not in EXEMPT_FROM_TRIGGER:
            errors.append(
                f"{label}: the description has no TRIGGER clause, so nothing loads the skill. "
                "Add `TRIGGER — <when to load it>`, or list the skill in EXEMPT_FROM_TRIGGER "
                "with the reason."
            )

        url = read_frontmatter_field(frontmatter, "notion")
        if url is not None:
            page = NOTION_PAGE_ID.search(url.rstrip("/"))
            if not page:
                errors.append(
                    f"{label}: `notion:` {url!r} holds no 32-character page id, "
                    "so scripts/sync-notion.py cannot map it."
                )
            elif page.group(1) in notion_ids:
                errors.append(
                    f"{label}: `notion:` page is also used by {notion_ids[page.group(1)]}."
                )
            else:
                notion_ids[page.group(1)] = label
    return errors


def check_links(root: Path) -> list[str]:
    known = {path.parent.name for path in root.glob("skills/*/SKILL.md")}
    known |= {path.stem for path in root.glob("conventions/*.md")}
    documents = [*root.glob("skills/*/*.md"), *root.glob("conventions/*.md")]
    documents += [root / "CLAUDE.md"] if (root / "CLAUDE.md").exists() else []
    errors = []
    for path in sorted(documents):
        for number, line in enumerate(path.read_text().splitlines(), start=1):
            for target in LINK.findall(CODE_SPAN.sub("", line)):
                if target not in known:
                    errors.append(
                        f"{path.relative_to(root)}:{number}: [[{target}]] names no skill or "
                        "convention. Write that note, point at an existing one, or put the "
                        "text in a `code span`."
                    )
    return errors


def main() -> int:
    if len(sys.argv) > 2 or sys.argv[1:] in (["-h"], ["--help"]):
        print(__doc__)
        return 2
    root = Path(sys.argv[1] if len(sys.argv) == 2 else ".").resolve()
    errors = check_workflows(root) + check_skills(root) + check_links(root)
    for error in errors:
        print(f"ERROR {error}", file=sys.stderr)
    print(f"check-conventions: {len(errors)} errors")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
