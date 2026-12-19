"""Tests for scripts/check-conventions.py: a passing and a failing fixture per rule.

Run: python3 -m unittest <path to this file>
"""

import importlib.util
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
# The script sits in scripts/; the test sits beside it or in a tests/ folder next to scripts/.
SCRIPT = next(
    folder / "check-conventions.py"
    for folder in (HERE, HERE.parent / "scripts")
    if (folder / "check-conventions.py").exists()
)
spec = importlib.util.spec_from_file_location("check_conventions", SCRIPT)
assert spec is not None and spec.loader is not None
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

SHA = "a" * 40
GOOD_WORKFLOW = f"""name: X
on: push
permissions:
  contents: read
concurrency:
  group: x
jobs:
  one:
    runs-on: ubuntu-24.04
    timeout-minutes: 5
    steps:
      - uses: actions/checkout@{SHA} # v1
      - uses: ./local-action
"""
GOOD_SKILL = """---
name: demo
description: Does a thing. TRIGGER — before doing the thing.
notion: https://app.notion.com/p/{page}
---

# Demo
"""
PAGE_A = "1" * 32
PAGE_B = "2" * 32


class Fixture(tempfile.TemporaryDirectory):  # type: ignore[type-arg]
    def __enter__(self) -> "Fixture":
        return self

    def put(self, relative: str, text: str) -> None:
        path = Path(self.name) / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)

    @property
    def root(self) -> Path:
        return Path(self.name)


def workflow_errors(text: str) -> list[str]:
    with Fixture() as fixture:
        fixture.put(".github/workflows/w.yml", text)
        return check.check_workflows(fixture.root)


def skill_errors(text: str, folder: str = "demo", extra: dict[str, str] | None = None) -> list[str]:
    with Fixture() as fixture:
        fixture.put(f"skills/{folder}/SKILL.md", text)
        for relative, content in (extra or {}).items():
            fixture.put(relative, content)
        return check.check_skills(fixture.root)


class WorkflowRules(unittest.TestCase):
    def test_good_workflow_passes(self) -> None:
        self.assertEqual(workflow_errors(GOOD_WORKFLOW), [])

    def test_tag_pinned_action_fails(self) -> None:
        errors = workflow_errors(GOOD_WORKFLOW.replace(f"@{SHA}", "@v4"))
        self.assertEqual(len(errors), 1)
        self.assertIn("not pinned", errors[0])

    def test_short_sha_fails(self) -> None:
        self.assertEqual(len(workflow_errors(GOOD_WORKFLOW.replace(SHA, "abc1234"))), 1)

    def test_missing_permissions_fails(self) -> None:
        errors = workflow_errors(GOOD_WORKFLOW.replace("permissions:\n  contents: read\n", ""))
        self.assertEqual(len(errors), 1)
        self.assertIn("permissions", errors[0])

    def test_missing_concurrency_fails(self) -> None:
        errors = workflow_errors(GOOD_WORKFLOW.replace("concurrency:\n  group: x\n", ""))
        self.assertEqual(len(errors), 1)
        self.assertIn("concurrency", errors[0])

    def test_job_without_timeout_fails(self) -> None:
        errors = workflow_errors(GOOD_WORKFLOW.replace("    timeout-minutes: 5\n", ""))
        self.assertEqual(len(errors), 1)
        self.assertIn("timeout-minutes", errors[0])


class SkillRules(unittest.TestCase):
    def test_good_skill_passes(self) -> None:
        self.assertEqual(skill_errors(GOOD_SKILL.format(page=PAGE_A)), [])

    def test_missing_name_fails(self) -> None:
        text = GOOD_SKILL.format(page=PAGE_A).replace("name: demo\n", "")
        self.assertIn("`name`", skill_errors(text)[0])

    def test_name_differing_from_folder_fails(self) -> None:
        self.assertIn("folder", skill_errors(GOOD_SKILL.format(page=PAGE_A), folder="other")[0])

    def test_empty_description_fails(self) -> None:
        text = GOOD_SKILL.format(page=PAGE_A).replace(
            "description: Does a thing. TRIGGER — before doing the thing.", "description:"
        )
        self.assertIn("`description`", skill_errors(text)[0])

    def test_description_without_trigger_fails(self) -> None:
        text = GOOD_SKILL.format(page=PAGE_A).replace(" TRIGGER — before doing the thing.", "")
        self.assertIn("TRIGGER", skill_errors(text)[0])

    def test_exempt_skill_without_trigger_passes(self) -> None:
        text = "---\nname: working-with-alex\ndescription: Always loaded.\n---\n"
        self.assertEqual(skill_errors(text, folder="working-with-alex"), [])

    def test_block_scalar_description_is_read(self) -> None:
        text = "---\nname: demo\ndescription: >\n  Does a thing.\n  TRIGGER — now.\n---\n"
        self.assertEqual(skill_errors(text), [])

    def test_skill_without_notion_url_passes(self) -> None:
        text = "---\nname: demo\ndescription: A. TRIGGER — b.\n---\n"
        self.assertEqual(skill_errors(text), [])

    def test_unmappable_notion_url_fails(self) -> None:
        text = GOOD_SKILL.format(page="not-a-page-id")
        self.assertIn("32-character", skill_errors(text)[0])

    def test_shared_notion_page_fails(self) -> None:
        other = GOOD_SKILL.format(page=PAGE_A).replace("name: demo", "name: other")
        errors = skill_errors(GOOD_SKILL.format(page=PAGE_A), extra={"skills/other/SKILL.md": other})
        self.assertEqual(len(errors), 1)
        self.assertIn("also used", errors[0])

    def test_distinct_notion_pages_pass(self) -> None:
        other = GOOD_SKILL.format(page=PAGE_B).replace("name: demo", "name: other")
        self.assertEqual(
            skill_errors(GOOD_SKILL.format(page=PAGE_A), extra={"skills/other/SKILL.md": other}), []
        )


class LinkRule(unittest.TestCase):
    def errors(self, body: str) -> list[str]:
        with Fixture() as fixture:
            fixture.put("skills/demo/SKILL.md", GOOD_SKILL.format(page=PAGE_A) + body)
            fixture.put("conventions/style.md", "# Style\n")
            return check.check_links(fixture.root)

    def test_links_to_skill_and_convention_pass(self) -> None:
        self.assertEqual(self.errors("See [[demo]] and [[style]].\n"), [])

    def test_dangling_link_fails(self) -> None:
        errors = self.errors("See [[nowhere]].\n")
        self.assertEqual(len(errors), 1)
        self.assertIn("[[nowhere]]", errors[0])

    def test_link_in_code_span_passes(self) -> None:
        self.assertEqual(self.errors("Write `[[skill]]` for a pointer.\n"), [])


class Main(unittest.TestCase):
    def run_main(self, fixture: Fixture) -> int:
        import sys
        saved = sys.argv
        sys.argv = ["check-conventions.py", str(fixture.root)]
        try:
            return int(check.main())
        finally:
            sys.argv = saved

    def test_clean_repo_exits_zero(self) -> None:
        with Fixture() as fixture:
            fixture.put("skills/demo/SKILL.md", GOOD_SKILL.format(page=PAGE_A) + "[[demo]]\n")
            self.assertEqual(self.run_main(fixture), 0)

    def test_dangling_link_exits_one(self) -> None:
        with Fixture() as fixture:
            fixture.put("skills/demo/SKILL.md", GOOD_SKILL.format(page=PAGE_A) + "[[nowhere]]\n")
            self.assertEqual(self.run_main(fixture), 1)

    def test_error_exits_one(self) -> None:
        with Fixture() as fixture:
            fixture.put(".github/workflows/w.yml", GOOD_WORKFLOW.replace(SHA, "v4"))
            self.assertEqual(self.run_main(fixture), 1)


if __name__ == "__main__":
    unittest.main()
