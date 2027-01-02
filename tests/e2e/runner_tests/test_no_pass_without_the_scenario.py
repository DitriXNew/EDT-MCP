# SPDX-License-Identifier: AGPL-3.0-or-later
"""A test that cannot run its scenario without an infobase or a 1C platform is a skip with a reason, not a pass."""
import importlib.util
import itertools
import json
import os
import re
import tempfile
import time
import unittest
import uuid
from unittest import mock

E2E_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, os.path.join(E2E_DIR, *path))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


HARNESS = load("edt_mcp_e2e_harness_for_scenarios", ("harness.py",))
PROJECT, EXTENSION = HARNESS.PROJECT, HARNESS.TESTS_PROJECT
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
CHECKED, STAMPED = "fixture checked", "stamp seen in the fixture"
# The checks of what a tool produced that a test makes with no call: a dump's report and file, the built files.
CHECKS = {"_assert_published": "dump checked", "_epf_erf_artifacts": "output listed"}
# What each of them does when it runs its scenario, from the first step that only the scenario takes to the last.
# A test that returns or skips anywhere before the end leaves another story.
STORY = {
    "test_create_thin_client_config_happy_path": ["created", "listed", CHECKED, "deleted"],
    "test_duplicate_name_errors_with_hint": ["created", "duplicate refused", CHECKED, "deleted"],
    "test_preview_then_delete_roundtrip": ["created", "previewed", "listed", CHECKED, "deleted", "listed", CHECKED],
    "test_dependent_project_inherits_base_applications": ["inherited", CHECKED],
    "test_real_application_list_preserves_reachability_shape": ["sessions listed", CHECKED],
    "test_zero_wait_job_round_trip_builds_every_fixture_object": [
        "built ExtProc, ExtReport", "job polled", "output listed", CHECKED],
    "test_zero_wait_single_object_job_records_build_time": [
        "built and stamped ExtProc", "job polled", "output listed", STAMPED],
    "test_configuration_dump_lands_as_a_non_empty_cf": ["dumped the configuration", "dump checked", CHECKED],
    "test_extension_project_dumps_its_extension_as_cfe": ["dumped the extension", "dump checked", CHECKED],
}
LAUNCH = SCENARIOS["create_launch_config"] + SCENARIOS["delete_launch_config"]
WORK = SCENARIOS["build_external_objects"] + SCENARIOS["export_configuration_to_file"]
# Those that check what the refusal of a stand without an infobase says.
CHECK_WHAT_IS_SAID = ("test_create_thin_client_config_happy_path",) + SCENARIOS["infobase_sessions"] + WORK
with mock.patch.dict("sys.modules", {"harness": HARNESS}):
    MODULES = {tool: load("edt_mcp_e2e_scenario_" + tool, ("tools", "test_%s.py" % tool)) for tool in SCENARIOS}


class ScenarioReached(Exception):
    """The test ran its scenario to the end."""


# How the server delivers what a tool returns (ToolResponses, ToolCallResult).
SKILL = {"get_applications": "edt-run-and-debug", "infobase_sessions": "edt-run-and-debug",
         "list_configurations": "edt-run-and-debug", "list_projects": "edt-work-through-tools",
         "get_job_status": "edt-long-operations"}


def said(payload):
    """A JSON tool's answer: the payload, and a digest of it as the text. A success carries no isError."""
    count = next((" - %s: %d" % (key, len(value)) for key, value in payload.items() if isinstance(value, list)), "")
    text = "OK%s - keys: %s" % (count, ", ".join(payload))
    return HARNESS.Result({"result": {"content": [{"type": "text", "text": text}], "structuredContent": payload}})


def refused(tool, error, **facts):
    """Any tool's error: the payload, and the message with the pointers to the tool's guide and skill as the text."""
    text = '%s For full parameters and examples, call get_tool_guide("%s").' % (error, tool)
    if tool in SKILL:
        text += " Skill: skill://%s/SKILL.md." % SKILL[tool]
    return HARNESS.Result({"result": {"content": [{"type": "text", "text": text}], "isError": True,
                                      "structuredContent": dict({"success": False, "error": error}, **facts)}})


def page(tool, text):
    """A Markdown tool's answer: the page as an embedded resource, and no payload."""
    return HARNESS.Result({"result": {"content": [{"type": "resource", "resource": {
        "uri": "embedded://%s.md" % tool, "mimeType": "text/markdown", "text": text}}]}})


def instant(seconds):
    """A moment as the plugin prints it, to the millisecond."""
    millis = int(seconds * 1000)
    return "%s%sZ" % (time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime(millis // 1000)),
                      ".%03d" % (millis % 1000) if millis % 1000 else "")


def escaped(text):
    """Text as the plugin writes it into Markdown."""
    return re.sub(r"([\\*_`\[\]<>])", r"\\\1", text)


def elapsed(millis):
    """A duration as a job's page prints it."""
    return "%d ms" % millis if millis < 1000 else "%d.%03d s" % divmod(millis, 1000)


def located(shown):
    """The file or folder the plugin has for a root form: the folder the root is declared with, and the rest."""
    root, _, rest = shown.partition("/")
    folders = dict(entry.split("=", 1) for entry in os.environ[HARNESS.ALLOWED_ROOTS_ENV].split(";"))
    return os.path.normpath(os.path.join(folders[root], *rest.split("/")))


def journal(line, *paths, scrubbed=True):
    """A line of a job's journal as a page shows it. The journal has the paths as they are, and a page escapes the
    line for Markdown. get_job_status then replaces a path by its root form, and that replacement reads the "\\"
    of an escape as a separator; cancel_job replaces nothing."""
    if not scrubbed:
        for path in paths:
            line = line.replace(path, located(path))
        return escaped(line)
    line = escaped(line)
    for path in paths:
        line = line.replace(escaped(path), escaped(path).replace("\\", "/"))
    return line


def late(read, project):
    """How the plugin names a read of EDT's application registry that ran out of its 30 s."""
    return ("the EDT %s for project '%s' did not finish within 30s and may still be running, so it may yet change "
            "EDT's stored state; an immediate retry queues behind the same wedge, and if it keeps expiring EDT has "
            "to be restarted" % (read, project))


def configuration(project):
    """(uuid, name) of the configuration the fixture project holds."""
    folder = HARNESS.PROJECT_DIR if project == PROJECT else os.path.join(
        HARNESS.REPO_ROOT, *HARNESS.TESTS_PROJECT_REL.split("/"))
    with open(os.path.join(folder, "src", "Configuration", "Configuration.mdo"), encoding="utf-8") as source:
        return re.search(r'uuid="([0-9a-fA-F-]{36})".*?<name>([^<]+)</name>', source.read(), re.DOTALL).groups()


CLIENT = "com._1c.g5.v8.dt.launching.core.RuntimeClient"
OBJECTS = {"ExtProc": "ExtProc.epf", "ExtReport": "ExtReport.erf"}  # the ExternalObjects fixture, and what each builds
ACCEPTED = ("Accepted external object build. Poll get_job_status until terminal; per-call wait expiry does not cancel "
            "the build. Before commit, cancel_job can prevent the build; after commit cancel_job returns "
            "alreadyCommitted and the job reports only after the native build has ended.")
SESSION = {"sessionId": "22222222-2222-2222-2222-222222222222", "sessionNumber": 42, "applicationKind": "1CV8C",
           "userName": "User", "host": "desk", "startedAt": "2026-01-01T10:02:00",
           "lastActiveAt": "2026-01-01T10:03:00", "applicationKindIsDesigner": False}  # a thin client, as ibcmd has it
PENDING = ("**Pending:** the export continues in background job `%s`. Poll it with `get_job_status` using "
           '`jobId="%s"`; do not call export_configuration_to_file again for this file.\n\n')
BUSY = ("Project '%s' or outputDir '%s' is owned by an active project job. Poll get_job_status with this jobId; no "
        "second build was started.")
LASTS, BUDGET = 100, 1800  # seconds: a job that outlasts the longest wait of a call, 45; the budget of a build
NOT_STARTED = ("EDT did not start build_external_objects: the build owner budget of %d ms (including queue and "
               "project resolution) expired before the build. Nothing ran. Retrying is safe, even for a tool that "
               "writes." % (BUDGET * 1000))
CANCEL_REQUESTED = "Cancellation requested before the owning tool handed the work over."
NOT_HANDED_OVER = "The job was cancelled before its owning tool handed the work over."
PREVIEW = ("# Background job cancellation: preview\n\nNo change was made. This would request cancellation of job "
           "`%s`, owned by `%s`, while its current state is `%s`.\n\nRe-call cancel_job with the same jobId and "
           "confirm=true to act.\n\n")
HINT = (" The build needs an associated infobase + a resolvable 1C runtime; set one up with create_infobase and, if "
        "the infobase requires user authentication, set_infobase_credentials (user/password), then retry.")


class Stand:
    """Answers as the plugin does, field by field, on a stand without a 1C platform and without an infobase. With
    `application` a platform is installed and an infobase of the fixture project is registered, in step with it.
    The infobase a stand lists is a file infobase, or with `server` that of a standalone server with one client
    session, which EDT lists under the id "ServerApplication.<name>". The stand keeps what a stand keeps, launch
    configurations and jobs, and tells in `story` which steps of a scenario it has seen. Its clock is the real
    one plus every wait that ran out: a call or a look that waited for a job in vain has taken that long.

    `broken` is a stand where something else is wrong. Eleven are states the plugin has these very answers for:
    "unknown" - an infobase is registered, and EDT's lookup of the default application runs out of time;
    "lookup" - so does the read of the applications; "fails" - each tool fails with a text that reads like a
    refusal: the lookups of the launch and build tools run out of time, the Designer fails the dump; "inline" -
    the build ends before the first look at its job does; "alone" - the workspace has no extension project;
    "slow" - a dump outlasts the wait of its call, and a job is still running at the first look at it; "stale" -
    the infobase is behind the project, and a dump is refused until it is allowed out of date; "busy" - another
    job owns the project when the build is asked for, and is cancelled while the test waits for it; "failed"
    and "cancelled" - the job a build or a dump went to ends so: the build is not started within its budget, the
    Designer fails the dump, or the job is cancelled before it hands the work over; "hung" - that job outlasts
    the patience of a test: the dump is still in the Designer, which has 30 minutes for it, and the build has not
    had its turn.

    Three are answers the plugin does not give: "succeeds" - no infobase is listed, yet `tool`, the one the test is
    about, works as with one, and a delete finds a launch configuration that nobody created; "mute" - every refusal
    is a bare "Failed."; "vague" - the build fails object by object with the infobase hint, but its own error is
    a bare "Build failed." and it says mutationCommitted although no object was stamped."""

    def __init__(self, application, broken=None, tool=None, server=False):
        self.application = application
        self.broken = broken
        self.tool = tool
        self.server = server
        self.infobase = {"id": "ServerApplication." + PROJECT if server else str(uuid.uuid4()),
                         "name": PROJECT, "type": "com.e1c.g5.dt.applications.type."
                         + ("wst-server" if server else "infobase"),
                         "updateState": "UPDATED", "updateStateDescription": "Up to date"}
        if broken == "stale":
            self.infobase.update(updateState="INCREMENTAL_UPDATE_REQUIRED",
                                 updateStateDescription="Incremental update required")
        self.configurations = {}
        self.jobs = {}
        self.waited = 0
        self.story = []

    def call(self, tool, arguments):
        if self.broken == "mute" and tool not in ("list_projects", "get_applications"):
            return refused(tool, "Failed.")
        return getattr(self, tool)(arguments)

    def now(self):
        return time.time() + self.waited

    def works(self, tool):
        return self.application or (self.broken == "succeeds" and tool == self.tool)

    def list_projects(self, arguments):
        rows = [("ExternalObjects", "No", "V8ExternalObjectsNature"), (PROJECT, "Yes", "V8ConfigurationNature")]
        if self.broken != "alone":
            rows.append((EXTENSION, "Yes", "V8ExtensionNature"))
        return page("list_projects", "## Workspace Projects\n\n**Total:** %d projects\n\n"
                                     "| Name | State | Open | EDT Project | Natures | Reason |\n"
                                     "|------|-------|------|-------------|--------|--------|\n%s"
                    % (len(rows), "".join("| %s | ready | Yes | %s | xtextNature, %s |  |\n" % row for row in rows)))

    def get_applications(self, arguments):
        project = arguments["projectName"]
        if self.broken == "lookup":
            return refused("get_applications", "Error getting applications: %s. This says nothing about whether "
                                               "project '%s' has applications \u2014 retry once EDT is responsive."
                           % (late("application list", project), project))
        if not (self.application or self.broken == "unknown"):
            return said({"success": True, "project": project, "applications": [], "count": 0,
                         "defaultApplication": "none", "message": "No applications found for project"})
        answer = {"success": True, "project": project, "applications": [dict(self.infobase)], "count": 1}
        if self.broken == "unknown":
            answer.update(defaultApplication="unknown",
                          message="The default application is UNKNOWN: %s. The applications above were read "
                                  "successfully." % late("default-application lookup", PROJECT))
        else:
            answer.update(defaultApplication="resolved", defaultApplicationId=self.infobase["id"])
        if project != PROJECT:  # a dependent project has none of its own and shows those of its base, as theirs
            answer["inheritedFromProject"] = PROJECT
            self.story.append("inherited")
        return said(answer)

    def create_launch_config(self, arguments):
        project, name = arguments["projectName"], arguments["name"]
        if self.broken in ("unknown", "lookup", "fails"):
            return refused("create_launch_config", "Cannot resolve default application for '%s': %s. This does not "
                                                   "mean the project has no applications \u2014 use get_applications "
                                                   "to list them, or pass applicationId explicitly."
                           % (project, late("default-application lookup", project)))
        if not self.works("create_launch_config"):
            return refused("create_launch_config", "Project '%s' has no applications (infobases). Create an infobase "
                                                   "first (Window -> Preferences -> EDT -> Applications or the 1C "
                                                   "Administrator console), then retry. Use get_applications to "
                                                   "check available applications." % project)
        if name in self.configurations:
            self.story.append("duplicate refused")
            return refused("create_launch_config", "A launch configuration named '%s' already exists. Use "
                                                   "list_configurations to see existing configs, or omit 'name' to "
                                                   "auto-generate a unique name." % name)
        self.configurations[name] = project
        self.story.append("created")
        return said({"success": True, "action": "created", "name": name, "project": project, "clientType": "thin",
                     "applicationId": self.infobase["id"], "type": CLIENT,
                     "message": "Created '%s' (Thin Client) for project '%s'. Use launch or run_yaxunit_tests with "
                                "launchConfigurationName='%s' to launch it." % (name, project, name)})

    def delete_launch_config(self, arguments):
        name = arguments["name"]
        found = self.broken == "succeeds" and self.tool == "delete_launch_config"
        if name not in self.configurations and not found:
            return refused("delete_launch_config", "Launch configuration not found: '%s'. Use list_configurations to "
                                                   "see available configurations." % name)
        project = self.configurations.get(name, PROJECT)
        if not arguments.get("confirm"):
            self.story.append("previewed")
            return said({"success": True, "action": "preview", "confirmationRequired": True, "name": name,
                         "project": project, "type": CLIENT,
                         "message": "PREVIEW: this would delete launch configuration '%s' (project: %s). Re-call "
                                    "with confirm=true to apply it." % (name, project)})
        self.configurations.pop(name, None)
        self.story.append("deleted")
        return said({"success": True, "action": "deleted", "name": name, "project": project, "type": CLIENT,
                     "message": "Launch configuration '%s' deleted." % name})

    def list_configurations(self, arguments):
        rows = [{"name": name, "type": CLIENT, "attach": False, "applicationId": self.infobase["id"],
                 "project": project, "running": False}
                for name, project in self.configurations.items() if arguments.get("projectName") in (None, project)]
        self.story.append("listed")
        return said({"success": True, "configurations": rows, "count": len(rows)})

    def infobase_sessions(self, arguments):
        project = arguments["projectName"]
        if not (arguments.get("applicationId") or self.works("infobase_sessions")):
            return refused("infobase_sessions", "Project '%s' has no default application. Use get_applications to "
                                                "choose a standalone-server application." % project)
        application = arguments.get("applicationId") or self.infobase["id"]
        answer = {"success": True, "action": "list", "project": project, "applicationId": application}
        self.story.append("sessions listed")
        if self.server:
            return said(dict(answer, reachable=True, sessions=[dict(SESSION)], count=1,
                             message="Read 1 infobase session(s)."))
        # ibcmd lists the sessions of a standalone server, not of a file infobase
        return said(dict(answer, reachable=False,
                         unreachableReason="Application '%s' is not a standalone-server (wst-server) application; "
                                           "ibcmd sessions cannot be inspected for this application type."
                                           % application,
                         message="Sessions could not be inspected; this is not proof that the infobase has no "
                                 "sessions."))

    def build_external_objects(self, arguments):
        shown = arguments["outputDir"]  # the folder in root form, which is how every answer prints it
        names = [arguments["objectName"]] if arguments.get("objectName") else sorted(OBJECTS)
        facts = {"project": arguments["projectName"], "outputDir": shown, "built": 0, "failed": 0, "results": []}
        if self.broken == "fails":
            error = ("External object build failed: The default application of project '%s' could not be determined "
                     "(%s), so its infobase lock and a standalone_server stop hold could not be checked. Nothing was "
                     "built. Retry once EDT is responsive, or check the project's applications with "
                     "get_applications.%s Not attempted after the failure: [%s]."
                     % (PROJECT, late("default-application lookup", PROJECT), HINT, ", ".join(names)))
            return self.job(names, shown, dict({"success": False, "error": error}, **facts, notBuilt=names,
                                               outsideWorkspace=True))
        if self.broken == "vague":
            failed = [{"name": name, "success": False, "error": "no developing infobase" + HINT, "durationMs": 0}
                      for name in names]
            return self.job(names, shown, dict({"success": False, "error": "Build failed.", "mutationCommitted": True},
                                               **dict(facts, failed=len(failed), results=failed),
                                               outsideWorkspace=True))
        if not self.works("build_external_objects"):
            return refused("build_external_objects",
                           "External object dumper is not available: the EDT platform-services plugin or a 1C "
                           "runtime is not registered. Ensure a 1C runtime is installed and an infobase is "
                           "associated (create_infobase), then retry.")
        if self.broken == "busy" and not self.jobs:
            other = self.start("build_external_objects", [ACCEPTED], lambda: ("cancelled", None, []), LASTS)
            return refused("build_external_objects", BUSY % (arguments["projectName"], shown), jobId=other["jobId"])
        if self.broken in ("failed", "cancelled", "hung"):  # the build waits for its turn, and does not get it
            end = ("cancelled", None, []) if self.broken == "cancelled" else ("failed", NOT_STARTED, [])
            return self.accepted(self.start("build_external_objects", [ACCEPTED], lambda: end,
                                            LASTS if self.broken == "cancelled" else BUDGET))
        stamp = arguments.get("recordBuildTime") is not False
        return self.job(names, shown, lambda: self.build(names, shown, facts, stamp))

    def build(self, names, shown, facts, stamp):
        """The native build, made when its job gets to it: the files, and the answer with its times."""
        started, built = self.now(), []
        for name in names:
            began, path = self.now(), os.path.join(HARNESS.unrooted(shown), OBJECTS[name])
            with open(path, "wb") as output:
                output.write(name.encode("utf-16-le"))
            os.utime(path, (self.now(), self.now()))
            built.append(dict({"name": name}, **({"buildTimeRecorded": True} if stamp else {}), success=True,
                              path="%s/%s" % (shown, OBJECTS[name]), durationMs=int((self.now() - began) * 1000)))
        self.story.append(("built and stamped " if stamp else "built ") + ", ".join(names))
        # A committed stamp is the only thing that adds stampExportState, and only a failure says mutationCommitted.
        return dict({"success": True}, **dict(facts, built=len(built), results=built),
                    outsideWorkspace=True, **({"stampExportState": "DRAINED"} if stamp else {}),
                    message="Built %d external object(s) to %s in %d ms (built at %s)."
                            % (len(built), shown, int((self.now() - started) * 1000), instant(self.now())))

    def job(self, names, shown, result):
        """The build went to the native job: a zero wait finds it running, and get_job_status gives its end.
        `result` is the answer of the build, or makes it."""
        def made():
            return result() if callable(result) else result
        if self.broken == "inline":
            return said(made())
        work = ["Resolving the external-object project, the dumper and the objects to build.",
                "Building %d external object(s) to %s." % (len(names), shown)]
        return self.accepted(self.start("build_external_objects", [ACCEPTED],
                                        lambda: ("done", json.dumps(made()), work),
                                        LASTS if self.broken == "slow" else 0, "job polled", shown))

    def accepted(self, job):
        """What a zero wait finds of a build that went to a job: the job has only been accepted."""
        return said({"success": True, "jobId": job["jobId"], "status": "running",
                     "message": ACCEPTED + "\n\n" + self.status(job)})

    def start(self, tool, lines, end, lasts=0, step=None, *paths):
        """A background job of `tool` with the lines its journal has from its start. It ends `lasts` seconds
        later, or never: `end` gives how, with what, and the lines that adds; the look that finds it ended tells
        `step`. The lines name `paths`."""
        job = {"jobId": str(uuid.uuid4()), "tool": tool, "started": self.now(), "state": "running", "end": end,
               "lasts": lasts, "step": step, "paths": paths}
        job["lines"] = [(job["started"], line) for line in lines]
        self.jobs[job["jobId"]] = job
        return job

    def look(self, job, wait):
        """A look at a job that waits up to `wait` seconds for its end."""
        if job["state"] != "running":
            return
        left = None if job["lasts"] is None else job["started"] + job["lasts"] - self.now()
        if left is None or left > wait:
            self.waited += wait
            return
        self.waited += max(left, 0)
        job["state"], job["result"], more = job["end"]()
        job["ended"] = self.now()
        # The journal also tells why a job failed, and that its cancellation was asked for.
        more = more + {"failed": ["Failed: %s" % job["result"]], "cancelled": [CANCEL_REQUESTED]}.get(job["state"], [])
        job["lines"] += [(job["ended"], line) for line in more]
        if job["step"]:
            self.story.append(job["step"])

    def status(self, job, scrubbed=True):
        """The page of a job: what it is, its journal and, once it has ended, how."""
        state, ended = job["state"], job.get("ended")
        rows = [("jobId", job["jobId"]), ("owningTool", job["tool"]), ("status", state),
                ("elapsed", elapsed(int(((ended or self.now()) - job["started"]) * 1000))),
                ("startedAt", instant(job["started"]))] + ([("completedAt", instant(ended))] if ended else [])
        end = {"done": "\n## Result\n\n%s" % job.get("result"),
               "cancelled": "\n## Cancellation\n\n" + NOT_HANDED_OVER}.get(state, "")
        return ("# Background job: %s\n\n| Field | Value |\n| --- | --- |\n%s\n## Progress\n\n%s%s"
                % (state, "".join("| %s | %s |\n" % row for row in rows),
                   "".join("- `%s` \u2014 %s\n" % (instant(at), journal(line, *job["paths"], scrubbed=scrubbed))
                           for at, line in job["lines"]), end))

    def get_job_status(self, arguments):
        job = self.jobs[arguments["jobId"]]
        self.look(job, arguments.get("waitSeconds", 5))
        if job["state"] == "failed":  # a failed job is answered as an error, with what the page would tell
            return refused("get_job_status", job["result"], jobId=job["jobId"], job={
                "owningTool": job["tool"], "status": "failed",
                "elapsed": elapsed(int((job["ended"] - job["started"]) * 1000)),
                "progress": [{"at": instant(at), "message": line} for at, line in job["lines"]]})
        return page("get_job_status", self.status(job))

    def cancel_job(self, arguments):
        """A cancel that is not confirmed changes nothing and shows the job, its paths as they are. No test
        confirms one, or asks it of a job that has ended."""
        job = self.jobs[arguments["jobId"]]
        if arguments.get("confirm") or job["state"] != "running":
            raise NotImplementedError("the stand answers only the preview of a cancel, and of a running job")
        return page("cancel_job", PREVIEW % (job["jobId"], job["tool"], job["state"]) + self.status(job, False))

    def export_configuration_to_file(self, arguments):
        tool, shown = "export_configuration_to_file", arguments["outputFile"]
        identity, name = configuration(arguments["projectName"])
        extension = name if arguments["projectName"] == EXTENSION else None
        advice = (" Check that an extension named '%s' is installed in this infobase (apply the extension project "
                  "with update_database first)." % extension) if extension else ""
        failure = ("The 1C Designer export failed: Designer agent interaction error.%s Nothing was written to %s."
                   % (advice, shown))
        if self.broken == "fails":
            return refused(tool, failure)
        if not self.works(tool):
            return refused(tool, "Project '%s' has no default application. Pass applicationId (get_applications "
                                 "lists them), or create an infobase with create_infobase. Nothing was exported."
                           % PROJECT)  # the application is that of the configuration project, for an extension too
        what = "extension '%s'" % extension if extension else "configuration"
        sync, detail = ("outOfDate", "different from") if self.broken == "stale" else ("inSync", "equal to")
        detail = "EDT reports the infobase %s project '%s'" % (detail, arguments["projectName"])
        if self.broken == "stale" and arguments.get("allowOutOfDate") is not True:
            return refused(tool, "The infobase of application '%s' is out of date (%s), so the %s dump would hold the "
                                 "infobase's content, not the project's. Nothing was exported. Which side is newer "
                                 "is unknown: if the infobase was changed in the Designer, update_database would "
                                 "overwrite that change. To export the project, apply it first with update_database "
                                 "(projectName='%s', applicationId='%s'), then call %s again - or pass "
                                 "allowOutOfDate=true to export what the infobase holds now."
                           % (self.infobase["id"], detail, what, PROJECT, self.infobase["id"], tool))
        path = HARNESS.unrooted(shown)
        partial = (".partial-%s." % uuid.uuid4().hex[:8]).join(shown.rsplit(".", 1))  # where the Designer writes
        lines = ["Accepted the export request for %s." % shown, "Resolving the application of project '%s'." % PROJECT]
        work = ["Preparing application '%s' (starting its server if needed, connecting the project)."
                % self.infobase["id"], "Infobase vs project: %s - %s." % (sync, detail),
                "Dumping the %s with the 1C Designer into %s." % (what, partial)]

        def dump():
            with open(path, "wb") as file:  # all the tests read of a dump is the UUID of its configuration
                file.write(identity.encode("utf-16-le"))
            os.utime(path, (self.now(), self.now()))  # written when the job wrote it, by the stand's clock
            size = os.path.getsize(path)
            # The front matter quotes a value that YAML could misread, and it is written from the absolute file.
            front = [("tool", tool), ("status", "success"), ("source", "extension" if extension else "configuration"),
                     ("project", PROJECT)] + ([("extensionName", extension)] if extension else []) + [
                ("applicationId", self.infobase["id"]), ("application", self.infobase["name"]),
                ("infobase", self.infobase["name"]),
                ("outputFile", '"%s"' % shown if re.search(r"""[:#\[\]{},&*?|>@`!%'"\\]""", path) else shown),
                ("sizeBytes", size), ("infobaseSync", sync)]
            self.story.append("dumped the extension" if extension else "dumped the configuration")
            note = ("\n> The infobase does NOT match the project (allowOutOfDate=true): this file holds the infobase's "
                    "content, not the project's current state.\n") if sync == "outOfDate" else ""
            return ("done", "---\n%s---\n# %s\n\n- File: `%s` - %d bytes, written %s\n- Source: the infobase `%s` of "
                            "application `%s` (project `%s`)\n- Infobase vs project: %s - %s\n%s"
                    % ("".join("%s: %s\n" % row for row in front),
                       "Extension `%s` exported to a .cfe file" % extension if extension
                       else "Configuration exported to a .cf file",
                       shown, size, instant(os.path.getmtime(path)), self.infobase["name"], self.infobase["id"],
                       PROJECT, sync, escaped(detail), note), ["Wrote %d bytes to %s." % (size, shown)])

        if self.broken not in ("slow", "failed", "cancelled", "hung"):
            return page(tool, dump()[1])
        # The dump outlasts the wait of the call: the call names the job, and a look at the job gives its end.
        if self.broken == "cancelled":  # while the dump waits for the infobase
            job = self.start(tool, lines, lambda: ("cancelled", None, []), LASTS, None, shown)
        else:
            end = dump if self.broken == "slow" else lambda: ("failed", failure, [])
            job = self.start(tool, lines + work, end, None if self.broken == "hung" else LASTS, None, shown, partial)
        self.look(job, arguments.get("waitSeconds", 20))
        return page(tool, PENDING % (job["jobId"], job["jobId"]) + self.status(job))


FAILED = (AssertionError, HARNESS.E2EAssertion)  # how a test fails, by its own assert or by those of the harness
OUTLASTED = FAILED + (HARNESS.E2ECallTimeout,)  # or by the end of its patience with a job


def touched(*_args, **_kwargs):
    raise AssertionError("the fixture changed")


def tells(stand, step, check=None):
    """A stand-in for a check of a test: it makes the check, if there is one to make, and adds `step` to the story."""
    def stand_in(*args, **kwargs):
        result = check(*args, **kwargs) if check else None
        stand.story.append(step)
        return result
    return stand_in


class NoPassWithoutTheScenarioTest(unittest.TestCase):
    def run_all(self, application, expected, broken=None, only=None, fixture=None):
        """Run each test, or those in `only`, against the stand and expect `expected` to be raised: once where
        the infobase a stand lists is a file infobase, and once where it is that of a standalone server. A test
        that ends, and has told the stand its whole story by then, has run its scenario."""
        roots = {HARNESS.ALLOWED_ROOTS_ENV: "tmp=" + tempfile.gettempdir()}
        for tool, names in SCENARIOS.items():
            module = MODULES[tool]
            for name, server in itertools.product(names, (False, True)):
                if only is not None and name not in only:
                    continue
                stand = Stand(application, broken, tool, server)
                patches = {"assert_no_diff": fixture or tells(stand, CHECKED),
                           "assert_no_diff_rel": fixture or tells(stand, CHECKED),
                           "poll_diff_contains_rel": fixture or tells(stand, STAMPED),
                           "call": stand.call, "print": lambda *args, **kwargs: None}
                patches.update({helper: tells(stand, step, getattr(module, helper))
                                for helper, step in CHECKS.items() if hasattr(module, helper)})
                if broken == "hung":  # a test polls a build for CALL_TIMEOUT by its own clock, not by the stand's
                    patches["CALL_TIMEOUT"] = 0
                with mock.patch.multiple(module, create=True, **patches), mock.patch.dict(os.environ, roots):
                    with self.subTest(tool=tool, test=name, broken=broken, server=server):
                        with self.assertRaises(expected) as raised:
                            getattr(module, name)()
                            if stand.story == STORY[name]:
                                raise ScenarioReached
                        if expected is HARNESS.E2ESkip:
                            self.assertIn("on this stand", str(raised.exception))

    def test_without_an_infobase_each_of_them_is_skipped_with_its_reason(self):
        self.run_all(False, HARNESS.E2ESkip)
        self.run_all(False, HARNESS.E2ESkip, "alone", SCENARIOS["get_applications"])

    def test_with_an_infobase_each_of_them_goes_on_to_its_scenario(self):
        # Also where a dump outlasts the wait of its call and a job is still running at the first look, where the
        # infobase is behind the project, and where another job owns the project when the build is asked for.
        for broken in (None, "slow", "stale", "busy"):
            self.run_all(True, ScenarioReached, broken)
            # A failure the fixture shows is not swallowed on the way out of a test.
            self.run_all(True, FAILED, broken, fixture=touched)
        # A build that never went to the background is no round trip.
        self.run_all(True, FAILED, "inline", SCENARIOS["build_external_objects"][:1])

    def test_a_failure_where_an_infobase_may_be_is_no_skip(self):
        for broken in ("unknown", "lookup"):
            self.run_all(False, FAILED, broken, LAUNCH + SCENARIOS["build_external_objects"])
        self.run_all(True, FAILED, "fails", LAUNCH + WORK)
        for broken in ("failed", "cancelled"):  # how the job of a build or a dump ends
            self.run_all(True, FAILED, broken, WORK)
        self.run_all(True, OUTLASTED, "hung", WORK)  # or does not end

    def test_the_refusal_is_checked_before_the_skip(self):
        self.run_all(False, FAILED, fixture=touched)
        self.run_all(False, FAILED, "alone", SCENARIOS["get_applications"], fixture=touched)
        self.run_all(False, FAILED, "succeeds", LAUNCH + SCENARIOS["infobase_sessions"])
        # A build or a dump that works without an application is its scenario, not a reason to skip.
        self.run_all(False, ScenarioReached, "succeeds", WORK)
        self.run_all(False, FAILED, "mute", CHECK_WHAT_IS_SAID)
        self.run_all(False, FAILED, "vague", SCENARIOS["build_external_objects"])


if __name__ == "__main__":
    unittest.main()
