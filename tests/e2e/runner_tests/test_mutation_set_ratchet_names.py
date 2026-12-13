"""Offline coverage of how the mutation-set ratchet reads tool wire names; no live server is contacted."""

import importlib.util
import os
import sys
import tempfile
import unittest
from unittest import mock


E2E_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# Tools whose NAME is a reference to another constant (McpConstants.TOOL_..., QueryValidationJobs.TOOL), not a literal.
NAMED_BY_A_CONSTANT = ("edt_dialog", "get_mcp_history", "get_server_status", "get_tool_guide", "validate_query")


class MutationSetRatchetNamesTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        sys.path.insert(0, E2E_DIR)
        try:
            import harness

            spec = importlib.util.spec_from_file_location(
                "edt_mcp_e2e_mutation_set_ratchet_names", os.path.join(E2E_DIR, "tools", "test_mutation_set_ratchet.py"))
            cls.ratchet = importlib.util.module_from_spec(spec)
            with mock.patch.object(harness, "REGISTRY", []):
                spec.loader.exec_module(cls.ratchet)
            cls.failure = harness.E2EAssertion
        finally:
            sys.path.remove(E2E_DIR)

    def test_a_name_declared_through_another_constant_is_published(self):
        missing = [name for name in NAMED_BY_A_CONSTANT if name not in self.ratchet._published_tools()]
        self.assertEqual([], missing)

    def test_every_classified_mutation_is_found_among_the_published_tools(self):
        self.ratchet.test_every_classified_mutation_is_still_a_published_tool()

    def test_write_detection_follows_the_production_superclasses(self):
        self.ratchet.test_the_ratchet_actually_reads_the_write_tools()

    def test_a_delegated_writer_missing_from_the_set_fails_the_ratchet(self):
        for name in ("dcs", "rename_metadata_object"):
            reduced = frozenset(self.ratchet.MODEL_MUTATION_TOOLS) - {name}
            with mock.patch.object(self.ratchet, "MODEL_MUTATION_TOOLS", reduced):
                with self.assertRaisesRegex(self.failure, name):
                    self.ratchet.test_every_metadata_write_tool_is_a_known_mutation()

    def test_a_writer_named_through_another_constant_is_read_by_its_name(self):
        with tempfile.TemporaryDirectory() as tools:
            self._java(tools, "Names.java", 'static final String WRITER = "constant_writer";')
            self._java(tools, "ConstantWriterTool.java",
                       "public class ConstantWriterTool extends AbstractMetadataWriteTool {\n"
                       "    public static final String NAME = Names.WRITER;\n}")
            with mock.patch.object(self.ratchet, "_TOOLS_DIR", tools):
                self.assertEqual([("constant_writer", "ConstantWriterTool.java")], self.ratchet._write_tools())

    def test_a_name_the_scan_cannot_resolve_fails_instead_of_being_skipped(self):
        with tempfile.TemporaryDirectory() as tools:
            self._java(tools, "LiteralTool.java", 'public static final String NAME = "literal_tool";')
            self._java(tools, "UnresolvedTool.java", "public static final String NAME = Missing.CONSTANT;")
            with mock.patch.object(self.ratchet, "_TOOLS_DIR", tools):
                with self.assertRaisesRegex(self.failure, "UnresolvedTool.java"):
                    self.ratchet._published_tools()

    def test_a_name_the_scan_cannot_read_is_reported_with_why(self):
        with tempfile.TemporaryDirectory() as tools:
            self._java(tools, "TwiceTool.java", 'public static final String NAME = "twice_tool";\n'
                       'static class Inner { static final String NAME = "inner"; }')
            self._java(tools, "UpperTool.java", 'public static final String NAME = "Upper";')
            with mock.patch.object(self.ratchet, "_TOOLS_DIR", tools):
                with self.assertRaises(self.failure) as published:
                    self.ratchet._published_tools()
        self.assertIn("declares NAME 2 times", str(published.exception))
        self.assertIn("UpperTool.java (NAME is 'Upper', not a wire name)", str(published.exception))

    @staticmethod
    def _java(directory, name, body):
        with open(os.path.join(directory, name), "w", encoding="utf-8") as stream:
            stream.write(body + "\n")


if __name__ == "__main__":
    unittest.main()
