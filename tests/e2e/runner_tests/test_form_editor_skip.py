"""A form render refused for want of the editor skips only the tests that opted in (#1668)."""

import os
import re
import shutil
import subprocess
import tempfile
import textwrap
import sys
import unittest
from pathlib import Path
from unittest import mock

_REFUSED = {"result": {"isError": True, "content": [{"type": "text", "text": "WYSIWYG page is not available"}]}}


class FormEditorSkipTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with mock.patch.object(sys, "path", [str(Path(__file__).resolve().parents[1]),
                                             str(Path(__file__).resolve().parents[1] / "tools")] + sys.path):
            import harness
            import test_get_form_layout_snapshot
            import test_get_form_screenshot
            cls.harness = harness
            cls.snapshot = test_get_form_layout_snapshot
            cls.screenshot = test_get_form_screenshot

    def setUp(self):
        for patch in (mock.patch.object(self.harness, "FORM_EDITOR_LIBS_MISSING", "libwebkit2gtk-4.0.so.37"),
                      mock.patch.object(self.harness, "_post", return_value=_REFUSED),
                      mock.patch.object(self.harness, "_status_porcelain", return_value="")):
            patch.start()
            self.addCleanup(patch.stop)

    def render(self):
        return self.harness.call("get_form_screenshot", {"projectName": "P", "fqn": "CommonForm.Form"})

    def test_an_opted_in_test_skips_with_the_reason(self):
        with self.assertRaisesRegex(self.harness.E2ESkip, "libwebkit2gtk-4.0.so.37"):
            self.harness.needs_form_editor(self.render)()

    def test_a_test_that_did_not_opt_in_sees_the_refusal(self):
        self.assertTrue(self.render().is_error)
        self.harness.needs_form_editor(lambda: None)()
        self.assertTrue(self.render().is_error, "the opt-in must end with the test that set it")

    def test_both_refusal_texts_skip(self):
        viewer = {"result": {"isError": True, "content": [{"type": "text", "text": "WYSIWYG viewer is not available"}]}}
        with mock.patch.object(self.harness, "_post", return_value=viewer), \
                self.assertRaises(self.harness.E2ESkip):
            self.harness.needs_form_editor(self.render)()

    def test_only_a_refused_form_render_skips(self):
        refused = self.render()
        succeeded = self.harness.Result({"result": {"isError": False, "content": [
            {"type": "text", "text": "WYSIWYG page is not available"}]}})
        self.harness.skip_without_form_editor("get_form_screenshot", succeeded)
        for tool in ("get_form_layout", "open_editor"):
            self.harness.skip_without_form_editor(tool, refused)
        with self.assertRaises(self.harness.E2ESkip):
            self.harness.skip_without_form_editor("get_form_layout_snapshot", refused)

    def test_another_render_error_still_fails_a_marked_test(self):
        other = {"result": {"isError": True, "content": [
            {"type": "text", "text": "WYSIWYG representation is not available for this form"}]}}
        with mock.patch.object(self.harness, "_post", return_value=other):
            with self.assertRaises(self.harness.E2EAssertion):
                self.snapshot.test_snapshot_common_form_returns_render_dependent_yaml()

    def test_a_refusal_that_must_come_before_the_editor_still_fails(self):
        with mock.patch.object(self.harness, "assert_no_diff"):
            with self.assertRaises(self.harness.E2EAssertion):
                self.snapshot.test_invalid_mode_enum_errors_actionably()

    def flags_test(self, changed):
        flags = [{"nativeFormLayoutRender": {"atStartup": "on", "requested": "true"}},
                 {"nativeFormLayoutRender": {"atStartup": "on", "requested": "false" if changed else "true"}}]

        def answer(method, params):
            if params.get("name") == "get_server_status":
                return {"result": {"isError": False, "structuredContent": {"formRenderFlags": flags.pop(0)},
                                   "content": [{"type": "text", "text": "status"}]}}
            return _REFUSED
        with mock.patch.object(self.harness, "_post", side_effect=answer), \
                mock.patch.object(self.harness, "_validate_tool_output"):
            self.screenshot.test_screenshot_preserves_startup_modes_and_requested_properties()

    def test_a_capture_that_changes_render_flags_fails_even_without_the_editor(self):
        with self.assertRaises(AssertionError):
            self.flags_test(changed=True)

    def test_unchanged_render_flags_then_skip_for_the_missing_editor(self):
        with self.assertRaises(self.harness.E2ESkip):
            self.flags_test(changed=False)

    def test_a_capture_that_left_a_change_fails_before_the_explicit_skip(self):
        with mock.patch.object(self.harness, "_status_porcelain", return_value=" M src/CommonForms/Form/Form.form"):
            with self.assertRaises(self.harness.E2EAssertion):
                self.flags_test(changed=False)

    def test_a_refused_render_that_left_a_change_on_disk_fails_instead_of_skipping(self):
        marked = self.snapshot.test_snapshot_common_form_returns_render_dependent_yaml
        with mock.patch.object(self.harness, "_status_porcelain", return_value=" M src/CommonForms/Form/Form.form"):
            with self.assertRaises(self.harness.E2EAssertion):
                marked()
        with self.assertRaises(self.harness.E2ESkip):
            marked()

    def test_only_the_edt_line_whose_editor_needs_the_library_arms_the_skip(self):
        workflow = (Path(__file__).resolve().parents[3] / ".github" / "workflows" / "e2e-tests.yml").read_text(
            encoding="utf-8")
        step = workflow[workflow.index('- name: "EDT setup 1/8'):workflow.index('- name: "EDT setup 2/8')]
        self.assertIn("EDT_LINE: ${{ inputs.edt }}", step)
        self.assertEqual(1, workflow.count("EDT_MCP_FORM_EDITOR_LIBS_MISSING"), "the flag is set nowhere else")
        gate = re.search(r'^( {10})if \[ "\$EDT_LINE" = .*?^\1fi$', step, re.S | re.M)
        self.assertIsNotNone(gate, "the library probe is gated on the EDT line")
        probe = textwrap.dedent(gate.group(0))
        bash = shutil.which("bash")
        if bash is None:
            self.skipTest("bash is needed to run the library probe")
        library = "\tlibwebkit2gtk-4.0.so.37 (libc6,x86-64) => /usr/lib/x86_64-linux-gnu/libwebkit2gtk-4.0.so.37\n"
        # Far more than a pipe buffer after the library: a probe that stops reading early breaks the writer.
        others = "".join("\tlibfiller%05d.so.1 (libc6,x86-64) => /usr/lib/libfiller%05d.so.1\n" % (n, n)
                         for n in range(20000))
        flag = "EDT_MCP_FORM_EDITOR_LIBS_MISSING=libwebkit2gtk-4.0.so.37\n"
        cases = [("2026.2", others, 0, flag), ("2026.2", library + others, 0, ""),
                 ("2027.1", others, 0, ""), ("2027.1", library + others, 0, ""), ("", others, 0, ""),
                 ("2026.2", None, 1, "")]
        for line, cache, status, expected in cases:
            with self.subTest(edt=line, cache=None if cache is None else cache.startswith(library)), \
                    tempfile.TemporaryDirectory() as tmp:
                folder = Path(tmp)
                fake = folder / "ldconfig"
                if cache is None:
                    # ldconfig itself fails: the step must fail rather than guess either way.
                    fake.write_text("#!/bin/sh\nexit 1\n", encoding="utf-8", newline="\n")
                else:
                    (folder / "cache.txt").write_text(cache, encoding="utf-8", newline="\n")
                    fake.write_text('#!/bin/sh\ncat "$(dirname "$0")/cache.txt"\n', encoding="utf-8", newline="\n")
                fake.chmod(0o755)
                env_file = folder / "github_env"
                env_file.write_text("", encoding="utf-8")
                # The install fails, as without network: only the linker cache decides.
                scripts = folder / ".github" / "scripts"
                scripts.mkdir(parents=True)
                (scripts / "install-webkit-4.0.sh").write_text("echo tried\nexit 1\n", encoding="utf-8", newline="\n")
                env = dict(os.environ, EDT_LINE=line, GITHUB_ENV=str(env_file), GITHUB_WORKSPACE=str(folder),
                           PATH=str(folder) + os.pathsep + os.environ.get("PATH", ""))
                run = subprocess.run([bash, "-eo", "pipefail", "-c", probe], env=env, capture_output=True, text=True)
                self.assertEqual(status, min(run.returncode, 1), run.stderr)
                self.assertEqual(expected, env_file.read_text(encoding="utf-8"))
                self.assertEqual(line == "2026.2", "tried" in run.stdout, "only the line that needs it installs it")

    def test_without_the_ci_flag_nothing_is_skipped(self):
        with mock.patch.object(self.harness, "FORM_EDITOR_LIBS_MISSING", ""):
            self.assertTrue(self.harness.needs_form_editor(self.render)().is_error)


if __name__ == "__main__":
    unittest.main()
