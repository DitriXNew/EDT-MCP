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
    "build_external_objects": ("test_zero_wait_job_round_trip_builds_every_fixture_object",
                               "test_zero_wait_single_object_job_records_build_time"),
    "export_configuration_to_file": ("test_configuration_dump_lands_as_a_non_empty_cf",
                                     "test_extension_project_dumps_its_extension_as_cfe"),
}
with mock.patch.dict("sys.modules", {"harness": HARNESS}):
    MODULES = {tool: load("edt_mcp_e2e_scenario_" + tool, ("tools", "test_%s.py" % tool)) for tool in SCENARIOS}


class ScenarioReached(Exception):
    """The test went on to a step that only its scenario takes."""


def answer(text="", error=None, **structured):
    result = {"content": [{"type": "text", "text": error or text}], "isError": error is not None}
    if structured or error:
        result["structuredContent"] = dict(structured, success=False, error=error) if error else structured
    return HARNESS.Result({"result": result})


class Stand:
    """Answers as the plugin does on a stand without a 1C platform. With `application` an infobase is registered
    and every call succeeds, so a test that takes the refusal branch there fails on the refusal it expects."""

    def __init__(self, application):
        self.application = application
        self.last = None

    def call(self, tool, arguments):
        self.last = tool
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
        if self.application:
            if tool == "infobase_sessions" and arguments.get("applicationId"):
                raise ScenarioReached
            if tool == "build_external_objects" and arguments.get("objectName"):
                name = arguments["objectName"]
                with open(os.path.join(arguments["outputDir"], name + ".epf"), "wb") as built:
                    built.write(b"epf")
                return answer(success=True, built=1, failed=0, stampExportState="DRAINED", mutationCommitted=True,
                              results=[{"name": name, "path": arguments["outputDir"] + "/" + name + ".epf",
                                        "success": True, "buildTimeRecorded": True}])
            return answer("done", success=True)
        if tool == "delete_launch_config":
            return answer(error="Launch configuration not found: '%s'" % arguments["name"])
        if tool == "build_external_objects":
            return answer(error="IExternalObjectDumper is not available: the platform services are not installed")
        if tool == "export_configuration_to_file":
            return answer(error="Project '%s' has no default application. Check it with get_applications." % project)
        return answer(error="Project '%s' has no applications (infobases). Create an infobase first and check it "
                            "with get_applications." % project)


def reached(*_args, **_kwargs):
    raise ScenarioReached


def marks(module, name, stand):
    """What shows that `name` went on to its scenario on a stand with an infobase."""
    if name == "test_zero_wait_job_round_trip_builds_every_fixture_object":
        absent = module._precondition_absent
        return {"_precondition_absent": lambda payload: absent(payload) or reached()}
    if name == "test_zero_wait_single_object_job_records_build_time":
        return {"_epf_erf_artifacts": lambda folder: [os.path.join(folder, name) for name in os.listdir(folder)]}
    if name.startswith("test_") and module.__name__.endswith("export_configuration_to_file"):
        return {"_assert_published": lambda *args: None, "assert_contains": lambda *args, **kwargs: None}
    tool = module.__name__[len("edt_mcp_e2e_scenario_"):]
    if tool == "get_applications":
        return {}  # the stand marks the call for the dependent project, which only the scenario makes
    real = module.assert_ok
    return {"assert_ok": lambda result, *args, **kwargs: reached() if stand.last == tool else real(result, *args, **kwargs)}


class NoPassWithoutTheScenarioTest(unittest.TestCase):
    def run_all(self, application):
        for tool, names in SCENARIOS.items():
            module = MODULES[tool]
            for name in names:
                stand = Stand(application)
                quiet = {attr: lambda *args, **kwargs: None
                         for attr in ("assert_no_diff", "assert_no_diff_rel", "print", "poll_diff_contains_rel")}
                patches = dict(quiet, **(marks(module, name, stand) if application else {}))
                with mock.patch.multiple(module, create=True, call=stand.call, rooted=str, **patches):
                    with self.subTest(tool=tool, test=name):
                        if application:
                            try:
                                getattr(module, name)()
                            except ScenarioReached:
                                pass
                        else:
                            with self.assertRaises(HARNESS.E2ESkip) as raised:
                                getattr(module, name)()
                            self.assertIn("on this stand", str(raised.exception))

    def test_without_an_infobase_each_of_them_is_skipped_with_its_reason(self):
        self.run_all(False)

    def test_with_an_infobase_each_of_them_goes_on_to_its_scenario(self):
        self.run_all(True)


if __name__ == "__main__":
    unittest.main()
