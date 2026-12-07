"""Offline coverage of harness.assert_languagetool_error (issue #1112); no live server is contacted.

The translation e2e tests accept an EDT with or without LanguageTool, so a wrong answer could pass by looking
like the other environment's right one. Each case pairs an error answer of the action with what the
get_translation_project_info probe answers (LanguageTool installed, absent, or another error).
"""

import os
import sys
import unittest
from unittest import mock


E2E_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PROJECT = "TestConfiguration"
INFO = "---\ntool: get_translation_project_info\nproject: TestConfiguration\n---\n## Storages\n\n(none)\n"
INFO_SENTINEL = "LanguageTool IProjectInformationApi is not available. Install LanguageTool in EDT."


def result(harness, text, is_error=True):
    return harness.Result({"result": {"isError": is_error, "content": [{"type": "text", "text": text}]}})


class LanguageToolErrorBranchTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        sys.path.insert(0, E2E_DIR)
        import harness
        cls.harness = harness

    def run_case(self, action, api, answer, probe, expected=False, project=PROJECT):
        h = self.harness
        probe_result = {"installed": result(h, INFO, is_error=False), "absent": result(h, INFO_SENTINEL),
                        "error": result(h, "Project not found or closed: " + PROJECT),
                        "other": result(h, "some other document", is_error=False),
                        "header only": result(h, "---\ntool: get_translation_project_info\n---\n", is_error=False),
                        "no tag": result(h, "---\nproject: TestConfiguration\n---\n## Storages\n\n(none)\n", is_error=False),
                        "error doc": result(h, INFO, is_error=True)}[probe]
        with mock.patch.object(h, "call", return_value=probe_result), \
                mock.patch.object(h, "LANGUAGETOOL_EXPECTED", expected):
            h.assert_languagetool_error(result(h, answer), action, api, project)

    def accepts(self, answer, probe, expected=False, project=PROJECT):
        for action, api in (("Translate configuration", "ISynchronizeProjectApi"),
                            ("Generate translation strings", "IGenerateTranslationStringsApi")):
            with self.subTest(action=action):
                self.run_case(action, api, answer.format(action=action, api=api), probe, expected,
                              project.format(action=action, api=api))

    def sync_refusal(self, answer, probe, expected=False, project=PROJECT):
        """A refusal that in LanguageTool 1.11 only synchronization raises: right for translate_configuration,
        and for generate_translation_strings only outside the LanguageTool workflow, which pins 1.11."""
        for action, api in (("Translate configuration", "ISynchronizeProjectApi"),
                            ("Generate translation strings", "IGenerateTranslationStringsApi")):
            with self.subTest(action=action):
                args = (action, api, answer.format(action=action, api=api), probe, expected,
                        project.format(action=action, api=api))
                if expected and api == "IGenerateTranslationStringsApi":
                    with self.assertRaises(self.harness.E2EAssertion):
                        self.run_case(*args)
                else:
                    self.run_case(*args)

    def rejects(self, answer, probe, expected=False, project=PROJECT):
        for action, api in (("Translate configuration", "ISynchronizeProjectApi"),
                            ("Generate translation strings", "IGenerateTranslationStringsApi")):
            with self.subTest(action=action), self.assertRaises(self.harness.E2EAssertion):
                self.run_case(action, api, answer.format(action=action, api=api), probe, expected,
                              project.format(action=action, api=api))

    def test_the_sentinel_passes_without_languagetool(self):
        self.accepts("LanguageTool {api} is not available. Install LanguageTool in EDT.", "absent")

    def test_languagetool_refusals_pass_with_languagetool(self):
        self.sync_refusal('{action} failed: Project "TestConfiguration" is not translatable.', "installed")
        self.accepts("{action} failed: None of specified languages found in the project: TestConfiguration", "installed")
        self.accepts("{action} failed: No projects to process found.", "installed")

    def test_an_action_prefixed_error_fails_without_languagetool(self):
        # The regression the automated review of PR #1125 found: on an EDT without LanguageTool only the
        # sentinel is right.
        self.rejects("{action} failed: LanguageTool unavailable", "absent")

    def test_the_probe_fails_closed(self):
        self.rejects('{action} failed: Project "TestConfiguration" is not translatable.', "error")

    def test_a_refusal_naming_another_project_fails(self):
        self.rejects('{action} failed: Project "SupportedConfiguration" is not translatable.', "installed")
        self.rejects("{action} failed: None of specified languages found in the project: Other", "installed")

    def test_the_action_must_open_the_error(self):
        self.rejects('Project "TestConfiguration" is not translatable.', "installed")
        self.rejects("LanguageTool lookup broke; {action} failed: x", "installed")

    def test_a_wrapped_sentinel_fails(self):
        self.rejects("{action} failed: LanguageTool {api} is not available. Install LanguageTool in EDT.", "installed")

    def test_the_probe_must_answer_with_its_info_document(self):
        self.rejects('{action} failed: Project "TestConfiguration" is not translatable.', "other")
        self.rejects('{action} failed: Project "TestConfiguration" is not translatable.', "header only")
        self.rejects('{action} failed: Project "TestConfiguration" is not translatable.', "no tag")
        self.rejects('{action} failed: Project "TestConfiguration" is not translatable.', "error doc")

    def test_the_probe_asks_about_the_requested_project(self):
        h = self.harness
        with mock.patch.object(h, "call", return_value=result(h, INFO, is_error=False)) as probe:
            h.assert_languagetool_error(result(h, 'Translate configuration failed: Project "TestConfiguration" '
                                                  'is not translatable.'),
                                        "Translate configuration", "ISynchronizeProjectApi", PROJECT)
        probe.assert_called_once_with("get_translation_project_info", {"projectName": PROJECT})

    def test_a_bare_or_empty_reason_after_the_prefix_fails(self):
        # The automated review of PR #1125 (second round): the action label must not stand in for the reason.
        self.rejects("{action} failed: Error", "installed")
        self.rejects("{action} failed:    ", "installed")
        self.rejects("{action} failed: ", "installed")

    def test_a_placeholder_reason_fails(self):
        # The automated review of PR #1125 (third round): a reason that names neither the project nor
        # LanguageTool's one project-less refusal is not a refusal.
        self.rejects("{action} failed: Failed", "installed")
        self.rejects("{action} failed: Unknown error", "installed")
        self.rejects("{action} failed: Project should be translatable.", "installed")
        self.rejects("{action} failed: No projects to process found. Failed", "installed")

    def test_a_raw_stack_trace_after_the_prefix_fails(self):
        self.rejects("{action} failed: java.lang.IllegalStateException: x\n\tat a.B.c(B.java:1)", "installed")

    def test_a_bad_reason_fails_even_when_it_names_the_project(self):
        self.rejects("{action} failed: java.lang.IllegalStateException: TestConfiguration\n\tat a.B.c(B.java:1)",
                     "installed")
        self.rejects("{action} failed: LanguageTool {api} is not available for TestConfiguration. "
                     "Install LanguageTool in EDT.", "installed")

    def test_the_languagetool_workflow_takes_only_its_refusal_texts(self):
        self.accepts("{action} failed: None of specified languages found in the project: TestConfiguration",
                     "installed", expected=True)
        for reason in ('Project "TestConfiguration" is not translatable.', "No projects to process found."):
            self.sync_refusal("{action} failed: " + reason, "installed", expected=True)
        self.rejects("{action} failed: Failed for TestConfiguration", "installed", expected=True)
        self.rejects("{action} failed: TestConfiguration", "installed", expected=True)
        # Exactly the text: a refusal with a tail, a leading space or another case is not the refusal.
        self.rejects('{action} failed:  Project "TestConfiguration" is not translatable.', "installed",
                     expected=True)
        self.rejects('{action} failed: project "TestConfiguration" is not translatable.', "installed",
                     expected=True)
        self.rejects('{action} failed: Project "TestConfiguration" is not translatable. Failed', "installed",
                     expected=True)
        # Without the pinned version the looser rule holds: the reason names the project.
        self.accepts("{action} failed: Failed for TestConfiguration", "installed")

    def test_generate_takes_only_its_own_refusal_where_languagetool_is_expected(self):
        # The automated review of PR #1125 (eighth round): a synchronization refusal from the generate action means
        # it reached the wrong API.
        for reason in ('Project "TestConfiguration" is not translatable.', "No projects to process found."):
            with self.assertRaises(self.harness.E2EAssertion):
                self.run_case("Generate translation strings", "IGenerateTranslationStringsApi",
                              "Generate translation strings failed: " + reason, "installed", True)
            self.run_case("Generate translation strings", "IGenerateTranslationStringsApi",
                          "Generate translation strings failed: " + reason, "installed", False)

    def test_refusals_pass_where_languagetool_is_expected(self):
        self.sync_refusal('{action} failed: Project "TestConfiguration" is not translatable.', "installed", expected=True)

    def test_a_project_name_with_spaces_or_dots_is_read_whole(self):
        # The automated review of PR #1125 (fourth round): MCP_PROJECT may name such a project.
        for name in ("My Configuration", "My.Configuration", "My."):
            for expected in (False, True):
                self.accepts("{action} failed: None of specified languages found in the project: " + name,
                             "installed", expected=expected, project=name)
                self.sync_refusal('{action} failed: Project "%s" is not translatable.' % name, "installed",
                             expected=expected, project=name)
        self.rejects("{action} failed: None of specified languages found in the project: My Configuration",
                     "installed", project="My")
        self.rejects("{action} failed: None of specified languages found in the project: My", "installed",
                     project="My.")
        self.rejects('{action} failed: Project "My." is not translatable.', "installed", project="My")
        # A full stop after the name is part of it: this is the 1.11 refusal for 'My..' and for 'a.'.
        self.rejects("{action} failed: None of specified languages found in the project: My..", "installed",
                     project="My.")
        self.rejects("{action} failed: None of specified languages found in the project: a.", "installed",
                     project="a")
        # A name with regex characters, read whole in both forms.
        for expected in (False, True):
            self.accepts("{action} failed: None of specified languages found in the project: My (copy)",
                         "installed", expected=expected, project="My (copy)")
            self.sync_refusal('{action} failed: Project "My (copy)" is not translatable.', "installed",
                         expected=expected, project="My (copy)")
        self.accepts("{action} failed: Failed for My (copy)", "installed", project="My (copy)")
        # The name as a whole word, in its case.
        self.rejects("{action} failed: Failed for MyConfiguration", "installed", project="Configuration")
        self.rejects("{action} failed: Failed for TestConfiguration2", "installed")
        self.rejects("{action} failed: Failed for testconfiguration", "installed")
        # Every quoted name, whatever closes it.
        self.rejects('{action} failed: Project "TestConfiguration" is not translatable; see Project "Other".',
                     "installed")
        self.rejects('{action} failed: Project "TestConfiguration" is not translatable (see Project "Other")',
                     "installed")
        # In the 1.11 refusal the quoted name runs up to its known suffix, whatever it holds.
        for expected in (False, True):
            self.sync_refusal('{action} failed: Project "a".b" is not translatable.', "installed", expected=expected,
                         project='a".b')
        for expected in (False, True):
            self.rejects('{action} failed: Project "a".b" is not translatable.', "installed", expected=expected,
                         project="a")
        # One refusal runs up to its final suffix: this text is the refusal for 'a" is not translatable. Project "a'.
        self.rejects('{action} failed: Project "a" is not translatable. Project "a" is not translatable.',
                     "installed", project="a")
        # The automated review of PR #1125 (sixth round): a name holding the suffix and a space.
        for expected in (False, True):
            self.sync_refusal('{action} failed: Project "a" is not translatable. b" is not translatable.', "installed",
                         expected=expected, project='a" is not translatable. b')
            self.rejects('{action} failed: Project "a" is not translatable. b" is not translatable.', "installed",
                         expected=expected, project="a")
        # An exact refusal is not parsed: the name may hold a quoted 'Project "b"'.
        for expected in (False, True):
            self.accepts('{action} failed: None of specified languages found in the project: My Project "b"',
                         "installed", expected=expected, project='My Project "b"')
        # A 'project: ' name ends its line, and every one counts.
        self.accepts("{action} failed: Failed in the project: a\nSee the log.", "installed", project="a")
        self.rejects("{action} failed: Failed in the project: a\nand in the project: b", "installed", project="a")
        # The name may hold a line break.
        for expected in (False, True):
            self.sync_refusal('{action} failed: Project "a" is not translatable.\nb" is not translatable.', "installed",
                         expected=expected, project='a" is not translatable.\nb')
        self.rejects('{action} failed: Project "a" is not translatable.\nb" is not translatable.', "installed",
                     project="a")
        # A quoted name is closed by a quote before a non-word character, not by the last quote; a quote before a
        # letter does not close it.
        self.accepts('{action} failed: Cannot read Project "a" from "b".', "installed", project="a")
        self.rejects('{action} failed: Cannot read Project "a"b".', "installed", project="a")
        # The automated review of PR #1125 (seventh round): an exact refusal passes whatever the name looks like,
        # an API's not-available text or a stack frame included; elsewhere they still fail.
        for name in ("{api} is not available", "at a.B(C.java:1)"):
            for expected in (False, True):
                self.sync_refusal('{action} failed: Project "%s" is not translatable.' % name, "installed",
                                  expected=expected, project=name)
                self.accepts("{action} failed: None of specified languages found in the project: %s" % name,
                             "installed", expected=expected, project=name)
        self.rejects("{action} failed: Cannot read the project: {api} is not available", "installed",
                     project="{api} is not available")
        self.rejects("{action} failed: Failed for X\n\tat a.B(C.java:1)", "installed", project="X")
        # A refusal followed by more text is not one refusal: every quoted name in it counts.
        self.rejects('{action} failed: Project "TestConfiguration" is not translatable. See Project "Other".',
                     "installed")
        self.rejects('{action} failed: Project "a" is not translatable; Project "b" is not translatable.',
                     "installed", project="a")
        # The suffix ends the refusal: a name may hold the suffix itself, a quote and a space, or 'project: '.
        for name in ('a" is not translatable', 'a" b', 'a" project: b'):
            for expected in (False, True):
                self.sync_refusal('{action} failed: Project "%s" is not translatable.' % name, "installed",
                             expected=expected, project=name)
        for expected in (False, True):
            self.rejects('{action} failed: Project "a" is not translatable" is not translatable.', "installed",
                         expected=expected, project="a")
        # The suffix ends at its full stop only before whitespace or the end, not before other punctuation.
        for expected in (False, True):
            self.sync_refusal('{action} failed: Project "a" is not translatable.-b" is not translatable.', "installed",
                         expected=expected, project='a" is not translatable.-b')
            self.rejects('{action} failed: Project "a" is not translatable.-b" is not translatable.', "installed",
                         expected=expected, project="a")
        # Every refusal on the line, not only the first.
        self.rejects('{action} failed: Project "a" is not translatable. Project "b" is not translatable.', "installed",
                     project="a")
        # Outside that refusal, a quote before a quote or any letter does not close a quoted name.
        for name in ('a"b', 'a"', 'a"\u0431', "a project: b"):
            self.accepts('{action} failed: Cannot read Project "%s".' % name, "installed", project=name)
        # A quote before a quote or any letter does not close a quoted name; a quote at the end does.
        for name in ('a"', 'a"\u0431'):
            for expected in (False, True):
                self.sync_refusal('{action} failed: Project "%s" is not translatable.' % name, "installed",
                             expected=expected, project=name)
        self.rejects('{action} failed: Project "TestConfiguration" is not translatable; see Project "Other"',
                     "installed")
        # A quoted name may itself hold a quote.
        self.sync_refusal('{action} failed: Project "a"b" is not translatable.', "installed", project='a"b')
        self.sync_refusal('{action} failed: Project "a"b" is not translatable.', "installed", expected=True, project='a"b')
        self.rejects('{action} failed: Project "a"b" is not translatable.', "installed", project="a")
        # The whole name, not its end, and not a word inside a longer one.
        self.rejects("{action} failed: None of specified languages found in the project: My Configuration",
                     "installed", project="Configuration")
        self.rejects('{action} failed: Project "My Configuration" is not translatable.', "installed",
                     project="Configuration")
        self.rejects("{action} failed: Failed", "installed", project="a")
        self.rejects("{action} failed: None of specified languages found in the project: Other\nTestConfiguration",
                     "installed")
        # A name may itself hold 'project: '; only the quoted form names it then.
        self.sync_refusal('{action} failed: Project "a project: b" is not translatable.', "installed", expected=True,
                     project="a project: b")

    def test_the_languagetool_workflow_compares_the_untrimmed_reason(self):
        self.rejects('{action} failed: \nProject "TestConfiguration" is not translatable.\n', "installed",
                     expected=True)
        self.rejects("{action} failed: No projects to process found. ", "installed", expected=True)

    def test_every_project_the_refusal_names_must_be_the_requested_one(self):
        self.rejects('{action} failed: Project "TestConfiguration" is not translatable; in the project: Other', "installed")

    def test_the_sentinel_must_say_how_to_fix_it(self):
        self.rejects("LanguageTool {api} is not available.", "absent")

    def test_the_sentinel_must_name_the_api_of_the_action(self):
        self.rejects("LanguageTool IProjectInformationApi is not available. Install LanguageTool in EDT.", "absent")

    def test_the_refusal_must_name_this_action(self):
        h = self.harness
        with mock.patch.object(h, "call", return_value=result(h, INFO, is_error=False)), \
                self.assertRaises(h.E2EAssertion):
            h.assert_languagetool_error(
                result(h, 'Generate translation strings failed: Project "TestConfiguration" is not translatable.'),
                "Translate configuration", "ISynchronizeProjectApi", PROJECT)

    def test_the_sentinel_fails_where_languagetool_is_expected(self):
        self.rejects("LanguageTool {api} is not available. Install LanguageTool in EDT.", "absent", expected=True)


if __name__ == "__main__":
    unittest.main()
