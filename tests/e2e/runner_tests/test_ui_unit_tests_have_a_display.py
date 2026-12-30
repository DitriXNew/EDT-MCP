# SPDX-License-Identifier: AGPL-3.0-or-later
"""The unit tests that open SWT widgets must run on CI: without a display they skip themselves and stay green."""
import importlib.util
import re
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / ".github/scripts/check_ui_tests_ran.py"
spec = importlib.util.spec_from_file_location("check_ui_tests_ran", SCRIPT)
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

REPORT = """<?xml version="1.0" encoding="UTF-8"?>
<testsuite tests="2">
  <testcase classname="p.GeneralTabTest" name="opens">%s</testcase>
  <testcase classname="p.GeneralTabTest" name="other"><skipped message="needs a live infobase"/></testcase>
</testsuite>
"""


class UiUnitTestsHaveADisplayTest(unittest.TestCase):
    def run_check(self, first_case):
        with tempfile.TemporaryDirectory() as root:
            if first_case is not None:
                folder = Path(root, "some.tests/target/surefire-reports")
                folder.mkdir(parents=True)
                (folder / "TEST-p.GeneralTabTest.xml").write_text(REPORT % first_case, encoding="utf-8")
            return check.skipped_without_display(root), check.main(root)

    def test_a_ui_test_skipped_without_a_display_fails_the_build(self):
        skip = '<skipped message="%s"/>' % check.NO_DISPLAY
        self.assertEqual(((1, ["p.GeneralTabTest.opens"]), 1), self.run_check(skip))

    def test_other_skips_do_not_fail_the_build(self):
        self.assertEqual(((1, []), 0), self.run_check(""))

    def test_missing_reports_fail_the_build(self):
        self.assertEqual(((0, []), 1), self.run_check(None))

    def test_every_display_skip_in_the_unit_tests_uses_the_message_the_check_looks_for(self):
        gates = [(source.name, line.strip()) for source in (ROOT / "mcp/tests").rglob("*.java")
                 for line in source.read_text(encoding="utf-8").splitlines()
                 if re.search(r'assumeTrue\("[^"]*display', line, re.IGNORECASE)]
        self.assertTrue(gates)
        self.assertEqual([], [gate for gate in gates if check.NO_DISPLAY not in gate[1]])

    def test_the_display_action_installs_xvfb_for_real(self):
        action = (ROOT / ".github/actions/setup-display/action.yml").read_text(encoding="utf-8")
        install = [line for line in action.splitlines() if "apt-get install" in line]
        self.assertEqual(1, len(install), install)
        self.assertIn(" xvfb ", install[0])
        self.assertNotIn("||", install[0], "a failed install must fail the job")

    def test_build_and_coverage_run_the_unit_tests_under_a_display_and_check_it(self):
        for name in ("build.yml", "coverage.yml"):
            with self.subTest(workflow=name):
                workflow = (ROOT / ".github/workflows" / name).read_text(encoding="utf-8")
                full = [line for line in workflow.splitlines()
                        if "mvn-retry.sh" in line and "clean verify" in line and "coreOnly" not in line]
                self.assertEqual(1, len(full), full)
                self.assertIn("run: xvfb-run ", full[0])
                self.assertIn("run: python3 .github/scripts/check_ui_tests_ran.py mcp/tests", workflow)
                self.assertLess(workflow.index("uses: ./.github/actions/setup-display"), workflow.index(full[0]))
                self.assertLess(workflow.index(full[0]), workflow.index("check_ui_tests_ran.py"))


if __name__ == "__main__":
    unittest.main()
