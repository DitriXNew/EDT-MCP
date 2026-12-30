# SPDX-License-Identifier: AGPL-3.0-or-later
"""A test that cannot run its scenario without an infobase or a 1C platform is a skip with a reason, not a pass."""
import importlib.util
import os
import unittest
from unittest import mock

E2E_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, os.path.join(E2E_DIR, *path))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


HARNESS = load("edt_mcp_e2e_harness_for_scenarios", ("harness.py",))
SCENARIOS = {
    "create_launch_config": ("test_create_thin_client_config_happy_path", "test_duplicate_name_errors_with_hint"),
    "delete_launch_config": ("test_preview_then_delete_roundtrip",),
    "get_applications": ("test_dependent_project_inherits_base_applications",),
    "infobase_sessions": ("test_real_application_list_preserves_reachability_shape",),
    "build_external_objects": ("test_zero_wait_job_round_trip_builds_every_fixture_object",),
}
with mock.patch.dict("sys.modules", {"harness": HARNESS}):
    MODULES = {tool: load("edt_mcp_e2e_scenario_" + tool, ("tools", "test_%s.py" % tool)) for tool in SCENARIOS}


class ScenarioReached(Exception):
    """The test went on to the call its scenario begins with."""


def answer(text="", error=None, **structured):
    result = {"content": [{"type": "text", "text": error or text}], "isError": error is not None}
    if structured or error:
        result["structuredContent"] = dict(structured, success=False, error=error) if error else structured
    return HARNESS.Result({"result": result})


class Stand:
    """Answers as the plugin does on a stand without a 1C platform; `application` registers an infobase."""

    def __init__(self, application):
        self.application = application

    def call(self, tool, arguments):
        project = arguments.get("projectName")
        if tool == "list_projects":
            return answer("| Name | Natures |\n|---|---|\n| %s | V8ConfigurationNature |\n| %s | V8ExtensionNature |\n"
                          % (HARNESS.PROJECT, HARNESS.TESTS_PROJECT))
        if tool == "get_applications":
            if self.application and project != HARNESS.PROJECT:
                raise ScenarioReached
            rows = [{"id": "app", "name": "base", "type": "infobase"}] if self.application else []
            return answer(success=True, project=project, applications=rows, count=len(rows),
                          **({"defaultApplicationId": "app"} if rows else {}))
        if self.application and (tool != "delete_launch_config" or not arguments.get("confirm")):
            raise ScenarioReached
        if tool == "delete_launch_config":
            return answer(error="Launch configuration not found: '%s'" % arguments["name"])
        if tool == "build_external_objects":
            return answer(error="IExternalObjectDumper is not available: the platform services are not installed")
        return answer(error="Project '%s' has no applications (infobases). Create an infobase first and check it "
                            "with get_applications." % project)


class NoPassWithoutTheScenarioTest(unittest.TestCase):
    def run_all(self, application, outcome):
        for tool, names in SCENARIOS.items():
            module = MODULES[tool]
            quiet = {name: lambda *args, **kwargs: None for name in ("assert_no_diff", "assert_no_diff_rel", "print")}
            with mock.patch.multiple(module, create=True, call=Stand(application).call, rooted=str, **quiet):
                for name in names:
                    with self.subTest(tool=tool, test=name):
                        with self.assertRaises(outcome) as raised:
                            getattr(module, name)()
                        if outcome is HARNESS.E2ESkip:
                            self.assertIn("on this stand", str(raised.exception))

    def test_without_an_infobase_each_of_them_is_skipped_with_its_reason(self):
        self.run_all(False, HARNESS.E2ESkip)

    def test_with_an_infobase_each_of_them_goes_on_to_its_scenario(self):
        self.run_all(True, ScenarioReached)


if __name__ == "__main__":
    unittest.main()
