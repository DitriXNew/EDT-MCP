"""The documented tool inventory follows the sections that the registrar actually publishes."""

import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from docs import validate_agent_skills as validator


class ToolCatalogueTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.registrar = self.root / "BuiltInToolRegistrar.java"
        self.section = self.root / "ProjectToolCatalogue.java"
        self.registrar.write_text("ProjectToolCatalogue.appendTo(catalogue);", encoding="utf-8")
        self.section.write_text(
            "// catalogue.add(new RemovedTool());\ncatalogue.add(\n new ListProjectsTool());", encoding="utf-8"
        )
        (self.root / "ListProjectsTool.java").write_text(
            'public static final String NAME = "list_projects";', encoding="utf-8"
        )
        self.errors = []

    def names(self):
        with patch.multiple(validator, ROOT=self.root, REGISTRAR=self.registrar, SERVER_SOURCE=self.root):
            return validator.registered_tool_names(self.errors)

    def test_reads_sections_including_multiline_entries_and_ignores_comments(self):
        self.assertEqual({"list_projects"}, self.names())
        self.assertEqual([], self.errors)

    def test_repeated_section_cannot_register_the_same_tool_twice(self):
        self.registrar.write_text("ProjectToolCatalogue.appendTo(catalogue);\n" * 2, encoding="utf-8")
        self.names()
        self.assertIn("duplicate registered name list_projects", " ".join(self.errors))

    def test_disconnected_and_missing_sections_are_reported(self):
        self.registrar.write_text("OtherToolCatalogue.appendTo(catalogue);", encoding="utf-8")
        self.assertFalse(self.names())
        self.assertIn("section missing from BuiltInToolRegistrar", " ".join(self.errors))
        self.assertIn("missing tool catalogue", " ".join(self.errors))
