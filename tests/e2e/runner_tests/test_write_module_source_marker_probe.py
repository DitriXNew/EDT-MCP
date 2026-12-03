"""Offline control-flow tests of the real dependency probe; no EDT or fixture operations."""

import ast
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import Mock


SOURCE = Path(__file__).resolve().parents[1] / "tools" / "test_write_module_source_markers.py"


class ProbeError(AssertionError):
    pass


class DependencySkip(Exception):
    pass


def page(checks, total, offset=0):
    return dict(success=True, checks=[dict(checkId=check) for check in checks],
                total=total, returned=len(checks), offset=offset)


class WriteModuleSourceMarkerProbeTest(unittest.TestCase):
    def setUp(self):
        tree = ast.parse(SOURCE.read_text(encoding="utf-8"))
        probe = next(node for node in tree.body if isinstance(node, ast.FunctionDef)
                     and node.name == "_require_doc_type_check")
        self.call = Mock()
        self.clean = Mock()
        namespace = dict(call=self.call, assert_no_diff=self.clean, assert_ok=Mock(),
                         PROJECT="TestConfiguration", DOC_CHECK="doc-comment-type",
                         E2EAssertion=ProbeError, E2ESkip=DependencySkip)
        exec(compile(ast.Module(body=[probe], type_ignores=[]), str(SOURCE), "exec"), namespace)
        self.probe = namespace[probe.name]

    def responses(self, *pages):
        self.call.side_effect = [SimpleNamespace(structured=value) for value in pages]

    def test_exact_valid_empty_catalog_is_an_absent_dependency(self):
        self.responses(dict(success=True, checks=[], total=0, returned=0, offset=0))
        with self.assertRaisesRegex(DependencySkip, "doc-comment-type"):
            self.probe()
        self.call.assert_called_once_with("project_checks", dict(
            projectName="TestConfiguration", action="list", limit=100, offset=0))
        self.clean.assert_called_once_with()

    def test_exhaustive_nonempty_absence_skips(self):
        self.responses(page(["other"], 2), page(["another"], 2, 1))
        with self.assertRaisesRegex(DependencySkip, "doc-comment-type"):
            self.probe()
        self.assertEqual([0, 1], [item.args[1]["offset"] for item in self.call.call_args_list])
        self.assertEqual(2, self.clean.call_count)

    def test_present_even_if_disabled_runs_assertions(self):
        available = page(["doc-comment-type"], 2, 1)
        available["checks"][0]["enabled"] = False
        self.responses(page(["other"], 2), available)
        self.probe()
        self.assertEqual(2, self.clean.call_count)

    def test_empty_page_with_nonzero_total_is_partial(self):
        for pages in ((page([], 1),), (page(["other"], 2), page([], 2, 1))):
            with self.subTest(pages=pages):
                self.responses(*pages)
                with self.assertRaises(ProbeError):
                    self.probe()

    def test_missing_or_malformed_response_is_an_error(self):
        for response in (None, {}, dict(success=False), dict(success=True, checks=[], total=0),
                         page([""], 1), dict(page([], 0), checks=[{}])):
            with self.subTest(response=response):
                self.responses(response)
                with self.assertRaises(ProbeError):
                    self.probe()

    def test_numeric_counter_types_and_values_must_be_exact(self):
        for key in ("total", "returned", "offset"):
            for value in (None, False, 0.0, "0", -1):
                response = page([], 0)
                response[key] = value
                with self.subTest(key=key, value=value):
                    self.responses(response)
                    with self.assertRaises(ProbeError):
                        self.probe()
        for key in ("returned", "offset"):
            response = page(["other"], 2)
            response[key] = True if key == "returned" else False
            self.responses(response)
            with self.assertRaises(ProbeError):
                self.probe()

    def test_total_changes_and_overfull_pages_are_errors(self):
        for pages in ((page(["other"], 2), page(["another"], 3, 1)), (page(["other"], 0),)):
            self.responses(*pages)
            with self.assertRaises(ProbeError):
                self.probe()

    def test_transport_and_fixture_errors_cannot_become_dependency_skips(self):
        self.call.side_effect = RuntimeError("transport failed")
        with self.assertRaisesRegex(RuntimeError, "transport failed"):
            self.probe()
        self.responses(page([], 0))
        self.clean.side_effect = ProbeError("fixture changed")
        with self.assertRaises(ProbeError):
            self.probe()


if __name__ == "__main__":
    unittest.main()
