"""Pure runner-contract tests; no EDT server or fixture checkout required."""

import ast
import datetime
import importlib.util
import inspect
import json
import os
import shlex
import tempfile
import unittest
from contextlib import redirect_stdout
from io import StringIO
from unittest import mock


E2E_DIR = os.path.dirname(os.path.dirname(__file__))
RUN_ALL_PATH = os.path.join(E2E_DIR, "run_all.py")
SPEC = importlib.util.spec_from_file_location("edt_mcp_e2e_run_all", RUN_ALL_PATH)
RUN_ALL = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RUN_ALL)

HARNESS_SPEC = importlib.util.spec_from_file_location(
    "edt_mcp_e2e_harness", os.path.join(E2E_DIR, "harness.py"))
HARNESS = importlib.util.module_from_spec(HARNESS_SPEC)
HARNESS_SPEC.loader.exec_module(HARNESS)
RATCHET_SPEC = importlib.util.spec_from_file_location(
    "edt_mcp_e2e_log_ratchet", os.path.join(E2E_DIR, "tools", "test_edt_log_ratchet.py"))
RATCHET = importlib.util.module_from_spec(RATCHET_SPEC)
with mock.patch.dict("sys.modules", {"harness": HARNESS}):
    RATCHET_SPEC.loader.exec_module(RATCHET)


class ExactToolSelectionTest(unittest.TestCase):
    def test_semantic_fixture_selects_only_the_two_tools_and_core_keeps_all_tests(self):
        registry = [
            {"tool": "write_module_source", "name": "test_syntax_errors_parser_does_not_report_semantic_errors"},
            {"tool": "semantic_search", "name": "test_optional_feature_not_installed"},
            {"tool": "get_method_call_hierarchy", "name": "test_unknown_receiver_reports_semantic_incompleteness"},
            {"tool": "semantic_index", "name": "test_optional_feature_not_installed"},
            {"tool": "semantic_search", "name": "test_configured_folders_and_method_only_filters"},
        ]
        with mock.patch.object(RUN_ALL.sys, "argv", ["run_all.py", "--tool", "semantic_search",
                                                     "--tool", "semantic_index"]):
            args = RUN_ALL.parse_args()
        self.assertEqual([registry[i] for i in (1, 3, 4)],
                         RUN_ALL.select_tests(registry, args.filter, args.tool))
        self.assertEqual(registry, RUN_ALL.select_tests(registry, "semantic_", []))
        core = RUN_ALL.select_tests(registry, None, [])
        core_shards = [RUN_ALL.select_shard(core, index, 4) for index in range(1, 5)]
        for entry in registry:
            self.assertEqual(1, sum(entry in shard for shard in core_shards))
        self.assertEqual(2, sum(entry["name"] == "test_optional_feature_not_installed"
                                for shard in core_shards for entry in shard))

    def test_every_e2e_runner_checks_its_own_edt_log(self):
        """A run split into shards gets the EDT log ratchet by itself; a run selected by --tool has it only when it is named."""
        with open(os.path.join(E2E_DIR, "..", "..", ".github", "workflows", "e2e-tests.yml"),
                  encoding="utf-8") as handle:
            workflow = handle.read().replace("\\\n", " ").replace("$SHARD/$CORE_TOTAL", "1/4")
        script = "tests/e2e/run_all.py"
        runs = [shlex.split(line) for line in workflow.splitlines() if script in line]
        self.assertEqual(2, len(runs), "the core shards and the semantic runner")
        ratchet = {"tool": "_edt_log_ratchet", "name": "audit", "last": True}
        registry = [{"tool": tool, "name": "test"} for tool in ("alpha", "semantic_index", "semantic_search")] + [ratchet]
        for run in runs:
            with self.subTest(run=run), mock.patch.object(RUN_ALL.sys, "argv", run[run.index(script):]):
                args = RUN_ALL.parse_args()
                index, total = RUN_ALL.parse_shard(args.shard)
                if not args.tool:
                    self.assertGreater(total, 1, "the core runs are split into shards, so they get the check by themselves")
                chosen = RUN_ALL.select_shard(RUN_ALL.select_tests(registry, args.filter, args.tool), index, total)
                _, held = RUN_ALL.schedule_tests(chosen, registry, total > 1)
                self.assertEqual([ratchet], held)


class RunAllRatchetTest(unittest.TestCase):
    def _probe_token_from(self, captured_calls):
        """The probe's token, read out of the call it actually made - after checking that call
        against the published contract.

        These runner tests never see the live server, so nothing here would notice the probe
        naming an argument the tool does not read. That failure is silent in the worst way: the
        tool would answer normally, log no error line, and the ratchet would SKIP on every run
        rather than fail. `tools_list.golden.json` is the half of the contract the fake cannot
        supply, so the tool and its argument are looked up there. Both are taken from the captured
        call, so this tracks whatever the probe sends instead of restating it.
        """
        probe_tool, probe_arguments = captured_calls[-1]
        with open(os.path.join(E2E_DIR, "tools_list.golden.json"),
                  encoding="utf-8") as handle:
            contracts = {tool["name"]: tool for tool in json.load(handle)}
        self.assertIn(probe_tool, contracts)
        probe_argument_key, = probe_arguments
        self.assertIn(probe_argument_key,
                      contracts[probe_tool]["inputSchema"]["properties"])
        return probe_arguments[probe_argument_key]

    def test_an_explicit_workspace_that_is_not_one_fails_rather_than_advising(self):
        """The override naming a directory with no .metadata is the same operator error as the
        override naming the wrong EDT, only cruder, so it gets the same verdict. Skipping here
        would print advice about the wrong problem - it would tell an operator who HAS set the
        variable to set it."""
        with tempfile.TemporaryDirectory() as tmp:
            with mock.patch.object(RATCHET, "call", side_effect=AssertionError("no call")),                     mock.patch.dict(os.environ, {"EDT_MCP_EDT_WORKSPACE": tmp}):
                with self.assertRaises(HARNESS.E2EAssertion) as failed:
                    RATCHET.test_run_adds_no_unbaselined_error_entries_to_the_edt_log()
                self.assertIn(tmp, str(failed.exception))
                self.assertIn("no .metadata directory there", str(failed.exception))

    def test_an_explicit_workspace_must_contain_the_server_log_probe(self):
        def entry_at(plugin, severity, message, epoch=None):
            if epoch is None:
                epoch = HARNESS.RUN_STARTED_AT
            stamp = datetime.datetime.fromtimestamp(epoch).strftime("%Y-%m-%d %H:%M:%S")
            return "!ENTRY %s %s 0 %s.000\n!MESSAGE %s\n" % (
                plugin, severity, stamp, message)

        with tempfile.TemporaryDirectory() as tmp:
            metadata = os.path.join(tmp, ".metadata")
            os.makedirs(metadata)
            log_path = os.path.join(metadata, ".log")
            captured_calls = []
            write_probe = {"enabled": False}

            def fake_call(tool, arguments):
                captured_calls.append((tool, arguments))
                # Model the server's logging boundary: only the missing-project request writes
                # the line the probe depends on. If the probe stops provoking that outcome, the
                # ratchet's missing-evidence check must be the assertion that catches it.
                token = arguments.get("projectName")
                if write_probe["enabled"] and token is not None:
                    with open(log_path, "a", encoding="utf-8") as handle:
                        handle.write(entry_at(
                            RATCHET.OUR_PLUGIN, "2",
                            "Failed tools/call: get_project_errors - Project not found: %s"
                            % token,
                            datetime.datetime.now().timestamp()))

            with mock.patch.object(RATCHET, "call", side_effect=fake_call), \
                    mock.patch.dict(os.environ, {"EDT_MCP_EDT_WORKSPACE": tmp}):
                with self.assertRaises(HARNESS.E2EAssertion) as failed:
                    RATCHET.test_run_adds_no_unbaselined_error_entries_to_the_edt_log()
                self.assertIn("EDT workspace was named explicitly at %s" % tmp,
                              str(failed.exception))
                self.assertIn("probe sent through get_project_errors", str(failed.exception))
                self.assertFalse(os.path.exists(log_path))

                with open(log_path, "w", encoding="utf-8") as handle:
                    handle.write(entry_at(
                        "org.eclipse.core.runtime", "1", "unrelated platform status"))
                with self.assertRaises(HARNESS.E2EAssertion) as failed:
                    RATCHET.test_run_adds_no_unbaselined_error_entries_to_the_edt_log()
                self.assertIn("EDT workspace was named explicitly at %s" % tmp,
                              str(failed.exception))
                self.assertIn("probe sent through get_project_errors", str(failed.exception))

                with open(log_path, "w", encoding="utf-8") as handle:
                    handle.write(entry_at(
                        RATCHET.OUR_PLUGIN, "2", "another server instance was here"))
                with self.assertRaises(HARNESS.E2EAssertion) as failed:
                    RATCHET.test_run_adds_no_unbaselined_error_entries_to_the_edt_log()
                self.assertIn("EDT workspace was named explicitly at %s" % tmp,
                              str(failed.exception))
                self.assertIn("probe sent through get_project_errors", str(failed.exception))

                with open(log_path, "w", encoding="utf-8"):
                    pass
                write_probe["enabled"] = True
                self.assertIsNone(
                    RATCHET.test_run_adds_no_unbaselined_error_entries_to_the_edt_log())
                probe_token = self._probe_token_from(captured_calls)
                self.assertTrue(probe_token.startswith("edtmcplogprobe"))
                with open(log_path, encoding="utf-8") as handle:
                    self.assertIn("Project not found: %s" % probe_token, handle.read())

                failure_message = "Runner probe gate found an unbaselined plugin error"
                with open(log_path, "w", encoding="utf-8") as handle:
                    handle.write(entry_at(RATCHET.OUR_PLUGIN, "4", failure_message))
                with self.assertRaises(HARNESS.E2EAssertion) as failed:
                    RATCHET.test_run_adds_no_unbaselined_error_entries_to_the_edt_log()
                self.assertIn(failure_message, str(failed.exception))
                probe_token = self._probe_token_from(captured_calls)
                with open(log_path, encoding="utf-8") as handle:
                    self.assertIn("Project not found: %s" % probe_token, handle.read())

    def test_errors_of_every_bundle_of_the_plugin_count_and_no_baseline_line_covers_the_others(self):
        stamp = datetime.datetime.fromtimestamp(HARNESS.RUN_STARTED_AT).strftime("%Y-%m-%d %H:%M:%S")
        semantic = RATCHET.OUR_PLUGIN + ".semantic"
        with tempfile.TemporaryDirectory() as tmp:
            os.makedirs(os.path.join(tmp, ".metadata"))
            with open(os.path.join(tmp, ".metadata", ".log"), "w", encoding="utf-8") as handle:
                for plugin, severity, message in ((RATCHET.OUR_PLUGIN, "4", "same text"),
                                                  (semantic, "4", "same text"),
                                                  (semantic, "2", "a warning"),
                                                  (RATCHET.OUR_PLUGIN + "x", "4", "another vendor")):
                    handle.write("!ENTRY %s %s 0 %s.000\n!MESSAGE %s\n\n" % (plugin, severity, stamp, message))
            self.assertEqual(({"same text": 1, semantic + ": same text": 1}, False),
                             RATCHET._collect_our_errors(tmp, None))

    def test_a_bundle_of_ours_that_fails_while_edt_starts_counts(self):
        def stamp(seconds):
            return datetime.datetime.fromtimestamp(HARNESS.RUN_STARTED_AT + seconds).strftime("%Y-%m-%d %H:%M:%S")
        semantic = RATCHET.OUR_PLUGIN + ".semantic"
        with tempfile.TemporaryDirectory() as tmp:
            os.makedirs(os.path.join(tmp, ".metadata"))
            with open(os.path.join(tmp, ".metadata", ".log"), "w", encoding="utf-8") as handle:
                handle.write("!SESSION %s.000 ---------------\n" % stamp(-900))
                handle.write("!ENTRY %s 4 0 %s.000\n!MESSAGE an earlier EDT\n\n" % (semantic, stamp(-800)))
                handle.write("!SESSION %s.000 ---------------\n" % stamp(-120))
                for plugin, message in ((semantic, "FrameworkEvent ERROR"), (RATCHET.OUR_PLUGIN, "before the run")):
                    handle.write("!ENTRY %s 4 0 %s.000\n!MESSAGE %s\n\n" % (plugin, stamp(-60), message))
            self.assertEqual(({semantic + ": FrameworkEvent ERROR": 1}, False), RATCHET._collect_our_errors(tmp, None))

    def test_a_bundle_of_ours_counts_by_the_start_of_edt_it_is_written_after(self):
        def stamp(seconds):
            return datetime.datetime.fromtimestamp(HARNESS.RUN_STARTED_AT + seconds).strftime("%Y-%m-%d %H:%M:%S")
        semantic = RATCHET.OUR_PLUGIN + ".semantic"
        entry = "!ENTRY %s 4 0 %s.000\n!MESSAGE %s\n\n"

        def start(seconds):
            return "!SESSION %s.719 ---\n" % stamp(seconds)
        this = {semantic + ": this EDT": 1}
        # Each log as (file, its text, minutes from the run start to its last write); EDT repeats its start at
        # the top of a log it rotates to.
        for name, logs, expected in (
                ("the clock was set back between two starts", [(".log", start(-120) + entry % (semantic, stamp(-110), "an earlier EDT")
                                                               + start(-600) + entry % (semantic, stamp(-590), "this EDT"), 0)], this),
                ("the log rotated after the start", [(".bak_0.log", start(-900) + entry % (semantic, stamp(-800), "an earlier EDT")
                                                      + start(-300) + entry % (semantic, stamp(-290), "this EDT"), -1),
                                                     (".log", start(-300) + entry % (semantic, stamp(30), "after the rotation"), 0)],
                 dict(this, **{semantic + ": after the rotation": 1})),
                ("the numbers of the rotated logs went round", [(".bak_0.log", start(-300) + entry % (semantic, stamp(-290), "this EDT"), -2),
                                                                (".bak_1.log", start(-900) + entry % (semantic, stamp(-800), "an earlier EDT"), -3),
                                                                (".log", start(-300), 0)], this),
                ("EDT started again during the run", [(".log", start(-300) + entry % (semantic, stamp(-290), "this EDT")
                                                       + start(20) + entry % (semantic, stamp(30), "the next EDT"), 0)],
                 dict(this, **{semantic + ": the next EDT": 1})),
                ("another bundle of ours", [(".log", start(-300) + entry % (RATCHET.OUR_PLUGIN + ".other", stamp(-290), "this EDT"), 0)],
                 {RATCHET.OUR_PLUGIN + ".other: this EDT": 1})):
            with self.subTest(name), tempfile.TemporaryDirectory() as tmp:
                os.makedirs(os.path.join(tmp, ".metadata"))
                for file, text, written in logs:
                    path = os.path.join(tmp, ".metadata", file)
                    with open(path, "w", encoding="utf-8") as handle:
                        handle.write(text)
                    os.utime(path, (HARNESS.RUN_STARTED_AT + written * 60,) * 2)
                self.assertEqual((expected, False), RATCHET._collect_our_errors(tmp, None))

    def test_edt_started_again_in_the_first_second_of_the_run_is_told_by_its_milliseconds(self):
        run = int(HARNESS.RUN_STARTED_AT) + 0.1
        semantic = RATCHET.OUR_PLUGIN + ".semantic"

        def stamp(seconds):
            return datetime.datetime.fromtimestamp(run + seconds).strftime("%Y-%m-%d %H:%M:%S.%f")[:23]
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(RATCHET, "RUN_STARTED_AT", run):
            os.makedirs(os.path.join(tmp, ".metadata"))
            with open(os.path.join(tmp, ".metadata", ".log"), "w", encoding="utf-8") as handle:
                handle.write("!SESSION %s ---\n" % stamp(-300))
                for seconds, message in ((-290, "this EDT"), (0.001, "in the first second")):
                    handle.write("!ENTRY %s 4 0 %s\n!MESSAGE %s\n\n" % (semantic, stamp(seconds), message))
                handle.write("!SESSION %s ---\n" % stamp(0.002))
                handle.write("!ENTRY %s 4 0 %s\n!MESSAGE the next EDT\n\n" % (semantic, stamp(1)))
            self.assertEqual(({semantic + ": this EDT": 1, semantic + ": in the first second": 1,
                               semantic + ": the next EDT": 1}, False), RATCHET._collect_our_errors(tmp, None))

    def test_languagetool_errors_count_only_in_the_languagetool_workflow(self):
        stamp = datetime.datetime.fromtimestamp(HARNESS.RUN_STARTED_AT).strftime("%Y-%m-%d %H:%M:%S")
        with tempfile.TemporaryDirectory() as tmp:
            os.makedirs(os.path.join(tmp, ".metadata"))
            with open(os.path.join(tmp, ".metadata", ".log"), "w", encoding="utf-8") as handle:
                before = [datetime.datetime.fromtimestamp(HARNESS.RUN_STARTED_AT - seconds).strftime("%Y-%m-%d %H:%M:%S")
                          for seconds in (300, 290)]
                # LanguageTool counts from the start of the run, though EDT started before it
                handle.write("!SESSION %s.000 ---\n!ENTRY com.e1c.langtool 4 0 %s.000\n!MESSAGE before the run\n" % tuple(before))
                for plugin, severity, message in (
                        (RATCHET.OUR_PLUGIN, "4", "ours"),
                        ("com.e1c.langtool", "4", "Resource '/TestConfiguration' does not exist."),
                        ("com.e1c.langtool.v8.dt.cli.api.impl", "4", "ours"),
                        ("com.e1c.langtool", "2", "a warning"),
                        ("org.eclipse.core.runtime", "4", "platform")):
                    handle.write("!ENTRY %s %s 0 %s.000\n!MESSAGE %s\n" % (plugin, severity, stamp, message))
            with mock.patch.object(RATCHET, "LANGUAGETOOL_EXPECTED", False):
                self.assertEqual(({"ours": 1}, False), RATCHET._collect_our_errors(tmp, None))
            with mock.patch.object(RATCHET, "LANGUAGETOOL_EXPECTED", True):
                self.assertEqual(({"ours": 1,
                                   "com.e1c.langtool: Resource '<x>' does not exist.": 1,
                                   "com.e1c.langtool.v8.dt.cli.api.impl: ours": 1}, False),
                                 RATCHET._collect_our_errors(tmp, None))

    def test_an_inferred_workspace_without_the_server_log_probe_still_skips(self):
        with tempfile.TemporaryDirectory() as tmp:
            os.makedirs(os.path.join(tmp, ".metadata"))
            project_path = os.path.join(tmp, "Base")
            os.makedirs(project_path)
            projects_table = (
                "| Name | State | Path | Open | EDT Project | Natures |\n"
                "|---|---|---|---|---|---|\n"
                "| Base | ready | %s | Yes | Yes | fixture |\n" % project_path)
            captured_calls = []

            def fake_call(tool, arguments):
                captured_calls.append((tool, arguments))
                if tool == "list_projects":
                    return mock.Mock(text=projects_table)
                if tool == "get_project_errors":
                    return mock.Mock()
                raise AssertionError("unexpected tool call: %s" % tool)

            with mock.patch.object(HARNESS, "call", side_effect=fake_call), \
                    mock.patch.object(RATCHET, "call", side_effect=fake_call), \
                    mock.patch.dict(os.environ, {}, clear=False):
                os.environ.pop("EDT_MCP_EDT_WORKSPACE", None)
                with self.assertRaises(HARNESS.E2ESkip) as skipped:
                    RATCHET.test_run_adds_no_unbaselined_error_entries_to_the_edt_log()

            self.assertIn("EDT workspace was located at %s" % tmp, str(skipped.exception))
            self.assertIn("does not carry this server's own log output", str(skipped.exception))
            self.assertEqual(["list_projects", "get_project_errors"],
                             [tool for tool, _arguments in captured_calls])

    def test_error_from_first_read_survives_probe_overwriting_its_generation(self):
        error_message = "Error from generation overwritten while emitting the probe"
        probe_token = "edtmcplogprobefixedtoken"
        events = []

        def collect(_workspace, token):
            events.append(("collect", token))
            if token is None:
                return {error_message: 1}, False
            return {}, True

        def emit_probe():
            events.append(("emit", probe_token))
            return probe_token

        with mock.patch.object(RATCHET, "_workspace_dir", return_value="workspace"), \
                mock.patch.object(RATCHET, "_collect_our_errors", side_effect=collect), \
                mock.patch.object(RATCHET, "_emit_log_probe", side_effect=emit_probe), \
                mock.patch.object(RATCHET, "_load_baseline", return_value=set()), \
                mock.patch.dict(os.environ, {}, clear=False):
            os.environ.pop("EDT_MCP_EDT_WORKSPACE", None)
            with self.assertRaises(HARNESS.E2EAssertion) as failed:
                RATCHET.test_run_adds_no_unbaselined_error_entries_to_the_edt_log()

        self.assertIn(error_message, str(failed.exception))
        self.assertEqual([
            ("collect", None),
            ("emit", probe_token),
            ("collect", probe_token),
        ], events)

    @staticmethod
    def _mutation_harness():
        harness = mock.Mock()
        harness.PROJECT = "Base"
        harness.EXT_OBJECTS_PROJECT = "ExternalObjects"
        harness.OPTIONAL_FIXTURE_PROJECTS = ("ExternalObjects",)
        harness.ALL_FIXTURE_PROJECTS = ["Base", "Extension", "ExternalObjects"]
        harness.optional_model_synced.return_value = True
        harness.confirmed_mutation_tools.return_value = frozenset({"modify_metadata"})
        harness.mutation_kind_violation_tools.return_value = ("modify_metadata",)
        harness.mutations_unresolved.return_value = False
        harness.mutated_fixture_projects.return_value = frozenset()
        harness.evidenced_mutation_fixture_projects.return_value = frozenset()
        harness.mutation_could_have_cascaded.return_value = False
        harness.reset_all_fixtures.return_value = True
        return harness

    def test_kind_violation_resets_every_fixture_through_model_reset_and_prints_advisory(self):
        harness = self._mutation_harness()
        output = StringIO()

        with redirect_stdout(output):
            RUN_ALL._reset_after_write(harness, {"name": "writer", "kind": "action"})

        harness.reset_all_fixtures.assert_called_once_with()
        harness.reset_model.assert_called_once_with(harness.ALL_FIXTURE_PROJECTS)
        harness.call.assert_not_called()
        self.assertIn("[kind-advisory]", output.getvalue())

    def test_kind_violation_skips_unsynced_external_objects_named_only_by_refused_call(self):
        harness = self._mutation_harness()
        harness.optional_model_synced.return_value = False
        # Another call produced the confirmed mutation that triggered this branch. The refused
        # call only named ExternalObjects, so it is present in the attempted-target union but not
        # in the per-call outcome-evidenced set.
        harness.mutated_fixture_projects.return_value = frozenset({"ExternalObjects"})

        RUN_ALL._reset_after_write(harness, {"name": "writer", "kind": "action"})

        harness.reset_all_fixtures.assert_called_once_with()
        harness.reset_model.assert_called_once_with(["Base", "Extension"])

    def test_kind_violation_resets_unsynced_external_objects_named_by_evidenced_call(self):
        harness = self._mutation_harness()
        harness.optional_model_synced.return_value = False
        harness.mutated_fixture_projects.return_value = frozenset({"ExternalObjects"})
        harness.evidenced_mutation_fixture_projects.return_value = frozenset(
            {"ExternalObjects"})

        RUN_ALL._reset_after_write(harness, {"name": "writer", "kind": "action"})

        harness.reset_all_fixtures.assert_called_once_with()
        harness.reset_model.assert_called_once_with(harness.ALL_FIXTURE_PROJECTS)
        harness.evidenced_mutation_fixture_projects.assert_called_once_with()

    def test_kind_violation_skips_unsynced_external_objects_when_call_did_not_target_it(self):
        harness = self._mutation_harness()
        harness.optional_model_synced.return_value = False
        harness.mutated_fixture_projects.return_value = frozenset({"Base"})

        RUN_ALL._reset_after_write(harness, {"name": "writer", "kind": "action"})

        # This case is deliberately indistinguishable from the pre-fix behaviour: an unsynced
        # fixture the call never named stays skipped either way. It guards the OPPOSITE direction
        # from its sibling above - that widening the set to "what the call targeted" did not
        # quietly become "everything" - so it is a boundary test, not a discriminating one. The
        # assertion is therefore on the decision, not on which accessor was consulted to reach it.
        harness.reset_all_fixtures.assert_called_once_with()
        harness.reset_model.assert_called_once_with(["Base", "Extension"])

    def test_each_optional_fixture_is_judged_on_its_own_sync(self):
        harness = self._mutation_harness()
        harness.OPTIONAL_FIXTURE_PROJECTS = ("ExternalObjects", "Supported")
        harness.ALL_FIXTURE_PROJECTS = ["Base", "Extension", "ExternalObjects", "Supported"]
        harness.optional_model_synced.side_effect = lambda project: project == "Supported"

        RUN_ALL._reset_after_write(harness, {"name": "writer", "kind": "action"})

        harness.reset_model.assert_called_once_with(["Base", "Extension", "Supported"])

    def test_kind_violation_model_reset_failure_propagates(self):
        class E2EModelResetFailed(Exception):
            pass

        harness = self._mutation_harness()
        harness.E2EModelResetFailed = E2EModelResetFailed
        harness.reset_model.side_effect = E2EModelResetFailed("could not restore fixture")

        with self.assertRaisesRegex(E2EModelResetFailed, "could not restore fixture"):
            RUN_ALL._reset_after_write(harness, {"name": "writer", "kind": "action"})

    def test_declared_write_resets_base_and_named_fixture_projects(self):
        harness = self._mutation_harness()
        harness.mutation_kind_violation_tools.return_value = ()
        harness.model_is_pristine.return_value = False
        harness.reset_fixture.return_value = True
        harness.mutated_fixture_projects.return_value = frozenset({"Extension"})

        RUN_ALL._reset_after_write(harness, {"name": "writer", "kind": "write-metadata"})

        harness.reset_model.assert_called_once_with(["Base", "Extension"])

    def test_declared_cascade_write_resets_every_available_fixture_project(self):
        harness = self._mutation_harness()
        harness.mutation_kind_violation_tools.return_value = ()
        harness.model_is_pristine.return_value = False
        harness.reset_fixture.return_value = True
        harness.optional_model_synced.return_value = False
        harness.mutated_fixture_projects.return_value = frozenset({"Base"})
        harness.mutation_could_have_cascaded.return_value = True

        RUN_ALL._reset_after_write(
            harness, {"name": "base delete", "kind": "write-metadata"})

        harness.reset_model.assert_called_once_with(["Base", "Extension"])

    def _skipping_unit_harness(self, confirmed, unresolved):
        harness = self._mutation_harness()
        harness.E2ESkip = HARNESS.E2ESkip
        harness.E2ECallTimeout = HARNESS.E2ECallTimeout
        harness.confirmed_mutation_tools.return_value = frozenset(confirmed)
        harness.mutations_unresolved.return_value = unresolved
        return harness

    def test_skip_after_a_confirmed_write_still_resets_the_model(self):
        harness = self._skipping_unit_harness({"create_metadata"}, False)
        test = {"name": "seeds then skips", "kind": "write-metadata",
                "func": mock.Mock(side_effect=HARNESS.E2ESkip("unsupported"))}

        with mock.patch.object(RUN_ALL, "_reset_after_write") as reset:
            with self.assertRaises(HARNESS.E2ESkip):
                RUN_ALL._run_test_unit(harness, test)

        reset.assert_called_once_with(harness, test)

    def test_skip_after_an_unresolved_write_still_resets_the_model(self):
        harness = self._skipping_unit_harness(set(), True)
        test = {"name": "wire death then skip", "kind": "write-metadata",
                "func": mock.Mock(side_effect=HARNESS.E2ESkip("unsupported"))}

        with mock.patch.object(RUN_ALL, "_reset_after_write") as reset:
            with self.assertRaises(HARNESS.E2ESkip):
                RUN_ALL._run_test_unit(harness, test)

        reset.assert_called_once_with(harness, test)

    def test_skip_before_any_write_does_not_reset(self):
        harness = self._skipping_unit_harness(set(), False)
        test = {"name": "skips first", "kind": "write-metadata",
                "func": mock.Mock(side_effect=HARNESS.E2ESkip("unsupported"))}

        with mock.patch.object(RUN_ALL, "_reset_after_write") as reset:
            with self.assertRaises(HARNESS.E2ESkip):
                RUN_ALL._run_test_unit(harness, test)

        reset.assert_not_called()

    def _registered_first_test(self, name):
        def test():
            pass
        test.__name__ = name
        with mock.patch.object(HARNESS, "REGISTRY", []):
            self.assertIs(test, HARNESS.e2e_test(tool="symbol", first=True)(test))
            return HARNESS.REGISTRY[0]

    def test_first_precedes_ordinary_tests_without_reordering_either_group(self):
        first = self._registered_first_test("fresh_hover")
        second = self._registered_first_test("fresh_pin")
        ordinary = [{"tool": "alpha", "name": name} for name in ("a", "b", "c")]
        selected = [ordinary[0], first, ordinary[1], second, ordinary[2]]

        scheduled, held = RUN_ALL.schedule_tests(selected, selected)

        self.assertEqual([first, second] + ordinary, scheduled)
        self.assertEqual([], held)
        self.assertEqual([ordinary[0], first, ordinary[1], second, ordinary[2]], selected)

    def test_first_stays_in_its_owning_shard(self):
        first = self._registered_first_test("fresh_hover")
        ordinary = [{"tool": "alpha", "name": str(i)} for i in range(7)]
        last = {"tool": "omega", "name": "deferred", "last": True}
        registry = ordinary + [first, last]
        expected = [[ordinary[0], ordinary[3], ordinary[6]],
                    [first, ordinary[1], ordinary[4]],
                    [ordinary[2], ordinary[5], last]]

        for index, want in enumerate(expected, 1):
            with self.subTest(shard=index):
                selected = RUN_ALL.select_shard(registry, *RUN_ALL.parse_shard("%d/3" % index))
                scheduled, held = RUN_ALL.schedule_tests(selected, registry, per_shard=True)
                self.assertEqual(want, scheduled)
                self.assertEqual({id(t) for t in selected}, {id(t) for t in scheduled})
                self.assertEqual([], held)

    def test_first_preserves_last_order_and_post_cleanup_ratchets(self):
        first = self._registered_first_test("fresh_hover")
        ordinary = [{"tool": "alpha", "name": name} for name in ("a", "b")]
        last = [{"tool": "omega", "name": name, "last": True} for name in ("x", "y")]
        ratchet = {"tool": "_edt_log_ratchet", "name": "audit", "last": True}
        registry = [last[0], ordinary[0], ratchet, first, last[1], ordinary[1]]

        for per_shard in (False, True):
            with self.subTest(per_shard=per_shard):
                selected = [t for t in registry if not per_shard or t is not ratchet]
                scheduled, held = RUN_ALL.schedule_tests(selected, registry, per_shard)
                self.assertEqual([first] + ordinary + last, scheduled)
                self.assertEqual([ratchet], held)

    def test_filtered_first_runs_only_when_selected(self):
        first = self._registered_first_test("fresh_hover")
        ordinary = {"tool": "alpha", "name": "ordinary"}
        ratchet = {"tool": "_edt_log_ratchet", "name": "audit", "last": True}
        registry = [ordinary, first, ratchet]

        for per_shard in (False, True):
            with self.subTest(per_shard=per_shard):
                selected = [t for t in registry if "ordinary" in t["name"]]
                scheduled, held = RUN_ALL.schedule_tests(selected, registry, per_shard)
                self.assertEqual([ordinary], scheduled)
                self.assertEqual([ratchet] if per_shard else [], held)
                self.assertNotIn(first, scheduled)
                selected = [t for t in registry if t["tool"] in ("alpha", "symbol")]
                scheduled, held = RUN_ALL.schedule_tests(selected, registry, per_shard)
                self.assertEqual([first, ordinary], scheduled)
                self.assertEqual([ratchet] if per_shard else [], held)
                scheduled, held = RUN_ALL.schedule_tests([first], registry, per_shard)
                self.assertEqual([first], scheduled)
                self.assertEqual([ratchet] if per_shard else [], held)

    def test_every_shard_holds_its_own_log_ratchet_out_of_the_main_loop(self):
        first = {"tool": "alpha", "name": "first"}
        deferred = {"tool": "omega", "name": "last", "last": True}
        ratchet = {"tool": "_edt_log_ratchet", "name": "audit", "last": True}

        scheduled, held = RUN_ALL.schedule_tests([first, deferred],
                                                  [first, ratchet, deferred],
                                                  per_shard=True)

        self.assertEqual([first, deferred], scheduled)
        self.assertEqual([ratchet], held)
        self.assertNotIn(ratchet, scheduled)

    def test_post_cleanup_ratchet_failure_is_a_junit_testcase_failure(self):
        ratchet = {"tool": "_edt_log_ratchet", "name": "audit"}
        results = [(ratchet, "fail", "cleanup logged a new plugin ERROR", 0.25)]
        handle, path = tempfile.mkstemp(suffix=".xml")
        os.close(handle)
        self.addCleanup(lambda: os.path.exists(path) and os.remove(path))

        RUN_ALL.write_junit(results, path, final_clean=True)

        with open(path, encoding="utf-8") as stream:
            report = stream.read()
        self.assertIn('tests="1" failures="1"', report)
        self.assertIn('_edt_log_ratchet::audit', report)
        self.assertIn('cleanup logged a new plugin ERROR', report)

    def test_main_executes_log_ratchet_after_the_last_final_cleanup_call(self):
        tree = ast.parse(inspect.getsource(RUN_ALL.main))
        cleanup_lines = []
        ratchet_loop_line = None
        nfail_line = None
        for node in ast.walk(tree):
            if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute) \
                    and node.func.attr == "final_cleanup":
                cleanup_lines.append(node.lineno)
            if isinstance(node, ast.For) and isinstance(node.iter, ast.Name) \
                    and node.iter.id == "log_ratchets":
                ratchet_loop_line = node.lineno
            if isinstance(node, ast.Assign) and any(isinstance(target, ast.Name)
                    and target.id == "nfail" for target in node.targets):
                nfail_line = node.lineno

        self.assertTrue(cleanup_lines)
        self.assertIsNotNone(ratchet_loop_line)
        self.assertIsNotNone(nfail_line)
        self.assertLess(max(cleanup_lines), ratchet_loop_line)
        self.assertLess(ratchet_loop_line, nfail_line,
                        "ratchet result must be counted before the exit decision")


if __name__ == "__main__":
    unittest.main()
