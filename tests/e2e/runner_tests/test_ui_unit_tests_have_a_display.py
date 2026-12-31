# SPDX-License-Identifier: AGPL-3.0-or-later
"""The unit tests that open SWT widgets must run on CI: without a display they skip themselves and stay green."""
import importlib.util
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / ".github/scripts/check_ui_tests_ran.py"
spec = importlib.util.spec_from_file_location("check_ui_tests_ran", SCRIPT)
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

ACTION_RUNS = """runs:
  using: composite
  steps:
    # A bad index in a third-party list we do not use makes apt-get update exit 100; the install is the real gate.
    - shell: bash
      run: |
        sudo rm -f /etc/apt/sources.list.d/google-chrome.list /etc/apt/sources.list.d/microsoft-prod.list
        sudo apt-get update || sudo apt-get update || true
        sudo apt-get install -y --no-install-recommends xvfb libgtk-3-0t64 libxtst6 fonts-dejavu
"""

MAVEN = {name: '      - name: %s\n        working-directory: mcp\n        env:\n          MAVEN_OPTS: %s\n'
                '        run: xvfb-run -a -s "-screen 0 1920x1080x24" bash "$GITHUB_WORKSPACE/.github/scripts/mvn-retry.sh" clean verify'
                ' --batch-mode --no-transfer-progress -T 1C\n' % step
         for name, step in (("build.yml", ("Maven build", "-Xmx2g -XX:+UseParallelGC -Duser.language=en -Duser.country=US")),
                            ("coverage.yml", ("Maven build + unit tests (unit jacoco.exec)", "-Xmx2g -XX:+UseParallelGC")))}

REPORT = """<?xml version="1.0" encoding="UTF-8"?>
<testsuite tests="2">
  <testcase classname="p.GeneralTabTest" name="opens">%s</testcase>
  <testcase classname="p.GeneralTabTest" name="other"><skipped message="needs a live infobase"/></testcase>
</testsuite>
"""


def literal_end(code, start):
    """Where the string, text block or character literal that starts at `start` ends."""
    if code.startswith('"""', start):
        end = code.find('"""', start + 3)
        return len(code) if end < 0 else end + 3
    at = start + 1
    while at < len(code) and code[at] != code[start]:
        at += 2 if code[at] == "\\" else 1
    return at + 1


def without_comments(code):
    """Java source with each comment replaced by a space and every literal kept as written."""
    out, at = [], 0
    while at < len(code):
        if code.startswith("//", at) or code.startswith("/*", at):
            end = code.find("\n" if code[at + 1] == "/" else "*/", at + 2)
            at = len(code) if end < 0 else end + (0 if code[at + 1] == "/" else 2)
            out.append(" ")
        elif code[at] in "\"'":
            end = literal_end(code, at)
            out.append(code[at:end])
            at = end
        else:
            out.append(code[at])
            at += 1
    return "".join(out)


def assumptions(code):
    """The arguments of every assume...(...) call and of every assumption exception thrown by hand: literals as written,
    the Java around them with its whitespace collapsed."""
    code = without_comments(code)
    for call in re.finditer(r"\bassume\w*\s*\(|\bnew\s+[\w.]*\b(?:AssumptionViolatedException|TestAbortedException)\s*\(", code):
        at, depth, parts, plain = call.end(), 1, [], ""
        while at < len(code):
            if code[at] in "\"'":
                end = literal_end(code, at)
                parts += [re.sub(r"\s+", " ", plain), code[at:end]]
                at, plain = end, ""
                continue
            depth += {"(": 1, ")": -1}.get(code[at], 0)
            if not depth:
                break
            plain += code[at]
            at += 1
        # Literals joined by + are one message, as Java builds it
        yield re.sub(r'"\s*\+\s*"', "", "".join(parts + [re.sub(r"\s+", " ", plain)]).strip())


def unescaped(literal):
    """A Java literal as the program sees it: unicode escapes first, as the compiler reads them, then the others."""
    text = re.sub(r"\\u+([0-9a-fA-F]{4})", lambda found: chr(int(found[1], 16)), literal)
    return re.sub(r"\\(.)", lambda found: " " if found[1] in "ntrbfs" else found[1], text)


def is_gate(arguments):
    """An assumption that names DISPLAY or WAYLAND_DISPLAY or asks SWT for its display, in any call, or any literal of
    which speaks of a display in any words, wherever the message is built (a display name is something else). A message
    that speaks of a display for another reason is taken for a gate too: a missed gate would let UI tests skip unseen, a
    wrong one only asks for other words."""
    literals = [unescaped(literal) for literal in re.findall(r'"(?:[^"\\]|\\.)*"', arguments)]
    return (re.search(r'"(?:WAYLAND_)?DISPLAY"', arguments) is not None
            or re.search(r"\bDisplay\s*\.\s*(?:getCurrent|getDefault)\b", arguments) is not None
            or any(re.search(r"\bdisplays?\b(?!\s+names?\b)", literal, re.IGNORECASE) for literal in literals))


def step(workflow, first):
    """The step that starts with `first`, up to the next step: comments and blank lines inside it are its own."""
    lines = workflow[workflow.index(first):].splitlines(keepends=True)
    taken = [lines[0]]
    for line in lines[1:]:
        if re.match(r" {0,6}\S", line) and not line.lstrip().startswith("#"):
            break
        taken.append(line)
    while taken and (not taken[-1].strip() or taken[-1].lstrip().startswith("#")):
        taken.pop()  # what stands before the next step
    return "".join(taken)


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

    def test_the_script_fails_the_step_by_its_exit_code(self):
        for name, case, code in (("no report", None, 1), ("a display skip", '<skipped message="%s"/>' % check.NO_DISPLAY, 1),
                                 ("another skip", "", 0)):
            with self.subTest(name), tempfile.TemporaryDirectory() as root:
                if case is not None:
                    folder = Path(root, "some.tests/target/surefire-reports")
                    folder.mkdir(parents=True)
                    (folder / "TEST-p.GeneralTabTest.xml").write_text(REPORT % case, encoding="utf-8")
                done = subprocess.run([sys.executable, str(SCRIPT), root], capture_output=True, text=True)
                self.assertEqual(code, done.returncode, done.stdout + done.stderr)

    def test_other_skips_do_not_fail_the_build(self):
        self.assertEqual(((1, 2, []), 0), self.run_check(""))

    def test_missing_reports_fail_the_build(self):
        self.assertEqual(((0, 0, []), 1), self.run_check(None))

    def test_reports_that_name_no_test_fail_the_build(self):
        self.assertEqual(((1, 0, []), 1), self.run_check("", '<testsuite tests="0">%s</testsuite>\n'))

    def test_every_display_skip_in_the_unit_tests_uses_the_message_the_check_looks_for(self):
        """A gate is an assumption that reads DISPLAY or WAYLAND_DISPLAY, or whose message speaks of a display."""
        gates = [(source.name, call) for source in (ROOT / "mcp/tests").rglob("*.java")
                 for call in assumptions(source.read_text(encoding="utf-8")) if is_gate(call)]
        self.assertTrue(gates)
        self.assertEqual([], [gate for gate in gates if check.NO_DISPLAY not in gate[1]])

    def test_a_semicolon_in_a_message_does_not_hide_a_gate(self):
        source = 'assumeTrue("No display; skipping \\"SWT\\" tests",\n    System.getenv("DISPLAY") != null);'
        self.assertEqual(['"No display; skipping \\"SWT\\" tests", System.getenv("DISPLAY") != null'], list(assumptions(source)))

    def test_a_gate_is_found_whatever_legal_java_surrounds_it(self):
        reason = '"%s"' % check.NO_DISPLAY
        for source in ('Assume.assumeTrue\n    (%s, System.getenv ("DISPLAY") != null);',
                       'assumeTrue(/* a; b ) */ %s, // c; d )\n    System.getenv(\n"WAYLAND_DISPLAY") != null);',
                       'assumeTrue(%s, isSet(System.getenv("DISPLAY")));'):
            with self.subTest(source=source):
                gates = [call for call in assumptions(source % reason) if is_gate(call)]
                self.assertEqual(1, len(gates), gates)
                self.assertIn(reason, gates[0])
        self.assertEqual([], [call for call in assumptions('// assumeTrue("no display", x);\n/* assumeTrue("no display", y); */') if is_gate(call)])
        self.assertTrue(is_gate('"No X server", System.getenv().containsKey("DISPLAY")'))
        for gate in ('"SWT tests need a " + "display", ok', '"Tests of \\"SWT\\" need a display", ok', '"Tests need available displays", ok',
                     '"Needs a graphical display", ok', '"No SWT display", ok', '"Requires display", ok', '"Display is not available", ok',
                     'getClass().getSimpleName() + ": no display", ok', 'String.format("No display for %s", name), ok', '("No display"), ok',
                     'ok, "No display"'):
            self.assertTrue(is_gate(next(assumptions("assumeTrue(%s);" % gate))), gate)
        for gate in ('org.eclipse.swt.widgets.Display.getCurrent() != null', 'Display.getDefault() != null', '"No\\ndisplay", ok',
                     '"No \\u0064isplay", ok', '"No\\u0020display", ok'):
            self.assertTrue(is_gate(next(assumptions("assumeTrue(%s);" % gate))), gate)
        thrown = [call for call in assumptions('if (d == null) throw new org.junit.AssumptionViolatedException("No display");') if is_gate(call)]
        self.assertEqual(['"No display"'], thrown)
        self.assertEqual([], list(assumptions("assertThrows(org.junit.AssumptionViolatedException.class, this::run);")))
        self.assertFalse(is_gate('"The display name is localized in English only", Locale.getDefault() != null'))
        self.assertFalse(is_gate('"Needs a tree", tree.display() != null'), "a name in the code is not a message")

    def test_a_reason_is_compared_as_written(self):
        changed = 'assumeTrue("%s", System.getenv("DISPLAY") != null);' % check.NO_DISPLAY.replace(" display", "  display")
        gates = [call for call in assumptions(changed) if is_gate(call)]
        self.assertEqual(1, len(gates), gates)
        self.assertNotIn('"%s"' % check.NO_DISPLAY, gates[0])

    def test_the_display_action_installs_xvfb_for_real(self):
        """What the action runs, as written: no condition, no `continue-on-error`, and nothing after the install
        that would hide its failure. Only `apt-get update` may fail, for a list of another vendor."""
        action = (ROOT / ".github/actions/setup-display/action.yml").read_text(encoding="utf-8").replace("\r\n", "\n")
        self.assertEqual(ACTION_RUNS, action[action.index("runs:\n"):])

    def test_build_and_coverage_run_the_unit_tests_under_a_display_and_check_it(self):
        for name in ("build.yml", "coverage.yml"):
            with self.subTest(workflow=name):
                workflow = (ROOT / ".github/workflows" / name).read_text(encoding="utf-8").replace("\r\n", "\n")
                full = [line for line in workflow.splitlines()
                        if "mvn-retry.sh" in line and "clean verify" in line and "coreOnly" not in line]
                self.assertEqual(1, len(full), full)
                maven = MAVEN[name]
                self.assertEqual(1, workflow.count(maven))
                self.assertEqual(maven, step(workflow, maven), "Maven runs as written under the display, failing the job")
                display = "      - name: Set up a virtual display for the UI tests\n        uses: ./.github/actions/setup-display\n"
                checked = "      - name: Check that the UI tests ran\n        run: python3 .github/scripts/check_ui_tests_ran.py mcp/tests\n"
                self.assertEqual(1, workflow.count(display))
                self.assertEqual(1, workflow.count(checked))
                self.assertEqual(display, step(workflow, display), "the display is set up as written, with no condition and failing the job")
                self.assertEqual(checked, step(workflow, checked), "the check runs as written, with no condition and failing the job")
                self.assertNotRegex(workflow, r"(?m)^    continue-on-error\s*:", "no job lets a failed step pass")
                self.assertLess(workflow.index(display), workflow.index(full[0]))
                self.assertLess(workflow.index(full[0]), workflow.index(checked))

    def test_a_step_is_read_up_to_the_next_step(self):
        first = "      - name: A\n        run: a\n"
        for added in ("\n        if: false\n", "      # note\n        continue-on-error: true\n", "# note\n\n        if: false\n"):
            with self.subTest(added=added):
                self.assertEqual(first + added.rstrip("\n") + "\n", step(first + added + "\n      # next\n      - name: B\n", first))
        self.assertEqual(first, step(first + "\n      # before B\n      - name: B\n        run: b\n", first))
        self.assertEqual(first, step(first + "\n  other-job:\n", first))


if __name__ == "__main__":
    unittest.main()
