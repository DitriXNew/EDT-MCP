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


# An assumption call up to its semicolon; a string literal may hold a semicolon or an escaped quote.
GATE = re.compile(r'\bassume\w*\(((?:"(?:\\.|[^"\\])*"|[^;"])*)\);')


class UiUnitTestsHaveADisplayTest(unittest.TestCase):
    def run_check(self, first_case, report=REPORT):
        with tempfile.TemporaryDirectory() as root:
            if first_case is not None:
                folder = Path(root, "some.tests/target/surefire-reports")
                folder.mkdir(parents=True)
                (folder / "TEST-p.GeneralTabTest.xml").write_text(report % first_case, encoding="utf-8")
            return check.skipped_without_display(root), check.main(root)

    def test_a_ui_test_skipped_without_a_display_fails_the_build(self):
        skip = '<skipped message="%s"/>' % check.NO_DISPLAY
        self.assertEqual(((1, 2, ["p.GeneralTabTest.opens"]), 1), self.run_check(skip))

    def test_a_skip_in_any_test_bundle_is_found(self):
        skip = '<skipped message="%s"/>' % check.NO_DISPLAY
        with tempfile.TemporaryDirectory() as root:
            for bundle, case in (("a.tests", ""), ("com.ditrix.edt.mcp.server.semantic.tests", skip)):
                folder = Path(root, bundle, "target/surefire-reports")
                folder.mkdir(parents=True)
                (folder / "TEST-p.GeneralTabTest.xml").write_text(REPORT % case, encoding="utf-8")
            self.assertEqual((2, 4, ["p.GeneralTabTest.opens"]), check.skipped_without_display(root))

    def test_the_reason_is_read_from_the_message_and_from_the_text(self):
        for skip in ('<skipped message="Test skipped">%s</skipped>' % check.NO_DISPLAY,
                     '<skipped>%s</skipped>' % check.NO_DISPLAY):
            with self.subTest(skip=skip):
                self.assertEqual(((1, 2, ["p.GeneralTabTest.opens"]), 1), self.run_check(skip))

    def test_other_skips_do_not_fail_the_build(self):
        self.assertEqual(((1, 2, []), 0), self.run_check(""))

    def test_missing_reports_fail_the_build(self):
        self.assertEqual(((0, 0, []), 1), self.run_check(None))

    def test_reports_that_name_no_test_fail_the_build(self):
        self.assertEqual(((1, 0, []), 1), self.run_check("", '<testsuite tests="0">%s</testsuite>\n'))

    def test_every_display_skip_in_the_unit_tests_uses_the_message_the_check_looks_for(self):
        """A gate is an assumption that reads DISPLAY or WAYLAND_DISPLAY, or whose message speaks of a display."""
        gates = [(source.name, " ".join(call.split())) for source in (ROOT / "mcp/tests").rglob("*.java")
                 for call in GATE.findall(source.read_text(encoding="utf-8"))
                 if re.search(r'getenv\(\s*"(?:WAYLAND_)?DISPLAY"|^\s*"[^"]*display', call, re.IGNORECASE)]
        self.assertTrue(gates)
        self.assertEqual([], [gate for gate in gates if '"%s"' % check.NO_DISPLAY not in gate[1]])

    def test_a_semicolon_in_a_message_does_not_hide_a_gate(self):
        source = 'assumeTrue("No display; skipping \\"SWT\\" tests",\n    System.getenv("DISPLAY") != null);'
        self.assertEqual(['"No display; skipping \\"SWT\\" tests",\n    System.getenv("DISPLAY") != null'],
                         GATE.findall(source))

    def test_the_display_action_installs_xvfb_for_real(self):
        action = (ROOT / ".github/actions/setup-display/action.yml").read_text(encoding="utf-8")
        install = [line.strip() for line in action.splitlines() if "apt-get install" in line]
        self.assertEqual(1, len(install), install)
        self.assertTrue(install[0].startswith("sudo apt-get install "), install[0])
        self.assertIn(" xvfb ", install[0])
        self.assertNotIn("||", install[0], "a failed install must fail the job")

    def test_build_and_coverage_run_the_unit_tests_under_a_display_and_check_it(self):
        for name in ("build.yml", "coverage.yml"):
            with self.subTest(workflow=name):
                workflow = (ROOT / ".github/workflows" / name).read_text(encoding="utf-8").replace("\r\n", "\n")
                full = [line for line in workflow.splitlines()
                        if "mvn-retry.sh" in line and "clean verify" in line and "coreOnly" not in line]
                self.assertEqual(1, len(full), full)
                self.assertTrue(full[0].strip().startswith("run: xvfb-run -a "), full[0])
                display = "      - name: Set up a virtual display for the UI tests\n        uses: ./.github/actions/setup-display\n"
                checked = "      - name: Check that the UI tests ran\n        run: python3 .github/scripts/check_ui_tests_ran.py mcp/tests\n"
                self.assertEqual(1, workflow.count(display))
                self.assertEqual(1, workflow.count(checked))
                step = re.match(r"      - .*\n(?:        .*\n|[ \t]*\n)*", workflow[workflow.index(checked):])[0]
                self.assertEqual(checked, step.rstrip() + "\n", "the check runs as written, with no condition and failing the job")
                self.assertLess(workflow.index(display), workflow.index(full[0]))
                self.assertLess(workflow.index(full[0]), workflow.index(checked))


if __name__ == "__main__":
    unittest.main()
