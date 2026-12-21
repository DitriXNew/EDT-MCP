"""Offline check: an adopted-form update the server stopped waiting for leaves the fixtures alone."""

import importlib.util
import os
import sys
import unittest
from types import SimpleNamespace
from unittest import mock


E2E_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SCENARIO = "test_status_reports_a_source_change_and_update_applies_it"


class AdoptUpdateUnknownOutcomeTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        sys.path.insert(0, E2E_DIR)
        try:
            import harness

            spec = importlib.util.spec_from_file_location(
                "edt_mcp_e2e_adopt_update_1429",
                os.path.join(E2E_DIR, "tools", "test_adopt_metadata_object_update.py"))
            cls.module = importlib.util.module_from_spec(spec)
            with mock.patch.object(harness, "REGISTRY", []):
                spec.loader.exec_module(cls.module)
            cls.timeout = harness.E2ECallTimeout
        finally:
            sys.path.remove(E2E_DIR)

    def run_scenario(self, update_answer):
        behind = {"action": "status", "staleness": "behind", "updatable": True,
                  "differences": [{"path": "items[E2EUpdateSourceDeco]", "change": "added"}]}

        def call(tool, params):
            if tool == "adopt_metadata_object" and params.get("action") == "update":
                return update_answer
            if tool == "adopt_metadata_object":
                return SimpleNamespace(is_error=False, structured=behind, text="")
            return SimpleNamespace(is_error=False, structured={"success": True}, text="")

        m = self.module
        with mock.patch.object(m, "call", side_effect=call), \
                mock.patch.object(m, "assert_ok", lambda r, ctx: None), \
                mock.patch.object(m, "assert_no_diff_rel", lambda *a, **k: None), \
                mock.patch.object(m, "wait_for_project_ready", lambda *a, **k: None), \
                mock.patch.object(m, "restore_extension_fixture") as restore, \
                mock.patch.object(m, "abort_further_calls") as abort:
            with self.assertRaises(BaseException) as raised:
                getattr(m, SCENARIO)()
        return raised.exception, restore, abort

    def test_a_returned_unknown_outcome_stops_the_run_without_restoring_the_fixture(self):
        answer = SimpleNamespace(is_error=True, text='{"error":"did not finish within 45 s"}',
                                 structured={"success": False, "error": "did not finish within 45 s",
                                             "mutationOutcomeUnknown": True})
        error, restore, abort = self.run_scenario(answer)
        self.assertIsInstance(error, self.timeout)
        restore.assert_not_called()
        abort.assert_called_once()

    def test_an_ordinary_update_error_still_restores_the_fixture(self):
        answer = SimpleNamespace(is_error=True, text='{"error":"refused"}',
                                 structured={"success": False, "error": "refused"})
        error, restore, abort = self.run_scenario(answer)
        self.assertNotIsInstance(error, self.timeout)
        restore.assert_called_once()
        abort.assert_not_called()


if __name__ == "__main__":
    unittest.main()
