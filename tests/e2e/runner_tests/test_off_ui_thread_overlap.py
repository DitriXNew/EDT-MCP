"""Offline coverage of the helpers of test_get_module_structure_off_ui_thread.py against fakes; no server is contacted."""

import importlib.util
import os
import sys
import threading
import time
import types
import unittest
from unittest import mock


E2E_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JOB = "0b8f7c1e-0000-4000-8000-000000001392"


class OffUiThreadOverlapTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        sys.path.insert(0, E2E_DIR)
        try:
            import harness

            cls.harness = harness
            spec = importlib.util.spec_from_file_location(
                "edt_mcp_e2e_off_ui_thread", os.path.join(E2E_DIR, "tools", "test_get_module_structure_off_ui_thread.py"))
            cls.scenario = importlib.util.module_from_spec(spec)
            with mock.patch.object(harness, "REGISTRY", []):
                spec.loader.exec_module(cls.scenario)
        finally:
            sys.path.remove(E2E_DIR)

    def patch(self, target, **fakes):
        for name, fake in fakes.items():
            patch = mock.patch.object(target, name, fake)
            patch.start()
            self.addCleanup(patch.stop)

    def test_a_seed_part_that_fails_in_its_background_job_fails_the_seed(self):
        writes = []

        def call(tool, arguments):
            if tool == "get_job_status":
                error = "the part was not written"
                return self.harness.Result({"result": {
                    "content": [{"type": "text", "text": error}], "isError": True, "structuredContent": {
                        "success": False, "error": error, "jobId": JOB, "job": {"status": "failed"}}}})
            if tool != "write_module_source":
                return self.harness._text_result("created")
            writes.append(arguments)
            if len(writes) == 2:
                return self.harness._text_result(
                    "---\ntool: write_module_source\nstatus: running\njobId: %s\n---\n" % JOB)
            return self.harness._text_result("written")

        self.patch(self.harness, call=call)
        self.patch(self.scenario, call=call, settle_or_fail=lambda what: None, reset_model=lambda: None,
                   poll_disk_contains=lambda *args, **options: "")
        with self.assertRaisesRegex(self.harness.E2EAssertion, "seed part 1 .*the part was not written"):
            with self.scenario._seed_big_module():
                self.fail("the seed went on past a failed part")
        self.assertEqual(2, len(writes))

    def test_a_session_that_does_not_open_leaves_no_parser_and_no_session_behind(self):
        workers, closed = [], []
        abandon = threading.Event()
        self.addCleanup(abandon.set)

        def open_raw_session(client_name, url=None, opened=None):
            opened.append(client_name)
            if len(opened) == 2:
                raise ConnectionError("the second session does not open")
            return client_name

        def raw_tool_call(*args, **options):
            workers.append(threading.current_thread())
            time.sleep(0.01)
            return types.SimpleNamespace(status=500 if abandon.is_set() else 200, text="", body={"result": {}})

        self.patch(self.scenario, open_raw_session=open_raw_session, raw_tool_call=raw_tool_call,
                   close_raw_session=lambda session: closed.append(session))
        with self.assertRaisesRegex(ConnectionError, "second session"):
            with self.scenario._parsing_in_another_session():
                self.fail("the parsers did not both start")
        self.assertEqual([], [worker for worker in workers if worker.is_alive()], "a parser still runs")
        self.assertEqual(["e2e-1225-parser-0", "e2e-1225-parser-1"], closed)

    def run_scenario(self, listed):
        """The whole scenario; `listed()` is what the server reports as running while session B's requests are open."""
        finished = threading.Event()
        self.addCleanup(finished.set)

        def raw_tool_call(*args, **options):
            finished.wait(30)
            time.sleep(0.01)
            return types.SimpleNamespace(status=200, text="", body={"result": {}})

        def overlapped_then_finished(probe, *args):
            try:
                return overlapped(probe, *args)
            finally:
                if probe is self.scenario._ui_probe:
                    finished.set()

        def wait_until(what, condition, seconds):
            try:
                self.harness.wait_until(what, condition, 0.5)
            except BaseException:
                finished.set()
                raise

        overlapped = self.scenario._overlapped
        seeded = mock.MagicMock()
        seeded.__exit__.return_value = False
        self.patch(self.scenario, _seed_big_module=lambda: seeded, _MIN_BIG_PARSE_SECONDS=0,
                   call=lambda tool, arguments: self.harness._text_result("ok"), _short_reads=lambda: 0.01,
                   _ui_probe=lambda: 0.01, open_raw_session=lambda name, opened: opened.append(name) or name,
                   raw_tool_call=raw_tool_call, close_raw_session=lambda session: None,
                   _overlapped=overlapped_then_finished)
        for name, fake in (("wait_until", wait_until), ("running_calls", lambda tool, project_name=None: listed())):
            patch = mock.patch.object(self.scenario, name, fake, create=True)
            patch.start()
            self.addCleanup(patch.stop)
        self.scenario.test_short_reads_and_the_ui_thread_answer_while_another_session_parses_a_large_module()

    def test_requests_that_never_reached_the_server_are_no_overlap(self):
        with self.assertRaisesRegex(self.harness.E2EAssertion, "waiting for: a large parse of session B"):
            self.run_scenario(lambda: [])

    def test_probes_beside_a_parse_the_server_reports_pass(self):
        self.run_scenario(lambda: [{"tool": "get_module_structure", "startedAtMs": 1}])

    def overlapped(self, looks, spent):
        """What _overlapped keeps of probes taking `spent`, when the server's looks list `looks`, one after another."""
        clock = iter(range(1000))
        looks = iter(looks)
        self.patch(self.scenario, time=types.SimpleNamespace(monotonic=lambda: next(clock), sleep=lambda seconds: None),
                   _large_parses=lambda: next(looks, set()))
        return self.scenario._overlapped(lambda: spent, 0.5, 2, 20)

    def test_a_probe_counts_only_beside_one_parse_that_runs_before_and_after_it(self):
        self.assertEqual([0.1, 0.1], self.overlapped([{1, 2}, {2}, {2}, {2, 3}], 0.1))
        self.assertEqual([], self.overlapped([{1}, {2}, {2}, set(), set(), {3}], 0.1))

    def test_a_probe_over_the_limit_counts_though_its_parse_has_ended(self):
        self.assertEqual([0.9, 0.9], self.overlapped([{1}, {2}], 0.9))


if __name__ == "__main__":
    unittest.main()
