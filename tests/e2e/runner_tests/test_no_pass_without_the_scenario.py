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
# Those that make a call the stand without an infobase refuses, and those of them that check what the refusal says.
ONLY_REFUSED = tuple(name for names in SCENARIOS.values() for name in names
                     if name != "test_dependent_project_inherits_base_applications")
CHECK_WHAT_IS_SAID = tuple(name for name in ONLY_REFUSED
                           if name not in ("test_duplicate_name_errors_with_hint", "test_preview_then_delete_roundtrip"))
with mock.patch.dict("sys.modules", {"harness": HARNESS}):
    MODULES = {tool: load("edt_mcp_e2e_scenario_" + tool, ("tools", "test_%s.py" % tool)) for tool in SCENARIOS}


class ScenarioReached(Exception):
    """The test went on to a step that only its scenario takes."""


def answer(text="", error=None, **structured):
    result = {"content": [{"type": "text", "text": error or text}], "isError": error is not None}
    if structured or error:
        result["structuredContent"] = dict(structured, success=False, error=error) if error else structured
    return HARNESS.Result({"result": result})


LOOKUP = "the default application lookup did not conclude"
FAILURES = {  # what the plugin answers when something fails on a stand that may have an infobase
    "create_launch_config": "Cannot resolve default application for '%s': the application storage is closed. "
                            "Use get_applications to list available applications.",
    "build_external_objects": "External object build failed: Connection reset during dump. The build needs an associated "
                              "infobase + a resolvable 1C runtime; set one up with create_infobase and, if the infobase "
                              "requires user authentication, set_infobase_credentials (user/password), then retry.",
    "export_configuration_to_file": "The 1C Designer export failed: NullPointerException. Check that an extension named "
                                    "'tests' is installed in this infobase (apply the extension project with "
                                    "update_database first).",
}


class Stand:
    """Answers as the plugin does on a stand without a 1C platform. With `application` an infobase is registered
    and every call succeeds, so a test that takes the refusal branch there fails on the refusal it expects.

    `broken` answers otherwise: "unknown" - the lookup of the default application did not conclude; "lookup" - that
    lookup fails; "fails" - an infobase is registered, and the tools fail with texts that read like refusals;
    "succeeds" - no infobase, and the call of `tool`, the one the test is about, succeeds where it should be
    refused; "mute" - no infobase, and the refusals name nothing and suggest nothing; "vague" - no infobase, and
    the build fails object by object with the infobase hint, but its own error names nothing and it reports a
    committed stamp that no object has; "alone" - the workspace has no dependent project."""

    def __init__(self, application, broken=None, tool=None):
        self.application = application
        self.broken = broken
        self.tool = tool
        self.last = None

    def call(self, tool, arguments):
        self.last = tool
        project = arguments.get("projectName")
        if tool == "get_applications" and self.broken == "lookup":
            return answer(error="get_applications failed: the workspace is not ready")
        if tool == "get_applications" and self.broken == "unknown":
            return answer(success=True, project=project, applications=[{"id": "app", "name": "base", "type": "infobase"}],
                          count=1, defaultApplication="unknown", message=LOOKUP)
        if self.broken == "fails" and tool in FAILURES:
            return answer(error=FAILURES[tool] % project if "%s" in FAILURES[tool] else FAILURES[tool])
        if self.broken == "succeeds" and tool == self.tool:
            return answer("done", success=True)
        if self.broken == "mute" and tool not in ("list_projects", "get_applications"):
            return answer(error="Failed.")
        if self.broken == "vague" and tool == "build_external_objects":
            return answer(error="Build failed.", mutationCommitted=True, results=[
                {"name": arguments.get("objectName") or "ExtProc", "success": False, "error": FAILURES[tool]}])
        if tool == "list_projects":
            rows = "| Name | Natures |\n|---|---|\n| %s | V8ConfigurationNature |\n" % HARNESS.PROJECT
            if self.broken != "alone":
                rows += "| %s | V8ExtensionNature |\n" % HARNESS.TESTS_PROJECT
            return answer(rows)
        if tool == "get_applications":
            if self.application and project != HARNESS.PROJECT:
                raise ScenarioReached
            rows = [{"id": "app", "name": "base", "type": "infobase"}] if self.application else []
            return answer(success=True, project=project, applications=rows, count=len(rows),
                          **({"defaultApplication": "resolved", "defaultApplicationId": "app"} if rows else
                             {"defaultApplication": "none", "message": "No applications found for project"}))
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
            return answer(error="External object dumper is not available: the EDT platform-services plugin or a 1C "
                                "runtime is not registered. Ensure a 1C runtime is installed and an infobase is "
                                "associated (create_infobase), then retry.")
        if tool == "export_configuration_to_file":
            return answer(error="Project '%s' has no default application. Check it with get_applications." % project)
        return answer(error="Project '%s' has no applications (infobases). Create an infobase first and check it "
                            "with get_applications." % project)


def reached(*_args, **_kwargs):
    raise ScenarioReached


def marks(module, name, stand):
    """What shows that `name` went on to its scenario on a stand with an infobase."""
    if name == "test_zero_wait_job_round_trip_builds_every_fixture_object":
        cannot = module._cannot_build_here
        return {"_cannot_build_here": lambda payload: cannot(payload) or reached()}
    if name == "test_zero_wait_single_object_job_records_build_time":
        return {"_epf_erf_artifacts": reached}  # only a build that succeeded lists what it built
    if name.startswith("test_") and module.__name__.endswith("export_configuration_to_file"):
        return {"_assert_published": reached}
    tool = module.__name__[len("edt_mcp_e2e_scenario_"):]
    if tool == "get_applications":
        return {}  # the stand marks the call for the dependent project, which only the scenario makes
    real = module.assert_ok
    return {"assert_ok": lambda result, *args, **kwargs: reached() if stand.last == tool else real(result, *args, **kwargs)}


FAILED = (AssertionError, HARNESS.E2EAssertion)  # how a test fails, by its own assert or by those of the harness


def touched(*_args, **_kwargs):
    raise AssertionError("the fixture changed")


class NoPassWithoutTheScenarioTest(unittest.TestCase):
    def run_all(self, application, expected, broken=None, only=None, fixture=None):
        """Run each test, or those in `only`, against the stand and expect `expected` to be raised."""
        for tool, names in SCENARIOS.items():
            module = MODULES[tool]
            for name in names:
                if only is not None and name not in only:
                    continue
                stand = Stand(application, broken, tool)
                quiet = {attr: fixture or (lambda *args, **kwargs: None)
                         for attr in ("assert_no_diff", "assert_no_diff_rel", "poll_diff_contains_rel")}
                patches = dict(quiet, print=lambda *args, **kwargs: None,
                               **(marks(module, name, stand) if application and not broken else {}))
                with mock.patch.multiple(module, create=True, call=stand.call, rooted=str, **patches):
                    with self.subTest(tool=tool, test=name, broken=broken):
                        with self.assertRaises(expected) as raised:
                            getattr(module, name)()
                        if expected is HARNESS.E2ESkip:
                            self.assertIn("on this stand", str(raised.exception))

    def test_without_an_infobase_each_of_them_is_skipped_with_its_reason(self):
        self.run_all(False, HARNESS.E2ESkip)
        self.run_all(False, HARNESS.E2ESkip, "alone", SCENARIOS["get_applications"])

    def test_with_an_infobase_each_of_them_goes_on_to_its_scenario(self):
        self.run_all(True, ScenarioReached)

    def test_a_failure_where_an_infobase_may_be_is_no_skip(self):
        launch = ("test_create_thin_client_config_happy_path", "test_duplicate_name_errors_with_hint",
                  "test_preview_then_delete_roundtrip")
        for broken in ("unknown", "lookup"):
            self.run_all(False, FAILED, broken, launch + SCENARIOS["build_external_objects"])
        self.run_all(True, FAILED, "fails", launch + SCENARIOS["build_external_objects"]
                     + SCENARIOS["export_configuration_to_file"])

    def test_the_refusal_is_checked_before_the_skip(self):
        self.run_all(False, FAILED, fixture=touched)
        self.run_all(False, FAILED, "succeeds", ONLY_REFUSED)
        self.run_all(False, FAILED, "mute", CHECK_WHAT_IS_SAID)
        self.run_all(False, FAILED, "vague", SCENARIOS["build_external_objects"])


if __name__ == "__main__":
    unittest.main()
