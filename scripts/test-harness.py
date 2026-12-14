"""Check project skill discovery without touching installed skills."""
from pathlib import Path
import runpy
import tempfile
import unittest


class SkillDiscovery(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.check = runpy.run_path(str(Path(__file__).with_name("check-harness.py")))["check_skills"]
        self.check.__globals__["ROOT"] = root
        workflow = root / "docs/development/workflow.md"
        workflow.parent.mkdir(parents=True)
        workflow.write_text("`$jdocindex-test`", encoding="utf8")
        self.folder = root / ".agents/skills/jdocindex-test"
        self.folder.mkdir(parents=True)
        (self.folder.parent / "third-party").mkdir()

    def test_local_skill_ignored(self):
        (self.folder / "SKILL.md").write_text(
            "---\nname: jdocindex-test\ndescription: Test\n---\n", encoding="utf8")
        self.assertEqual(["jdocindex-test"], self.check())

    def test_registered_skill_missing(self):
        self.folder.rmdir()
        with self.assertRaisesRegex(ValueError, "Missing project skills"):
            self.check()

    def test_project_name_mismatch(self):
        (self.folder / "SKILL.md").write_text(
            "---\nname: jdocindex-other\ndescription: Test\n---\n", encoding="utf8")
        with self.assertRaisesRegex(ValueError, "Invalid skill frontmatter"):
            self.check()


if __name__ == "__main__":
    unittest.main()
