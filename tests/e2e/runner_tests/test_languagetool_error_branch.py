"""Offline coverage of harness.assert_languagetool_error and assert_languagetool_success_allowed (issue #1112);
no live server is contacted.

The translation e2e tests accept an EDT with or without LanguageTool, so a wrong answer could pass by looking
like the other environment's right one. Each case pairs an answer of the action with what the
get_translation_project_info probe answers (LanguageTool installed, absent, or another answer) and with whether
the run is the LanguageTool workflow, which pins LanguageTool 1.11.
"""

import os
import sys
import unittest
from unittest import mock


E2E_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PROJECT = "TestConfiguration"
INFO = "---\ntool: get_translation_project_info\nproject: TestConfiguration\n---\n## Storages\n\n(none)\n"
INFO_SENTINEL = "LanguageTool IProjectInformationApi is not available. Install LanguageTool in EDT."
ACTIONS = {
    "Translate configuration": ("ISynchronizeProjectApi", 'Project "TestConfiguration" is not translatable.'),
    "Generate translation strings": ("IGenerateTranslationStringsApi",
                                     "None of specified languages found in the project: TestConfiguration"),
}
SENTINEL = "LanguageTool {api} is not available. Install LanguageTool in EDT."
NO_ENVELOPE = object()


def error_envelope(text):
    """The structuredContent of a tool error: ToolResult.error(...).toJson()."""
    return {"success": False, "error": text}


def result(harness, text, is_error=True, structured=NO_ENVELOPE):
    body = {"isError": is_error, "content": [{"type": "text", "text": text}]}
    if structured is not NO_ENVELOPE:
        body["structuredContent"] = structured
    return harness.Result({"result": body})


class LanguageToolErrorBranchTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        sys.path.insert(0, E2E_DIR)
        import harness
        cls.harness = harness

    def probe(self, kind):
        h = self.harness
        return {"installed": result(h, INFO, is_error=False), "absent": result(h, INFO_SENTINEL),
                "error": result(h, "Project not found or closed: " + PROJECT),
                "other": result(h, "some other document", is_error=False),
                "header only": result(h, "---\ntool: get_translation_project_info\n---\n", is_error=False),
                "no tag": result(h, "---\nproject: TestConfiguration\n---\n## Storages\n\n(none)\n", is_error=False),
                "error doc": result(h, INFO, is_error=True)}[kind]

    def check(self, answer, probe, expected, passes, envelope=error_envelope):
        """answer: a format string over {action}, {api}, {refusal} (the target refusal) and
        {other_refusal} (the other action's old CLI refusal). envelope: the answer's structuredContent built from its text,
        or None for an answer without one."""
        h = self.harness
        for action, (api, refusal) in ACTIONS.items():
            other_refusal = [r for a, (_, r) in ACTIONS.items() if a != action][0]
            text = answer.format(action=action, api=api, old=refusal, other_refusal=other_refusal,
                                 refusal="Cannot check targetLanguages [en] for project 'TestConfiguration' in "
                                         "LanguageTool. Check the project's translation settings and target languages "
                                         "in EDT and use a compatible LanguageTool version. Nothing was changed.")
            structured = NO_ENVELOPE if envelope is None else envelope(text)
            shown = "(absent)" if structured is NO_ENVELOPE else structured
            with self.subTest(action=action, answer=text, structured=shown, probe=probe, expected=expected), \
                    mock.patch.object(h, "call", return_value=self.probe(probe)), \
                    mock.patch.object(h, "LANGUAGETOOL_EXPECTED", expected):
                if passes:
                    h.assert_languagetool_error(result(h, text, structured=structured), action, api, PROJECT)
                else:
                    with self.assertRaises(h.E2EAssertion):
                        h.assert_languagetool_error(result(h, text, structured=structured), action, api, PROJECT)

    def check_success(self, probe, expected, passes):
        h = self.harness
        with self.subTest(probe=probe, expected=expected), \
                mock.patch.object(h, "call", return_value=self.probe(probe)), \
                mock.patch.object(h, "LANGUAGETOOL_EXPECTED", expected):
            if passes:
                h.assert_languagetool_success_allowed(PROJECT)
            else:
                with self.assertRaises(h.E2EAssertion):
                    h.assert_languagetool_success_allowed(PROJECT)

    def test_the_sentinel_of_the_actions_api_passes_without_languagetool(self):
        self.check(SENTINEL, "absent", expected=False, passes=True)

    def test_the_sentinel_fails_in_the_languagetool_workflow(self):
        self.check(SENTINEL, "absent", expected=True, passes=False)
        self.check(SENTINEL, "installed", expected=True, passes=False)

    def test_another_sentinel_or_a_wrapped_one_fails(self):
        for expected in (False, True):
            self.check(INFO_SENTINEL, "absent", expected, passes=False)
            self.check("{action} failed: " + SENTINEL, "absent", expected, passes=False)
            self.check(SENTINEL + " ", "absent", expected, passes=False)

    def test_without_languagetool_only_the_sentinel_passes(self):
        for probe in ("absent", "error", "other", "header only", "no tag", "error doc"):
            self.check("{action} failed: {refusal}", probe, expected=False, passes=False)
            self.check("{action} failed: {refusal}", probe, expected=True, passes=False)

    def test_the_probe_asks_about_the_requested_project(self):
        h = self.harness
        with mock.patch.object(h, "call", return_value=result(h, INFO, is_error=False)) as probe:
            h.assert_languagetool_error(result(h, 'Translate configuration failed: Project "TestConfiguration" '
                                                  'is not translatable.'),
                                        "Translate configuration", "ISynchronizeProjectApi", PROJECT)
        probe.assert_called_once_with("get_translation_project_info", {"projectName": PROJECT})

    def test_the_languagetool_workflow_takes_the_actions_refusal(self):
        self.check("{action} failed: {refusal}", "installed", expected=True, passes=True)
        missing = ("{action} failed: Project 'TestConfiguration' is not set up for translation in LanguageTool. "
                   "Check the project's translation settings and target languages in EDT. Nothing was changed.")
        self.check(missing, "installed", expected=True, passes=False)
        self.check(missing, "installed", expected=False, passes=False)
        self.check(missing, "installed", expected=False, passes=False,
                   envelope=lambda text: dict(error_envelope(text), mutationOutcomeUnknown=True))
        unknown = ("{action} failed: Unknown targetLanguages for TestConfiguration: en. "
                   "Use exact language codes configured in LanguageTool. Nothing was changed.")
        self.check(unknown, "installed", expected=True, passes=False)
        self.check(unknown, "installed", expected=False, passes=True)
        self.check("{action} failed: {refusal}", "installed", expected=False, passes=True)
        self.check("{action} failed: {refusal}", "installed", expected=False, passes=False,
                   envelope=lambda text: dict(error_envelope(text), mutationOutcomeUnknown=True))

    def test_the_languagetool_workflow_takes_nothing_else(self):
        for answer in ("{action} failed: {old}", "{action} failed: {other_refusal}",
                       "{action} failed: No projects to process found.",
                       "{action} failed: Failed for TestConfiguration",
                       "{refusal}",
                       "{action} failed:  {refusal}",
                       "{action} failed: {refusal}.",
                       "{action} failed: {refusal} ",
                       "{action} failed: {refusal}\n",
                       '{action} failed: project "TestConfiguration" is not translatable.',
                       "{action} failed: none of specified languages found in the project: TestConfiguration",
                       "{action} failed: {refusal}\n\tat a.B.c(B.java:1)",
                       '{action} failed: Project "SupportedConfiguration" is not translatable.',
                       "{action} failed: None of specified languages found in the project: Other"):
            self.check(answer, "installed", expected=True, passes=False)

    def test_the_languagetool_workflow_takes_the_refusal_only_in_an_unmarked_error_envelope(self):
        for envelope in (None, lambda text: None, lambda text: "not an object", lambda text: [text],
                         lambda text: {"error": text}, lambda text: {"success": True, "error": text},
                         lambda text: {"success": "false", "error": text},
                         lambda text: {"success": False, "error": text + "."},
                         lambda text: dict(error_envelope(text), mutationOutcomeUnknown=True),
                         lambda text: dict(error_envelope(text), mutationOutcomeUnknown=False),
                         lambda text: dict(error_envelope(text), mutationCommitted=True)):
            self.check("{action} failed: {refusal}", "installed", expected=True, passes=False, envelope=envelope)

    def test_another_languagetool_takes_a_relayed_reason_naming_the_project(self):
        for answer in ("{action} failed: {refusal}", "{action} failed: {other_refusal}",
                       "{action} failed: Failed for TestConfiguration"):
            self.check(answer, "installed", expected=False, passes=True)

    def test_another_languagetool_still_needs_the_prefix_the_project_and_a_clear_reason(self):
        for answer in ("{refusal}",
                       "LanguageTool lookup broke; {action} failed: {refusal}",
                       "{action} failed: Failed",
                       '{action} failed: Project "SupportedConfiguration" is not translatable.',
                       "{action} failed: java.lang.IllegalStateException: TestConfiguration\n\tat a.B.c(B.java:1)"):
            self.check(answer, "installed", expected=False, passes=False)

    def test_another_languagetool_reads_the_project_in_the_reason_only(self):
        h = self.harness
        with mock.patch.object(h, "call", return_value=self.probe("installed")), \
                mock.patch.object(h, "LANGUAGETOOL_EXPECTED", False), self.assertRaises(h.E2EAssertion):
            h.assert_languagetool_error(result(h, "Translate configuration failed: Failed for TestConfiguration"),
                                        "Translate configuration", "ISynchronizeProjectApi", "failed")

    def test_a_success_answer_passes_only_with_another_languagetool(self):
        self.check_success("installed", expected=False, passes=True)
        self.check_success("installed", expected=True, passes=False)
        for probe in ("absent", "error", "other", "header only", "no tag", "error doc"):
            self.check_success(probe, expected=False, passes=False)


if __name__ == "__main__":
    unittest.main()
