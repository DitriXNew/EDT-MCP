"""Owner-job FrontMatter and export consumers wait for the complete domain result."""
import importlib.util
import json
import os
import tempfile
import unittest
from unittest import mock

SPEC = importlib.util.spec_from_file_location(
    "export_job_harness", os.path.join(os.path.dirname(os.path.dirname(__file__)), "harness.py"))
H = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(H)
ID = "export-job-test-id"
PENDING = H._text_result("---\ntool: export_configuration_to_xml\nstatus: running\njobId: " + ID + "\n---\n")
SUCCESS = "---\ntool: export_configuration_to_xml\nstatus: success\n---\n# Configuration exported to XML files"


def status(state, tail="", identity=ID):
    return H._text_result("# Background job: %s\n\n| jobId | %s |\n%s" % (state, identity, tail))


class ExportJobHelperTest(unittest.TestCase):
    def test_front_matter_is_polled_to_exact_domain_result(self):
        with mock.patch.object(H, "call", side_effect=[PENDING, status("running"),
                               status("done", "\n## Result\n\n" + SUCCESS)]) as calls:
            result = H.export_call({"projectName": "P", "outputPath": "out"})
        self.assertFalse(result.is_error)
        self.assertEqual(SUCCESS, result.text)
        self.assertEqual(["export_configuration_to_xml", "get_job_status", "get_job_status"],
                         [item.args[0] for item in calls.call_args_list])
        self.assertEqual(ID, calls.call_args_list[-1].args[1]["jobId"])
        self.assertTrue(H.export_output_settled("out"))

    def test_done_domain_error_does_not_turn_into_success(self):
        error = '{"success":false,"error":"root missing","mutationOutcomeUnknown":true}'
        with mock.patch.object(H, "call", return_value=status("done", "\n## Result\n\n" + error)):
            result = H.follow_pending(PENDING)
        self.assertTrue(result.is_error)
        self.assertEqual(error, result.text)

    def test_inline_is_returned_unchanged(self):
        inline = H._text_result(SUCCESS)
        with mock.patch.object(H, "call") as calls:
            self.assertIs(inline, H.follow_pending(inline))
        calls.assert_not_called()

    def test_unfinished_owner_aborts_and_preserves_its_output(self):
        with mock.patch.object(H, "call", side_effect=[PENDING, status("running")]), \
                mock.patch.object(H, "CALL_TIMEOUT", 0):
            with self.assertRaises(H.E2ECallTimeout):
                H.export_call({"outputPath": "unresolved"})
        self.assertFalse(H.export_output_settled("unresolved"))

    def test_a_rooted_output_is_preserved_under_its_local_folder(self):
        with tempfile.TemporaryDirectory() as scratch, \
                mock.patch.dict(os.environ, {H.ALLOWED_ROOTS_ENV: "scratch=" + scratch}), \
                mock.patch.object(H, "call", side_effect=[PENDING, status("running")]), \
                mock.patch.object(H, "CALL_TIMEOUT", 0):
            local = os.path.join(scratch, "dump")
            with self.assertRaises(H.E2ECallTimeout):
                H.export_call({"outputPath": H.rooted(local)})
            self.assertFalse(H.export_output_settled(local), "cleanup must keep the unsettled folder")
            self.assertFalse(H.export_output_settled("scratch/dump"))

    def test_wrong_poll_identity_aborts(self):
        with mock.patch.object(H, "call", return_value=status("done", "\n## Result\n\n" + SUCCESS, "wrong")):
            with self.assertRaises(H.E2ECallTimeout):
                H.follow_pending(PENDING)

    def test_unknown_terminal_export_aborts_and_preserves_output(self):
        error = '{"success":false,"error":"export unobservable","mutationOutcomeUnknown":true}'
        failed = H.Result({"result": {"content": [{"type": "text", "text": "export unobservable"}], "isError": True,
                                      "structuredContent": dict(json.loads(error), jobId=ID, job={"status": "failed"})}})
        for responses in ([H._text_result(error, is_error=True)], [PENDING, failed],
                          [PENDING, status("done", "\n## Result\n\n" + error)]):
            with self.subTest(responses=responses), mock.patch.object(H, "call", side_effect=responses):
                with self.assertRaises(H.E2ECallTimeout):
                    H.export_call({"outputPath": "unknown-terminal"})
                self.assertFalse(H.export_output_settled("unknown-terminal"))

    def test_all_export_consumers_follow_pending(self):
        tools = os.path.join(os.path.dirname(os.path.dirname(__file__)), "tools")
        raw = []
        for name in sorted(os.listdir(tools)):
            if name.endswith(".py") and name != "test_export_configuration_to_xml.py":
                with open(os.path.join(tools, name), encoding="utf-8") as stream:
                    if 'call("export_configuration_to_xml"' in stream.read():
                        raw.append(name)
        self.assertEqual([], raw)
