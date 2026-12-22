"""A confirmed delete runs as a job (#1080): call() hands back its final answer unless the test sets waitSeconds."""
import importlib.util
import json
import os
import unittest
from unittest import mock

SPEC = importlib.util.spec_from_file_location(
    "delete_job_harness", os.path.join(os.path.dirname(os.path.dirname(__file__)), "harness.py"))
H = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(H)
ID = "delete-job-test-id"
PENDING = {"success": True, "jobId": ID, "status": "running", "cancellable": False, "deleteCommitted": False,
           "message": "delete_metadata is running as job " + ID}
DONE = {"success": True, "action": "executed", "fqn": "Catalog.C"}


def raw(structured, is_error=False):
    result = {"content": [{"type": "text", "text": json.dumps(structured)}], "structuredContent": structured}
    if is_error:
        result["isError"] = True
    return {"result": result}


def status(state, tail=""):
    return {"result": {"content": [{"type": "text", "text":
        "# Background job: %s\n\n| jobId | %s |\n%s" % (state, ID, tail)}]}}


class DeleteJobFollowTest(unittest.TestCase):
    def setUp(self):
        patcher = mock.patch.object(H, "_validate_tool_output")
        patcher.start()
        self.addCleanup(patcher.stop)

    def test_a_pending_confirm_is_followed_to_its_final_answer(self):
        replies = [raw(PENDING), status("running"), status("done", "\n## Result\n\n" + json.dumps(DONE))]
        with mock.patch.object(H, "_post", side_effect=replies) as posts:
            result = H.call("delete_metadata", {"projectName": "P", "fqn": "Catalog.C", "confirm": True})
        self.assertFalse(result.is_error)
        self.assertEqual(DONE, result.structured)
        self.assertEqual(["delete_metadata", "get_job_status", "get_job_status"],
                         [item.args[1]["name"] for item in posts.call_args_list])

    def test_a_pending_project_deletion_is_followed_but_its_preview_is_not(self):
        done = {"success": True, "action": "deleted", "project": "P", "state": "released"}
        replies = [raw(PENDING), status("done", "\n## Result\n\n" + json.dumps(done))]
        with mock.patch.object(H, "_post", side_effect=replies):
            result = H.call("delete_project", {"projectName": "P", "confirm": True})
        self.assertEqual(done, result.structured)
        for args in ({"projectName": "P"}, {"projectName": "P", "confirm": True, "waitSeconds": 0}):
            with mock.patch.object(H, "_post", return_value=raw(PENDING)) as posts:
                self.assertEqual(PENDING, H.call("delete_project", args).structured, args)
            self.assertEqual(1, posts.call_count, args)

    def test_a_call_with_its_own_wait_seconds_gets_the_pending_answer(self):
        with mock.patch.object(H, "_post", return_value=raw(PENDING)) as posts:
            result = H.call("delete_metadata", {"projectName": "P", "fqn": "Catalog.C", "confirm": True,
                                                "waitSeconds": 0})
        self.assertEqual(PENDING, result.structured)
        self.assertEqual(1, posts.call_count)

    def test_a_pending_preview_is_not_followed(self):
        # A preview is inline by contract: a regression to a job answer must stay visible to the test.
        for args in ({"projectName": "P", "fqn": "Catalog.C"},
                     {"projectName": "P", "fqn": "Catalog.C", "confirm": False},
                     {"projectName": "P", "operations": [], "confirm": "false"}):
            with mock.patch.object(H, "_post", return_value=raw(PENDING)) as posts:
                result = H.call("delete_metadata", args)
            self.assertEqual(PENDING, result.structured, args)
            self.assertEqual(1, posts.call_count, args)

    def test_the_project_and_infobase_tools_are_followed_whatever_they_are_asked(self):
        # Creation has no confirm, and a delete_infobase preview is a job too.
        for tool in ("create_project", "create_infobase", "delete_infobase"):
            replies = [raw(PENDING), status("done", "\n## Result\n\n" + json.dumps(DONE))]
            with mock.patch.object(H, "_post", side_effect=replies) as posts:
                self.assertEqual(DONE, H.call(tool, {"projectName": "P"}).structured, tool)
            self.assertEqual(2, posts.call_count, tool)
            with mock.patch.object(H, "_post", return_value=raw(PENDING)) as posts:
                self.assertEqual(PENDING, H.call(tool, {"projectName": "P", "waitSeconds": 0}).structured, tool)
            self.assertEqual(1, posts.call_count, tool)

    def test_a_confirmed_batch_given_as_text_is_followed(self):
        replies = [raw(PENDING), status("done", "\n## Result\n\n" + json.dumps(DONE))]
        with mock.patch.object(H, "_post", side_effect=replies) as posts:
            result = H.call("delete_metadata", {"projectName": "P", "operations": [], "confirm": "true"})
        self.assertEqual(DONE, result.structured)
        self.assertEqual(2, posts.call_count)

    def test_an_inline_answer_is_returned_unchanged(self):
        with mock.patch.object(H, "_post", return_value=raw(DONE)) as posts:
            result = H.call("delete_metadata", {"projectName": "P", "fqn": "Catalog.C", "confirm": True})
        self.assertEqual(DONE, result.structured)
        self.assertEqual(1, posts.call_count)



def _golden_delete_schema():
    path = os.path.join(os.path.dirname(os.path.dirname(__file__)), "tools_list.golden.json")
    with open(path, encoding="utf-8") as handle:
        golden = json.load(handle)
    tools = golden["tools"] if isinstance(golden, dict) else golden
    return next(tool["outputSchema"] for tool in tools if tool["name"] == "delete_metadata")


class DeleteJobFollowSchemaTest(unittest.TestCase):
    """The followed final answer is held to delete_metadata's output schema, as an inline answer is (no mock)."""

    def setUp(self):
        H._OUTPUT_SCHEMAS = None
        self.addCleanup(setattr, H, "_OUTPUT_SCHEMAS", None)
        self.tools_list = {"result": {"tools": [{"name": "delete_metadata", "outputSchema": _golden_delete_schema()},
                                                {"name": "get_job_status", "outputSchema": None}]}}

    def _follow(self, done):
        replies = [raw(PENDING), status("done", "\n## Result\n\n" + json.dumps(done))]

        def post(method, params):
            return self.tools_list if method == "tools/list" else replies.pop(0)

        with mock.patch.object(H, "_post", side_effect=post):
            return H.call("delete_metadata", {"projectName": "P", "fqn": "Catalog.C", "confirm": True})

    def test_a_followed_answer_that_breaks_the_schema_is_rejected(self):
        with self.assertRaises(AssertionError) as caught:
            self._follow({"success": "not a boolean", "action": "executed"})
        self.assertIn("delete_metadata structuredContent $[\"success\"]", str(caught.exception))

    def test_a_followed_answer_that_meets_the_schema_is_returned_as_a_direct_call_would(self):
        result = self._follow(DONE)
        self.assertEqual(DONE, result.structured)
        self.assertEqual(DONE, result.result["structuredContent"])
        self.assertFalse(result.is_error)

if __name__ == "__main__":
    unittest.main()
