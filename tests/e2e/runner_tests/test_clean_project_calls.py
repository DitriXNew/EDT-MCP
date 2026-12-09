"""Ratchet: a clean_project call in the e2e suite follows its background job.

clean_project answers {success: true, status: "running", jobId} when the clean outlives its per-call wait
(default 20 s; a clean-all of the fixtures sometimes takes longer). A test that then continues has run its
next step on a model that is still restarting. Every call goes through harness.clean_call (which follows the
job to the clean's own JSON); only the zero-wait tests, whose subject is the pending answer itself, call the
tool directly, and they are named here.
"""

import ast
import importlib.util
import json
from pathlib import Path
import unittest
from unittest import mock

E2E = Path(__file__).resolve().parents[1]
_SPEC = importlib.util.spec_from_file_location("clean_calls_harness", str(E2E / "harness.py"))
H = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(H)

# (file relative to tests/e2e, function) that may call clean_project directly.
ALLOWED = {
    ("harness.py", "clean_call"),
    ("tools/test_clean_project.py", "test_clean_project_zero_wait_round_trip_sees_running_then_done"),
    ("tools/test_clean_project.py", "test_clean_project_invalid_wait_seconds_is_refused_before_any_clean"),
    ("tools/test_clean_project.py", "test_clean_project_duplicate_names_the_running_job_and_cleans_once"),
    ("tools/test_clean_project.py", "test_clean_project_cancel_is_cancelled_or_already_committed_never_half"),
}


def _is_call_function(func):
    """call(...) or harness.call(...) (any module alias): both reach the tool without following a job."""
    return ((isinstance(func, ast.Name) and func.id == "call")
            or (isinstance(func, ast.Attribute) and func.attr == "call"))


def _raw_clean_calls(path):
    """(function, line) of every call("clean_project", ...) in the file; "" for module level."""
    return _raw_clean_calls_in(path.read_text(encoding="utf-8"), str(path))


def _raw_clean_calls_in(source, filename):
    tree = ast.parse(source, filename=filename)
    found = []

    def walk(node, function):
        for child in ast.iter_child_nodes(node):
            inner = child.name if isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef)) else function
            if (isinstance(child, ast.Call) and _is_call_function(child.func)
                    and child.args and isinstance(child.args[0], ast.Constant)
                    and child.args[0].value == "clean_project"):
                found.append((function, child.lineno))
            walk(child, inner)

    walk(tree, "")
    return found


class CleanProjectCallsTest(unittest.TestCase):
    def test_every_clean_project_call_follows_pending(self):
        offenders = []
        sources = [E2E / "harness.py"] + sorted((E2E / "tools").glob("*.py"))
        for path in sources:
            relative = path.relative_to(E2E).as_posix()
            for function, line in _raw_clean_calls(path):
                if (relative, function) not in ALLOWED:
                    offenders.append("%s:%d in %s" % (relative, line, function or "<module>"))
        self.assertEqual([], offenders,
                         'a raw call("clean_project", ...) does not follow a pending clean; use harness.clean_call')

    def test_the_scan_also_catches_the_qualified_harness_call(self):
        source = 'def f():\n    harness.call("clean_project", {})\n    call("clean_project", {})\n'
        self.assertEqual([("f", 2), ("f", 3)], _raw_clean_calls_in(source, "t.py"))

    def test_the_allowlist_names_only_functions_that_still_call_it(self):
        used = set()
        for path in [E2E / "harness.py"] + sorted((E2E / "tools").glob("*.py")):
            relative = path.relative_to(E2E).as_posix()
            used.update((relative, function) for function, _ in _raw_clean_calls(path))
        self.assertEqual(set(), ALLOWED - used)


class CleanCallFollowsTheJsonPendingBranchTest(unittest.TestCase):
    ID = "clean-job-1"

    @staticmethod
    def _json_result(payload, is_error=False):
        text = json.dumps(payload)
        return H.Result({"result": {"content": [{"type": "text", "text": text}], "structuredContent": payload,
                                    "isError": is_error}})

    def _status(self, state, tail=""):
        return H._text_result("# Background job: %s\n\n| jobId | %s |\n%s" % (state, self.ID, tail))

    def test_pending_answer_is_polled_to_the_clean_envelope(self):
        pending = self._json_result({"success": True, "status": "running", "jobId": self.ID, "message": "m"})
        domain = {"success": True, "projectsCleaned": 1, "projects": ["P"]}
        with mock.patch.object(H, "call", side_effect=[pending, self._status("running"),
                               self._status("done", "\n## Result\n\n" + json.dumps(domain))]) as calls:
            result = H.clean_call({"projectName": "P"})
        self.assertFalse(result.is_error)
        self.assertEqual(domain, result.structured)
        self.assertEqual(["clean_project", "get_job_status", "get_job_status"],
                         [item.args[0] for item in calls.call_args_list])
        self.assertEqual(self.ID, calls.call_args_list[-1].args[1]["jobId"])

    def test_a_domain_error_stays_an_error_and_an_inline_answer_passes_through(self):
        pending = self._json_result({"success": True, "status": "running", "jobId": self.ID})
        domain = {"success": False, "error": "restart unconfirmed", "mutationOutcomeUnknown": True}
        with mock.patch.object(H, "call", side_effect=[pending, self._status("done", "\n## Result\n\n"
                                                                              + json.dumps(domain))]):
            result = H.clean_call({})
        self.assertTrue(result.is_error)
        self.assertEqual(domain, result.structured)
        inline = self._json_result({"success": True, "projects": ["P"]})
        with mock.patch.object(H, "call", side_effect=[inline]) as calls:
            self.assertIs(inline, H.clean_call({"projectName": "P"}))
        self.assertEqual(1, calls.call_count)

    def test_a_refusal_is_not_followed(self):
        refusal = self._json_result({"success": False, "error": "refused", "blockingJobId": "other"}, True)
        with mock.patch.object(H, "call", side_effect=[refusal]) as calls:
            self.assertIs(refusal, H.clean_call({}))
        self.assertEqual(1, calls.call_count)


if __name__ == "__main__":
    unittest.main()
