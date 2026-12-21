"""Render prerequisites must distinguish unavailable images from a broken status probe."""

import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock


class FormRenderPrerequisitesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with mock.patch.object(sys, "path", [str(Path(__file__).resolve().parents[1])] + sys.path):
            import harness
            cls.harness = harness

    def status(self, flags):
        result = SimpleNamespace(is_error=False, structured={"formRenderFlags": flags})
        return mock.patch.object(self.harness, "call", return_value=result)

    def test_legacy_reads_startup(self):
        with self.status({"nativeFormLayoutRender": {"atStartup": "on", "requested": "false"},
                          "nativeFormBufferedLayoutRender": {"atStartup": "off"}}):
            self.assertEqual("on", self.harness.native_form_layout_render_mode())
            self.assertEqual("off", self.harness.buffered_form_render_at_startup())

    def test_preferences_require_readable_current_values(self):
        flags = {key: {"atStartup": "on", "current": "off", "overridden": False}
                 for key in ("nativeFormLayoutRender", "nativeFormLayoutCalculation", "nativeFormStandaloneWindow")}
        with self.status(flags):
            self.assertEqual("off", self.harness.native_form_layout_render_mode())
            self.assertIsNone(self.harness.buffered_form_render_at_startup())
            flags["nativeFormLayoutRender"]["current"] = "unknown"
            with self.assertRaises(self.harness.E2EAssertion):
                self.harness.native_form_layout_render_mode()
            del flags["nativeFormStandaloneWindow"]
            with self.assertRaises(self.harness.E2EAssertion):
                self.harness.buffered_form_render_at_startup()
