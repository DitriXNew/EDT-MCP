"""Replay tool answers through the live suite's assertions without starting EDT."""

import importlib.util
import os
from pathlib import Path
import sys
import unittest
from unittest import mock

E2E_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(E2E_DIR))
import harness as H


def load_probe(tool):
    spec = importlib.util.spec_from_file_location(tool, E2E_DIR / "tools" / f"test_{tool}.py")
    module = importlib.util.module_from_spec(spec)
    with mock.patch.object(H, "REGISTRY", []):
        spec.loader.exec_module(module)
    return module


def refusal(error, *, text=None, **extra):
    return H.Result({"result": {"isError": True, "content": [{"type": "text", "text": text or error}],
                                "structuredContent": dict(success=False, error=error, **extra)}})


class UnknownProjectRefusalTest(unittest.TestCase):
    def run_probe(self, tool, *, suffix="", **extra):
        module = load_probe(tool)

        def refuse(name, args):
            self.assertEqual(tool, name)
            error = f"Project not found: {args['projectName']}. Use list_projects to see available projects."
            text = error + f' For full parameters and examples, call get_tool_guide("{name}").' + suffix
            return refusal(error, text=text, **extra)

        with mock.patch.object(module, "call", side_effect=refuse) as call, mock.patch.object(module, "assert_no_diff"):
            module.test_unknown_project_is_refused()
        call.assert_called_once()

    def test_guide_pointer_can_name_the_refused_tool(self):
        for tool in ("list_configurations", "list_breakpoints", "get_platform_documentation"):
            with self.subTest(tool=tool):
                self.run_probe(tool)

    def test_an_empty_result_array_is_still_a_result(self):
        for key in ("configurations", "breakpoints"):
            with self.subTest(key=key):
                with self.assertRaises(H.E2EAssertion) as caught:
                    self.run_probe("list_" + key, **{key: []})
                self.assertIn(key, str(caught.exception))

    def test_a_result_in_the_text_channel_also_fails(self):
        for tool, output in (("list_configurations", "| Name | Type |"), ("list_breakpoints", "## Breakpoints"),
                             ("list_breakpoints", "OK - breakpoints: 0 - keys: success, breakpoints, count"),
                             ("get_platform_documentation", "# Array / Массив")):
            with self.subTest(tool=tool, output=output):
                with self.assertRaises(H.E2EAssertion) as caught:
                    self.run_probe(tool, suffix="\n" + output)
                self.assertIn(output, str(caught.exception))

    def check(self, structured=None, *, text=None, is_error=True):
        """The helper on one answer; structured=None sends no structuredContent."""
        error = "Project not found: Missing. Use list_projects to see available projects."
        text = error + ' For full parameters and examples, call get_tool_guide("t").' if text is None else text
        body = {"isError": is_error, "content": [{"type": "text", "text": text}]}
        if structured is not None:
            body["structuredContent"] = structured(error)
        H.assert_unknown_project_refusal(H.Result({"result": body}), "Missing", "rows", "count")

    def test_a_well_formed_refusal_passes(self):
        self.check(lambda error: {"success": False, "error": error})

    def test_a_missing_envelope_fails(self):
        with self.assertRaises(H.E2EAssertion):
            self.check()

    def test_a_malformed_envelope_fails(self):
        for name, structured in (
                ("null", lambda error: None),
                ("not an object", lambda error: [error]),
                ("no error", lambda error: {"success": False}),
                ("null error", lambda error: {"success": False, "error": None}),
                ("another error", lambda error: {"success": False, "error": "Project is closed: Missing"}),
                ("a longer error", lambda error: {"success": False, "error": error + " Retry."}),
                ("the text channel's error", lambda error: {
                    "success": False, "error": error + ' For full parameters and examples, call get_tool_guide("t").'}),
                ("no success", lambda error: {"error": error}),
                ("success true", lambda error: {"success": True, "error": error}),
                ("success 0", lambda error: {"success": 0, "error": error}),
                ("a result key", lambda error: {"success": False, "error": error, "rows": []})):
            with self.subTest(name), self.assertRaises(H.E2EAssertion):
                self.check(structured)

    def test_an_unflagged_refusal_or_a_text_without_the_reason_fails(self):
        for answer in ({"is_error": False}, {"text": "Error"}):
            with self.subTest(answer), self.assertRaises(H.E2EAssertion):
                self.check(lambda error: {"success": False, "error": error}, **answer)


class ToolAnswerTest(unittest.TestCase):
    def test_dirty_calc_requires_the_target_editor_to_be_dirty(self):
        def answer(module):
            text = ("> **Unsaved editor changes:** An open editor has unsaved changes in "
                    f"/{H.PROJECT}/src/CommonModules/{module}/Module.bsl; this answer shows the saved file. "
                    "Save the editor to read its text.")
            return H.Result({"result": {"content": [{"type": "text", "text": text}]}})

        with mock.patch.dict(os.environ, EDT_MCP_DIRTY_CALC="1"), mock.patch.object(H, "call") as call:
            call.return_value = answer("OK")
            with self.assertRaisesRegex(AssertionError, "CommonModules/OK"):
                H.dirty_calc_address()
            call.return_value = answer("Calc")
            self.assertEqual({"projectName": H.PROJECT, "fqn": "CommonModule.Calc"}, H.dirty_calc_address())

    def test_past_end_distinguishes_prose_from_a_breakpoint_action(self):
        module = load_probe("set_breakpoint")
        error = ("lineNumber 999 is past the end of CommonModule.Calc Module (totalLines: 7). "
                 "Choose an executable line with read_module_source. No breakpoint changed.")
        text = error + " No breakpoint was created."
        with mock.patch.object(module, "_calc_breakpoint_lines", return_value=[]), \
                mock.patch.object(module, "assert_no_diff"), mock.patch.object(module, "call") as call:
            call.return_value = refusal(text)
            module.test_past_end_never_registers_a_breakpoint()
            call.return_value = refusal(error, action="created")
            with self.assertRaisesRegex(AssertionError, "action"):
                module.test_past_end_never_registers_a_breakpoint()

    def test_the_module_name_cannot_be_mistaken_for_a_quick_fix_verdict(self):
        module = load_probe("apply_quick_fix")
        prefix = "Cannot verify the effect of quick-fix 'example' at CommonModule.unchanged Module:2. "
        suffix = " Other files or metadata may have changed. Review get_project_errors before retrying."
        error = (prefix + "No saved edit was observed in this module. "
                 "Check read_module_source, open editors and the project diff." + suffix)
        fields = dict(checkId="example", fqn="CommonModule.unchanged", moduleType="Module", line=2,
                      mutationOutcomeUnknown=True)
        self.assertTrue(module._unverified(refusal(error, **fields)))
        wrong = prefix + "The module is unchanged." + suffix
        with self.assertRaisesRegex(AssertionError, "The module is unchanged"):
            module._unverified(refusal(wrong, **fields))


if __name__ == "__main__":
    unittest.main()
