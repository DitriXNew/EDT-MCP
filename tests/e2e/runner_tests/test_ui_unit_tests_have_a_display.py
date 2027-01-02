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
    """Where the string, text block or character literal that starts at `start` ends: an escaped quote ends none."""
    quote = '"""' if code.startswith('"""', start) else code[start]
    at = start + len(quote)
    while at < len(code) and not code.startswith(quote, at):
        at += 2 if code[at] == "\\" else 1
    return at + len(quote)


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


def unicode_unescaped(code):
    """Java source with its unicode escapes replaced, as the compiler replaces them before it reads anything else: a
    letter of a name, a quote, a parenthesis or the end of a comment or of a line may be written as one. A backslash
    that follows an odd number of backslashes starts none."""
    return re.sub(r"(?<!\\)((?:\\\\)*)\\u+([0-9a-fA-F]{4})", lambda found: found[1] + chr(int(found[2], 16)).replace("\r", "\n"), code)


def assumptions(code):
    """The arguments of every assume...(...) call and of every assumption exception made by hand, whatever stands
    before its class name: literals as written, the Java around them with its whitespace collapsed."""
    code = without_comments(unicode_unescaped(code))
    for call in re.finditer(r"\bassume\w*\s*\(|\b(?:AssumptionViolatedException|TestAbortedException)\s*\(", code):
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


def strings(code):
    """The string literals and text blocks of Java code, as written: a quote in a character literal starts none."""
    at = 0
    while at < len(code):
        end = literal_end(code, at) if code[at] in "\"'" else at + 1
        if code[at] == '"':
            yield code[at:end]
        at = end


def unescaped(literal):
    """A Java literal as the program sees it, its unicode escapes replaced before: an octal escape is its character,
    a backslash that ends a line of a text block joins the next line, another escape is a space or the character."""
    def character(found):
        if found[1][0] in "01234567":
            return chr(int(found[1], 8))
        return "" if found[1][0] == "\n" else " " if found[1] in "ntrbfs" else found[1]
    return re.sub(r"\\([0-3][0-7]{2}|[0-7]{1,2}|\n[ \t]*|[\s\S])", character, literal)


def is_gate(arguments):
    """An assumption that calls Display.getCurrent() or Display.getDefault(), or any literal of which, as the program
    sees it, names DISPLAY or WAYLAND_DISPLAY or speaks of a display in any words, in any call and wherever the message
    is built (a display name is something else). A message that speaks of a display for another reason is taken for a
    gate too: a missed gate would let UI tests skip unseen, a wrong one only asks for other words."""
    return (re.search(r"\bDisplay\s*\.\s*(?:getCurrent|getDefault)\b", arguments) is not None
            or any(re.search(r"\b(?:WAYLAND_)?displays?\b(?!\s+names?\b)", unescaped(literal), re.IGNORECASE)
                   for literal in strings(arguments)))


def loose_job_lines(workflow):
    """The lines under `jobs:`, the last key of the workflow, that are not the bare name of a job or, among its keys, a
    plain lower-case key other than `continue-on-error`. The first line sets the indent of the job names, the next one
    the indent of the keys, the same in every job, and a deeper line belongs to a key. Read so, no indent and no
    spelling of the key (quoted, escaped, `? key`, anchored, merged in, a job in braces or as an alias) lets a job pass
    a failed step unseen."""
    loose, jobs, keys, named = [], None, None, False
    under, = workflow.split("\njobs:\n")[1:]
    for line in under.splitlines():
        text, depth = line.strip(), len(line) - len(line.lstrip(" "))
        if not text or text.startswith("#"):
            continue
        jobs = depth if jobs is None else jobs
        keys = depth if keys is None and depth > jobs else keys
        if keys is not None and depth > keys and not named:
            continue
        plain = {jobs: r"[\w-]+:(?:\s+#.*)?", keys: r"(?!continue-on-error:)[a-z-]+:(?:\s.*)?"}.get(depth)
        named = depth == jobs
        if not plain or not re.fullmatch(plain, text):
            loose.append(line)
    return loose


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
        for source in ('assumeTrue(System.getenv("WAYLAND_\\u0044ISPLAY") != null);', 'assumeTrue(System.getenv("WAYLAND_\\104ISPLAY") != null);',
                       'assumeTrue(System.getenv(\\u0022WAYLAND_DISPLAY\\u0022) != null);',
                       'assumeTrue(System.getenv("""\n    WAYLAND_DISPLAY""") != null);', 'assum\\u0065True("No display", ok);',
                       '// a note \\u000a assumeTrue("No display", ok);', '// a note \\u000d assumeTrue("No display", ok);',
                       '/* a note \\u002a/ assumeTrue("No display", ok);', 'assumeTrue("""\n    A \\""" and no display""", ok);',
                       'assumeTrue(Display.get\\u0043urrent() != null);', 'assumeTrue("No \\144isplay", ok);',
                       'assumeTrue("""\n    No dis\\\n    play""", ok);', 'assumeTrue(quote == \'"\' ? "No display" : "", ok);',
                       'throw new org.junit . AssumptionViolatedException("No display");',
                       'throw new org.junit./* a note */AssumptionViolatedException("No display");',
                       'throw new org\n    .junit\n    .AssumptionViolatedException("No display");',
                       'throw new org.junit.@Deprecated AssumptionViolatedException("No display");',
                       'throw new AssumptionViolated\\u0045xception("No display");'):
            with self.subTest(source=source):
                self.assertEqual(1, len([call for call in assumptions(source) if is_gate(call)]))
        self.assertFalse(is_gate(next(assumptions('assumeTrue("No \\\\u0064isplay", ok);'))), "an escaped backslash starts no unicode escape")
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
                self.assertEqual([], loose_job_lines(workflow), "no job lets a failed step pass")
                self.assertLess(workflow.index(display), workflow.index(full[0]))
                self.assertLess(workflow.index(full[0]), workflow.index(checked))

    def test_no_spelling_of_the_key_lets_a_job_pass_a_failed_step(self):
        head = "name: W\njobs:\n"
        job = "  build:\n    runs-on: x\n%s\n    # a note\n    steps:\n      - run: a\n        continue-on-error: true\n"
        self.assertEqual([], loose_job_lines(head + job % "" + "  other:  # a note\n    steps: []\n"), "a step may have the key")
        for added in ("    continue-on-error: true\n", '    "continue-on-error": true\n', "    'continue-on-error': true\n",
                      '    "continue-on-\\x65rror": true\n', "    ? continue-on-error\n    : true\n", "    &key continue-on-error: true\n",
                      "    !!str continue-on-error: true\n", "    Continue-On-Error: true\n"):
            with self.subTest(added=added):
                self.assertEqual(added.splitlines(), loose_job_lines(head + job % added))
        deeper, braces = "      continue-on-error: true", "  build: {runs-on: x, continue-on-error: true, steps: [{run: a}]}"
        for name, jobs, loose in (
                ("keys at another indent", "  build:\n      runs-on: x\n%s\n      steps:\n        - run: a\n" % deeper, [deeper]),
                ("a second job with deeper keys", job % "" + "  other:\n%s\n      steps: []\n" % deeper, [deeper]),
                ("a job in braces", braces + "\n", [braces]),
                ("a job name inside a quoted value", '  build:\n      name: "a\n  fake:\n    b: c"\n%s\n      steps: []\n' % deeper,
                 ['    b: c"', deeper])):
            with self.subTest(name):
                self.assertEqual(loose, loose_job_lines(head + jobs))
        with self.assertRaises(ValueError):
            loose_job_lines('name: W\n"jobs":\n' + job % '    "continue-on-error": true\n')

    def test_a_step_is_read_up_to_the_next_step(self):
        first = "      - name: A\n        run: a\n"
        for added in ("\n        if: false\n", "      # note\n        continue-on-error: true\n", "# note\n\n        if: false\n"):
            with self.subTest(added=added):
                self.assertEqual(first + added.rstrip("\n") + "\n", step(first + added + "\n      # next\n      - name: B\n", first))
        self.assertEqual(first, step(first + "\n      # before B\n      - name: B\n        run: b\n", first))
        self.assertEqual(first, step(first + "\n  other-job:\n", first))


if __name__ == "__main__":
    unittest.main()
