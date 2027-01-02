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

ACTION = """name: Set up a virtual display
description: Install Xvfb and GTK, so that the unit tests that open SWT widgets run instead of skipping themselves.
runs:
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
DISPLAY = "      - name: Set up a virtual display for the UI tests\n        uses: ./.github/actions/setup-display\n"
CHECKED = "      - name: Check that the UI tests ran\n        run: python3 .github/scripts/check_ui_tests_ran.py mcp/tests\n"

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


# What Java takes for white space inside a line of a text block: Character.isWhitespace.
BLANKS = " \t\x0b\f\x1c\x1d\x1e\x1f\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2008\u2009\u200a\u2028\u2029\u205f\u3000"


def text_block(literal):
    """A text block as the string literal Java makes of it before it reads an escape: without the line that opens it,
    the indent shared by its lines that are not blank and the line that closes it, and the blanks that end a line. A
    quote of its own is escaped."""
    lines = literal[3:-3].split("\n")[1:]
    counted = [line for line in lines[:-1] if line.strip(BLANKS)] + lines[-1:]
    shared = min((len(line) - len(line.lstrip(BLANKS)) for line in counted), default=0)
    text = "\n".join(line[shared:].rstrip(BLANKS) for line in lines)
    return '"%s"' % re.sub(r'(\\[\s\S])|"', lambda found: found[1] or '\\"', text)


def joined(first, second):
    """Two string literals joined by + as one literal, as Java builds the message: a digit that starts the second is
    written as an escape, so that it is not read into an octal escape that ends the first."""
    return first[:-1] + re.sub(r"^[0-7]", lambda digit: "\\06" + digit[0], second[1:])


def unicode_unescaped(code):
    """Java source with its unicode escapes replaced, as the compiler replaces them before it reads anything else: a
    letter of a name, a quote, a parenthesis or the end of a comment or of a line may be written as one. A backslash
    that follows an odd number of backslashes starts none."""
    return re.sub(r"(?<!\\)((?:\\\\)*)\\u+([0-9a-fA-F]{4})", lambda found: found[1] + chr(int(found[2], 16)).replace("\r", "\n"), code)


def assumptions(code, named=False):
    """The arguments of every assume...(...) call and of every assumption exception made by hand, whatever stands
    before its class name: string literals as written, a text block as the string Java makes of it, those joined by +
    as one, the Java around them with its whitespace collapsed. With `named`, the name of the call comes before them."""
    code = without_comments(unicode_unescaped(code))
    for call in re.finditer(r"\bassume\w*\s*\(|\b(?:AssumptionViolatedException|TestAbortedException)\s*\(", code):
        at, depth, parts, plain = call.end(), 1, [], ""
        while at < len(code):
            if code[at] in "\"'":
                end = literal_end(code, at)
                literal = text_block(code[at:end]) if code.startswith('"""', at) else code[at:end]
                if parts and plain.strip() == "+" and parts[-1][0] == code[at] == '"':
                    parts[-1] = joined(parts[-1], literal)
                else:
                    parts += [re.sub(r"\s+", " ", plain), literal]
                at, plain = end, ""
                continue
            depth += {"(": 1, ")": -1}.get(code[at], 0)
            if not depth:
                break
            plain += code[at]
            at += 1
        arguments = "".join(parts + [re.sub(r"\s+", " ", plain)]).strip()
        yield (re.match(r"\w+", call[0])[0], arguments) if named else arguments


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
    a backslash that ends a line of a text block joins the next line as it stands, another escape is a space or the
    character."""
    def character(found):
        if found[1][0] in "01234567":
            return chr(int(found[1], 8))
        return "" if found[1] == "\n" else " " if found[1] in "ntrbfs" else found[1]
    return re.sub(r"\\([0-3][0-7]{2}|[0-7]{1,2}|[\s\S])", character, literal)


def is_gate(arguments):
    """An assumption that calls Display.getCurrent() or Display.getDefault(), or any literal of which, as the program
    sees it, names DISPLAY or WAYLAND_DISPLAY or speaks of a display in any words, in any call and wherever the message
    is built (a display name is something else). A message that speaks of a display for another reason is taken for a
    gate too: a missed gate would let UI tests skip unseen, a wrong one only asks for other words."""
    return (re.search(r"\bDisplay\s*\.\s*(?:getCurrent|getDefault)\b", arguments) is not None
            or any(re.search(r"\b(?:WAYLAND_)?displays?\b(?!\s+names?\b)", unescaped(literal), re.IGNORECASE)
                   for literal in strings(arguments)))


# The JUnit 4 calls and the exceptions whose first argument is the message of the skip.
WITH_MESSAGE = ("assumeTrue", "assumeFalse", "assumeThat", "assumeNoException", "AssumptionViolatedException", "TestAbortedException")


def carries(name, arguments, reason):
    """Whether the skip of such a call is sure to carry `reason`: the call is one of those above, and its first argument
    is string literals and text blocks joined by + and nothing else, with the reason in it as written. What a method
    called on a literal, a name joined to it, a format, a cast or a choice makes of the message is not read here, and
    a reason written with an escape is not the reason as written."""
    end = literal_end(arguments, 0) if arguments[:1] == '"' else 0
    return name in WITH_MESSAGE and reason in arguments[:end] and re.match(r"\s*(?:,|$)", arguments[end:]) is not None


def under_jobs(workflow):
    """The lines under `jobs:`, which stands once and bare at the start of a line; a comment may follow it."""
    parts = re.split(r"(?m)^jobs:(?:[ \t]+#.*)?\n", workflow)
    if len(parts) != 2:
        raise ValueError("`jobs:` must stand once, unquoted, on a line of its own: found %d" % (len(parts) - 1))
    return parts[1]


def job_steps(workflow):
    """The steps of each job, as this repository indents them: the lines under the bare `steps:` key of a job, up to its
    next key or the next job. What stands anywhere else (in a block scalar of another key, in a value before `jobs:`)
    is no step of a job, whatever it looks like."""
    return re.findall(r"(?m)^    steps:(?:[ \t]+#.*)?\n((?:(?: {5,}.*| *(?:#.*)?)\n)*)", under_jobs(workflow))


def loose_job_lines(workflow):
    """The lines under `jobs:`, the last key of the workflow, that are not the bare name of a job or, among its keys, a
    plain lower-case key other than `continue-on-error`. The first line sets the indent of the job names, the next one
    the indent of the keys, the same in every job, and a deeper line belongs to a key. Read so, no indent and no
    spelling of the key (quoted, escaped, `? key`, anchored, merged in, a job in braces or as an alias) lets a job pass
    a failed step unseen."""
    loose, jobs, keys, named = [], None, None, False
    for line in under_jobs(workflow).splitlines():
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


def workflow_text(name):
    return (ROOT / ".github/workflows" / name).read_text(encoding="utf-8").replace("\r\n", "\n")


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
        gates = [(source.name, name, call) for source in (ROOT / "mcp/tests").rglob("*.java")
                 for name, call in assumptions(source.read_text(encoding="utf-8"), named=True) if is_gate(call)]
        self.assertTrue(gates)
        self.assertEqual([], [gate for gate in gates if not carries(gate[1], gate[2], check.NO_DISPLAY)])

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
                       'throw new org.junit.@NonNull AssumptionViolatedException("No display");',
                       'throw new AssumptionViolated\\u0045xception("No display");',
                       'assumeTrue("No dis" + """\n    play""", ok);', 'assumeTrue("""\n    No dis""" + "play", ok);',
                       'assumeTrue("""\n    No dis""" + """\n    play""", ok);', 'assumeTrue("No " + "dis" + """\n    play""", ok);',
                       'assumeTrue("""\n    No dis""" + "pl" + "ay", ok);', 'assumeTrue("No " + """\n    dis""" + "play", ok);',
                       'assumeTrue("""\n    a""" + "b", """\n    No display""");',
                       'assumeTrue("""\n    Needs a dis   """ + "play", ok);', 'assumeTrue("Needs" + """\n      display\n    """, ok);',
                       'assumeTrue("""\n    No\\\n     display""", ok);', 'assumeTrue("a" + """\n    b " """, "No display");',
                       'assumeTrue("No display\\1" + "01", ok);', 'assumeTrue("""\n    Needs a dis\u2003""" + "play", ok);'):
            with self.subTest(source=source):
                self.assertEqual(1, len([call for call in assumptions(source) if is_gate(call)]))
        self.assertFalse(is_gate(next(assumptions('assumeTrue("No \\\\u0064isplay", ok);'))), "an escaped backslash starts no unicode escape")
        self.assertEqual([], list(assumptions("assertThrows(org.junit.AssumptionViolatedException.class, this::run);")))
        self.assertFalse(is_gate(next(assumptions('assumeTrue("""\n    No data""" + "base", tree.display() != null);'))),
                         "the code after a joined text block is not a message")
        self.assertFalse(is_gate(next(assumptions('assumeTrue("""\n    No data""" + "ba" + "se", tree.display() != null);'))),
                         "nor after a text block joined to two strings")
        self.assertFalse(is_gate(next(assumptions('assumeTrue("""\n    Nothing is display   """ + "ed", ok);'))),
                         "the blanks that end a line of a text block are not in the message")
        self.assertFalse(is_gate(next(assumptions('assumeTrue("""\n    No dis\\\n      play""", ok);'))),
                         "the indent a line has beyond the shared one is, also after a backslash")
        self.assertFalse(is_gate(next(assumptions('assumeTrue("No" + """\n    display\n\n    here""", ok);'))),
                         "a blank line of a text block takes no part in the shared indent")
        self.assertFalse(is_gate(next(assumptions('assumeTrue("No dis" + \'p\' + "lay", ok);'))), "a character literal is not joined")
        self.assertFalse(is_gate('"The display name is localized in English only", Locale.getDefault() != null'))
        self.assertFalse(is_gate('"Needs a tree", tree.display() != null'), "a name in the code is not a message")

    def test_a_reason_is_compared_as_written(self):
        changed = 'assumeTrue("%s", System.getenv("DISPLAY") != null);' % check.NO_DISPLAY.replace(" display", "  display")
        gates = [call for call in assumptions(changed) if is_gate(call)]
        self.assertEqual(1, len(gates), gates)
        self.assertNotIn('"%s"' % check.NO_DISPLAY, gates[0])

    def test_the_reason_is_the_message_only_as_literals_joined_by_plus(self):
        """The check finds the reason anywhere in the message of the skip, so a longer message of literals carries it too."""
        reason, rest = '"%s"' % check.NO_DISPLAY, ', System.getenv("DISPLAY") != null'
        first, second = reason[:21] + '"', '"' + reason[21:]

        def carried(source):
            return [carries(name, call, check.NO_DISPLAY) for name, call in assumptions(source, named=True) if is_gate(call)]
        for message in (reason, first + " +\n    " + second, first + "\n    + // a note\n    " + second,
                        '"""\n    %s""" + %s' % (first[1:-1], second), '"""\n    %s\\\n    """' % reason[1:-1],
                        reason + ' + " (no X server)"', '"GeneralTabTest: " + ' + reason):
            with self.subTest(message=message):
                self.assertEqual([True], carried("assumeTrue(%s%s);" % (message, rest)))
        for message in (reason + '.replace("display", "screen")', reason + ".trim()", reason + " + suffix", "prefix + " + reason,
                        "String.format(%s)" % reason, 'String.format("%%s", %s)' % reason, 'headless ? %s : "No screen"' % reason,
                        "(String) " + reason, "(%s)" % reason, reason + " + 'x'", "new String(%s)" % reason,
                        reason.replace("display", "\\144isplay"), reason.replace(" display", "\\ndisplay")):
            with self.subTest(message=message):
                self.assertEqual([False], carried("assumeTrue(%s%s);" % (message, rest)))
        self.assertEqual([True], carried("throw new org.junit.AssumptionViolatedException(%s);" % reason))
        self.assertEqual([False], carried("assumeNotNull(%s, Display.getCurrent());" % reason), "a call that takes no message")
        for source in ("assumeTrue(Display.getCurrent() != null, %s);", 'assumeTrue("No display", %s.equals(why));'):
            self.assertEqual([False], carried(source % reason), "the message is the first argument")

    def assert_the_action_installs_xvfb(self, action):
        self.assertEqual(ACTION, action)

    def test_the_display_action_installs_xvfb_for_real(self):
        """The action, whole and as written: no condition, no `continue-on-error`, and nothing after the install
        that would hide its failure. Only `apt-get update` may fail, for a list of another vendor."""
        action = (ROOT / ".github/actions/setup-display/action.yml").read_text(encoding="utf-8").replace("\r\n", "\n")
        self.assert_the_action_installs_xvfb(action)
        weak = "runs: # what runs\n  using: composite\n  steps:\n    - shell: bash\n      run: sudo apt-get install -y xvfb || true\n"
        with self.assertRaises(AssertionError, msg="the right steps in a block scalar are not what runs"):
            self.assert_the_action_installs_xvfb(ACTION.replace("runs:\n", weak + "author: |\n runs:\n"))

    def assert_the_unit_tests_run_under_a_display(self, name, workflow):
        full = [line for line in workflow.splitlines()
                if "mvn-retry.sh" in line and "clean verify" in line and "coreOnly" not in line]
        self.assertEqual(1, len(full), full)
        jobs = [steps for steps in job_steps(workflow) if DISPLAY in steps]
        self.assertEqual(1, len(jobs), "one job sets up the display, in a step of its own")
        steps, maven = jobs[0], MAVEN[name]
        self.assertEqual(1, steps.count(maven))
        self.assertEqual(maven, step(steps, maven), "Maven runs as written under the display, failing the job")
        self.assertEqual(1, steps.count(DISPLAY))
        self.assertEqual(1, steps.count(CHECKED))
        self.assertEqual(DISPLAY, step(steps, DISPLAY), "the display is set up as written, with no condition and failing the job")
        self.assertEqual(CHECKED, step(steps, CHECKED), "the check runs as written, with no condition and failing the job")
        self.assertEqual([], loose_job_lines(workflow), "no job lets a failed step pass")
        self.assertLess(steps.index(DISPLAY), steps.index(full[0]))
        self.assertLess(steps.index(full[0]), steps.index(CHECKED))

    def test_build_and_coverage_run_the_unit_tests_under_a_display_and_check_it(self):
        for name in ("build.yml", "coverage.yml"):
            with self.subTest(workflow=name):
                self.assert_the_unit_tests_run_under_a_display(name, workflow_text(name))

    def test_a_step_written_outside_the_steps_of_the_job_is_not_one(self):
        for name in ("build.yml", "coverage.yml"):
            workflow, maven = workflow_text(name), MAVEN[name]
            moved = workflow.replace(DISPLAY, "").replace(maven, "").replace(CHECKED, "")
            for case, changed in (
                    ("the check in a block scalar of the job", workflow.replace(CHECKED, "") + "    name: |\n" + CHECKED),
                    ("the display in a block scalar of the job",
                     workflow.replace(DISPLAY, "").replace("\n    steps:\n", "\n    name: |\n" + DISPLAY + "    steps:\n")),
                    ("the three steps in a block scalar before the jobs",
                     moved.replace("\njobs:\n", "\nenv:\n  NOTE: |\n" + DISPLAY + maven + CHECKED + "jobs:\n"))):
                with self.subTest(workflow=name, case=case):
                    self.assertNotEqual(workflow, changed)
                    with self.assertRaises(AssertionError):
                        self.assert_the_unit_tests_run_under_a_display(name, changed)
            with self.subTest(workflow=name, case="a comment after `jobs:`"):
                self.assert_the_unit_tests_run_under_a_display(name, workflow.replace("\njobs:\n", "\njobs:  # a note\n"))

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
        self.assertEqual([deeper], loose_job_lines("name: W\njobs:  # a note\n" + job % "" + "  other:\n%s\n      steps: []\n" % deeper))
        for jobs in ('"jobs":\n', "jobs:\n  first:\n    steps: []\njobs:\n"):
            with self.subTest(jobs=jobs), self.assertRaisesRegex(ValueError, "`jobs:` must stand once"):
                loose_job_lines("name: W\n" + jobs + job % '    "continue-on-error": true\n')

    def test_a_step_is_read_up_to_the_next_step(self):
        first = "      - name: A\n        run: a\n"
        for added in ("\n        if: false\n", "      # note\n        continue-on-error: true\n", "# note\n\n        if: false\n"):
            with self.subTest(added=added):
                self.assertEqual(first + added.rstrip("\n") + "\n", step(first + added + "\n      # next\n      - name: B\n", first))
        self.assertEqual(first, step(first + "\n      # before B\n      - name: B\n        run: b\n", first))
        self.assertEqual(first, step(first + "\n  other-job:\n", first))


if __name__ == "__main__":
    unittest.main()
