"""Mutation checks for the live extension subsystem inventory assertion."""

import importlib.util
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest import mock


ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("scope_harness", ROOT / "harness.py")
HARNESS = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(HARNESS)
SPEC = importlib.util.spec_from_file_location("scope_listing", ROOT / "tools/test_list_subsystems.py")
LISTING = importlib.util.module_from_spec(SPEC)
with mock.patch.dict("sys.modules", {"harness": HARNESS}):
    SPEC.loader.exec_module(LISTING)


class ExtensionScopeListingTest(unittest.TestCase):
    def run_listing(self, rows):
        scope = ("**Extension scope:** This extension's subsystem flags and content counts only. "
                 "For adopted objects, also read the base project '" + HARNESS.PROJECT + "'.")
        disk = ("<name>tests_E2EScope</name><includeInCommandInterface>true</includeInCommandInterface>"
                "<content>Catalog.tests_ExtOnly</content>")

        def answer(tool, args):
            if tool == "list_subsystems":
                return SimpleNamespace(is_error=False, text=scope + "\n\n" + rows)
            self.assertIn(tool, ("create_metadata", "modify_metadata"))
            return SimpleNamespace(is_error=False)

        with mock.patch.dict("sys.modules", {"harness": HARNESS}), \
                mock.patch.object(LISTING, "call", side_effect=answer), \
                mock.patch.object(LISTING, "assert_no_diff"), \
                mock.patch.object(HARNESS, "read_fixture_file", return_value=disk), \
                mock.patch.object(HARNESS, "wait_for_project_ready"), \
                mock.patch.object(HARNESS, "restore_extension_fixture"):
            LISTING.test_extension_scope_list_subsystems()

    def test_scope_sentence_cannot_replace_the_extension_row(self):
        row = "| Subsystem.tests_E2EScope | Scope fixture |  | Yes | 1 | 0 |"
        self.run_listing(row)
        for broken in ("", "No subsystems found.", row.replace("Yes", "No"), row.replace("1", "0")):
            with self.subTest(broken=broken), self.assertRaises(HARNESS.E2EAssertion):
                self.run_listing(broken)
