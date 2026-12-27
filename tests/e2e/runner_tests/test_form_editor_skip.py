"""A form render refused for want of the editor skips only the tests that opted in (#1668)."""

import re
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
        gate = re.search(r'if \[ "\$EDT_LINE" = "2026\.2" \]; then\n(.*?)\n {10}fi\n', step, re.S)
        self.assertIsNotNone(gate, "the library probe must run for 2026.2 only")
        self.assertIn("EDT_MCP_FORM_EDITOR_LIBS_MISSING", gate.group(1))
        self.assertEqual(1, workflow.count("EDT_MCP_FORM_EDITOR_LIBS_MISSING"), "the flag is set nowhere else")

    def test_without_the_ci_flag_nothing_is_skipped(self):
        with mock.patch.object(self.harness, "FORM_EDITOR_LIBS_MISSING", ""):
            self.assertTrue(self.harness.needs_form_editor(self.render)().is_error)


if __name__ == "__main__":
    unittest.main()
