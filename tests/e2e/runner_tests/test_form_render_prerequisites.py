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

    def test_release_and_core_versions_select_the_same_contract(self):
        later = self.harness.is_edt_2027_1_or_later
        for version in ("2027.1.0.609", "2027.1.0", "29.0.0.v202612181030", "2027.2.0", "30.0.0.v202707010000"):
            self.assertTrue(later(version), version)
        for version in ("2026.2.2.21", "28.0.0.v202610211527"):
            self.assertFalse(later(version), version)

    def test_windows_must_capture_whatever_the_refusal_says(self):
        with mock.patch.object(sys, "path", [str(Path(__file__).resolve().parents[1])] + sys.path):
            import tools.test_get_form_screenshot as screenshot
        text = screenshot._RENDER_UNAVAILABLE_SENTINELS[0] + ": " + screenshot._NO_DISPLAY_IMAGE
        refusal = SimpleNamespace(is_error=True, error_text=lambda: text)
        with mock.patch.object(screenshot, "os", SimpleNamespace(name="nt")):
            self.assertFalse(screenshot._virtual_display_refusal(refusal))
        with mock.patch.object(screenshot, "os", SimpleNamespace(name="posix")):
            self.assertTrue(screenshot._virtual_display_refusal(refusal))
