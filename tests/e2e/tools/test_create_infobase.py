"""
e2e tests for create_infobase (kind: action).

WHAT THE TOOL DOES
------------------
create_infobase creates a new FILE 1C infobase (database) on disk and binds it to an
EDT configuration project, so it surfaces via get_applications as an application of
type com.e1c.g5.dt.applications.type.infobase. The creation shells out to
IInfobaseCreationOperation.perform(...), which invokes the 1cv8 thick-client binary
(1cv8 CREATEINFOBASE). This requires a registered 1C:Enterprise platform runtime in
EDT; without one, the tool returns an actionable error.

RESPONSE SHAPE
--------------
JSON tool (getResponseType() == JSON); payload in r.structured:
  success path: {"success": true, "action": "created", "project", "infobaseFile",
                 "infobaseName", ["applications": [...]], ["applicationId": "..."],
                 ["boundToProject": true], ["verification": "verified" |
                 "mismatched" | "not_verifiable"], ["verificationReason"], "message"}
  error path:   {"success": false, "error": "..."} - and, for the not-bound refusal below,
                the same action/infobaseFile/infobaseName/applications payload plus
                "boundToProject": false

  boundToProject (issue #412) reports what the post-association read-back ESTABLISHED,
  and the tool never claims the binding on its own: true = the application was found;
  false = the poll budget was spent and the LAST read compared every application without
  finding it, which is reported as an ERROR that
  still carries action/infobaseFile/infobaseName/applications (the database exists, so
  the refusal must not read as "nothing happened"); ABSENT = the comparison could not be
  completed (the read failed, the call was interrupted before the poll budget was spent,
  or an application's identity was unreadable), so the call stays successful and the
  message says UNVERIFIED. The applications echo itself is omitted when no read produced
  a snapshot at all.

  verification is present when a requested credential write reaches read-back.
  verificationReason explains mismatched and not_verifiable outcomes and is absent for
  verified. not_verifiable means EDT accepted the write but could not prove a persisted
  entry; the message must not claim that credentials were stored.

CI / HEADLESS STRATEGY (IMPORTANT)
-----------------------------------
The happy-path create round-trip requires a 1C platform runtime that headless CI
lacks. The primary tests (the ones CI exercises) are the NEGATIVE matrix — they
exercise the full validation chain without needing a platform and prove the tool is
wired correctly:
  - missing required projectName  -> "projectName is required"
  - missing required infobaseFile -> "infobaseFile is required"
  - non-existent project          -> "Project not found: <name>"
  - no-platform-runtime probe     -> the actionable platform-not-registered error
    (this is the path CI actually exercises for create_infobase — it proves that
    the platform probe fires fast and cleanly instead of hanging)

The live happy-path (create -> verify via get_applications -> delete round-trip) is
Tier-2 / stand-only, gated behind EDT_MCP_LIVE_INFOBASE=1 (the same gate as
test_live_roundtrip.py). It is documented here but SKIPPED in headless CI.

NOTE: create_infobase never writes TestConfiguration source files (it targets the
infobase, which lives in the EDT workspace, not in git). Every call in this file
leaves the project tree clean: assert_no_diff() on all paths.
"""

import os
import shutil
import tempfile

from harness import (
    cleanup_cluster_registration_probe,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_no_diff,
    assert_not_contains,
    allowed_roots,
    rooted,
    requires_live_infobase,
    e2e_test,
    follow_pending,
    PROJECT,
    LIVE_INFOBASE,
    snapshot_application_bindings,
)

# Sentinel for a project name that does not exist in the workspace.
NONEXISTENT_PROJECT = "NoSuchProject_ci_zzz"

# A temp directory for the new infobase; used only in the live round-trip.
_LIVE_IB_DIR = os.path.join(tempfile.gettempdir(), "edt_create_ib_e2e")
_LIVE_IB_NAME = "CreateInfobase_e2e"

# #271: a directory that exists but holds NO 1Cv8.1CD — for the CI-safe standalone register
# negative test (the register precondition fires before any platform/runtime lookup).
_NO_DB_DIR = os.path.join(tempfile.gettempdir(), "edt_standalone_register_no_db_e2e")

# #271: temp dir / name for the live "wrap an existing infobase with a standalone server" round-trip.
_SRV_IB_DIR = os.path.join(tempfile.gettempdir(), "edt_standalone_register_e2e")
_SRV_IB_NAME = "StandaloneRegister_e2e"


def _temp_location(name):
    """A temp folder as infobaseFile takes it: '<root>/<relative path>'."""
    return rooted(os.path.join(tempfile.gettempdir(), name))


def _ensure_standalone_register_absent():
    """Best-effort pre/post clean for the standalone-register round-trip: remove any leftover
    wst-server registration AND the plain infobase registration for a prior crashed run, then the
    temp directory. Ignores the results."""
    # Remove the standalone-server registration (keeps the database untouched — no deleteDatabaseFiles).
    call("delete_infobase",
         {"projectName": PROJECT, "infobaseName": _SRV_IB_NAME,
          "deleteRegistration": True, "confirm": True})
    # Remove the plain infobase registration bound over the same directory.
    call("delete_infobase",
         {"projectName": PROJECT, "infobaseName": _SRV_IB_NAME,
          "deleteRegistration": True, "confirm": True})
    shutil.rmtree(_SRV_IB_DIR, ignore_errors=True)


def _ensure_infobase_absent():
    """Best-effort pre/post clean: dissociate + delete a leftover infobase from a
    prior crashed run. Ignores the result."""
    call("delete_infobase",
         {"projectName": PROJECT, "infobaseName": _LIVE_IB_NAME,
          "deleteRegistration": True, "confirm": True})
    shutil.rmtree(_LIVE_IB_DIR, ignore_errors=True)


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX (CI-safe — no platform required)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="create_infobase", kind="action")
def test_missing_projectname_errors_with_hint():
    """Required projectName omitted -> requireArgument guard -> actionable error naming
    the parameter, before any platform or workspace access."""
    r = call("create_infobase", {"infobaseFile": _temp_location("infobases_test")})
    err = assert_error(r, "missing projectName")
    assert_error_quality(err, names=["projectName"], suggests=["list_projects"],
                         ctx="missing projectName: must name param and steer to list_projects")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="create_infobase", kind="action")
def test_missing_infobasefile_errors_clearly():
    """Required infobaseFile omitted -> requireArgument guard fires."""
    r = call("create_infobase", {"projectName": PROJECT})
    err = assert_error(r, "missing infobaseFile")
    assert_error_quality(err, names=["infobaseFile"],
                         ctx="missing infobaseFile: must name the parameter")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="create_infobase", kind="action")
def test_nonexistent_project_errors_with_hint():
    """A syntactically valid but non-existent project -> 'Project not found' with a
    list_projects hint. Exercises the project-resolution chain."""
    r = call("create_infobase",
             {"projectName": NONEXISTENT_PROJECT, "infobaseFile": rooted(_NO_DB_DIR)})
    err = assert_error(r, "nonexistent project")
    assert_error_quality(err, names=[NONEXISTENT_PROJECT], suggests=["list_projects"],
                         ctx="nonexistent project is named in the not-found error")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="create_infobase", kind="action")
def test_no_platform_runtime_errors_actionably():
    """On a headless CI stand (no 1C platform runtime registered in EDT), the platform
    probe must fire fast with an actionable 'No 1C platform runtime is registered' error
    instead of hanging. This is the primary CI contract for create_infobase.

    On a live stand WITH a platform registered, this test is expected to PASS (the
    platform probe succeeds and execution moves on to actually try to create the
    infobase) — in that case a later error (e.g. the project itself) may fire instead.
    We assert the probe contract only when no platform is available (headless CI).

    Design note: we cannot reliably distinguish "probe fired and said no platform" from
    "probe passed but later step failed" in a single call without inspecting the exact
    error text. So this test gates on NOT LIVE_INFOBASE (headless only) to avoid a
    false failure on the stand."""
    if LIVE_INFOBASE:
        # On the stand the platform is registered and the probe passes; skip this
        # specific test (the live round-trip covers the success path).
        from harness import E2ESkip
        raise E2ESkip(
            "no-platform-runtime test skipped on the live stand "
            "(a platform IS registered; the probe would pass)")

    # On headless CI: provide a REAL, open project and a valid path so every
    # earlier guard passes and execution reaches the platform probe.
    r = call("create_infobase",
             {"projectName": PROJECT, "infobaseFile": rooted(_NO_DB_DIR)})
    err = assert_error(r, "no-platform-runtime probe")
    # The actionable error must name the thing that is missing and tell the user what
    # to do about it ("Register" / "Preferences" / "platform").
    assert_error_quality(err, names=["platform"],
                         ctx="no-platform error must name 'platform' so the user knows what is missing")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="create_infobase", kind="action")
def test_standalone_create_with_credentials_errors_steering_to_register():
    """#275 negative (CI-safe): applicationKind='standaloneServer' with the default mode='create'
    plus any of user/password/access must still be rejected -- a brand-new standalone server has no
    existing infobase reference to store credentials against yet. Unlike the OLD blanket rejection
    (any standaloneServer + credentials), the error must now steer to BOTH supported alternatives:
    applicationKind='infobase', or applicationKind='standaloneServer' + mode='register' (which DOES
    accept credentials -- see test_live_standalone_register_over_existing_infobase below). Validated
    before any platform/service lookup (headless-safe)."""
    r = call("create_infobase",
             {"projectName": PROJECT,
              "infobaseFile": _temp_location("ci_probe_credentials_test"),
              "applicationKind": "standaloneServer",
              "user": "Admin"})
    err = assert_error(r, "standaloneServer+create with credentials")
    assert_error_quality(err, names=["infobase"], suggests=["register"],
                         ctx="standaloneServer+create+credentials must steer to mode='register'")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="create_infobase", kind="action")
def test_standalone_register_without_database_errors_naming_path():
    """#271 negative (CI-safe): applicationKind='standaloneServer' + mode='register' pointed at a
    directory that holds NO 1Cv8.1CD must fail FAST — before any platform/standalone-runtime lookup —
    with an actionable error that NAMES the path and steers to mode='create'. This is the register
    precondition (the same check the plain register path uses), so CI exercises it without a runtime.

    It also proves the old routing rejection is gone: standaloneServer+register is now a supported
    combination, so the error must NOT be the former 'not supported' message."""
    before = snapshot_application_bindings(PROJECT)
    os.makedirs(_NO_DB_DIR, exist_ok=True)
    try:
        r = call("create_infobase",
                 {"projectName": PROJECT,
                  "infobaseFile": rooted(_NO_DB_DIR),
                  "applicationKind": "standaloneServer",
                  "mode": "register"})
        err = assert_error(r, "standalone register without 1Cv8.1CD")
        assert_error_quality(
            err, names=["edt_standalone_register_no_db_e2e"], suggests=["create"],
            ctx="standalone register must name the path and steer to mode='create'")
        assert "not supported" not in err, \
            ("standaloneServer+register must no longer be rejected as 'not supported': %r" % err)
    finally:
        shutil.rmtree(_NO_DB_DIR, ignore_errors=True)
    assert snapshot_application_bindings(PROJECT) == before, "refused registration changed application bindings"
    assert_no_diff("a rejected call must not touch the fixture")


# ──────────────────────────────────────────────────────────────────────────────
# CLUSTER REGISTRATION (EDT may connect during association)
# ──────────────────────────────────────────────────────────────────────────────

def _cluster_params(**overrides):
    params = {"projectName": PROJECT, "mode": "register",
              "infobaseServer": "localhost:1541", "infobaseRef": "McpRegistrationProbe"}
    params.update(overrides)
    return params


@e2e_test(tool="create_infobase", kind="action")
def test_server_registration_invalid_combinations():
    cases = [
        ({"mode": "create"}, ["register"], ["Create", "register"]),
        ({"infobaseFile": _temp_location("probe")}, ["infobaseFile"], ["either", "not both"]),
        ({"infobaseRef": ""}, ["infobaseRef"], ["required together"]),
        ({"infobaseServer": ""}, ["infobaseServer"], ["required together"]),
        ({"applicationKind": "standaloneServer"}, ["applicationKind"], ["infobase"]),
        ({"infobaseServer": "https://host/base"}, ["infobaseServer"], ["plain", "not a URL"]),
        ({"infobaseRef": 'base;Usr=probe'}, ["infobaseRef"], ["plain", "connection string"]),
        ({"infobaseRef": "https://host/base"}, ["infobaseRef"], ["plain", "URL"]),
        ({"infobaseRef": "a\\b"}, ["infobaseRef"], ["plain", "path"]),
        ({"infobaseServer": "[::ffff:192.0.2.1]:1541", "infobaseRef": "base/invalid"},
         ["infobaseRef"], ["plain", "path"]),
        ({"infobaseServer": " host:1541"}, ["infobaseServer"], ["remove", "whitespace"]),
        ({"infobaseServer": "host:99999"}, ["infobaseServer"], ["1-65535"]),
        ({"infobaseServer": "host:abc"}, ["infobaseServer"], ["host[:port]"]),
    ]
    for overrides, names, suggests in cases:
        result = call("create_infobase", _cluster_params(**overrides))
        error = assert_error(result, "invalid cluster registration %r" % overrides)
        assert_error_quality(error, names=names, suggests=suggests)
        if names == ["infobaseServer"] and overrides.get("infobaseServer", ""):
            assert "infobaseRef" not in error, error
        if names == ["infobaseRef"] and overrides.get("infobaseRef", ""):
            assert "infobaseServer" not in error, error
        assert "Usr=probe" not in error, error
    assert_no_diff("rejected cluster registration must not touch source files")


@e2e_test(tool="create_infobase", kind="action")
def test_blank_server_fields_follow_file_registration_validation():
    os.makedirs(_NO_DB_DIR, exist_ok=True)
    try:
        result = call("create_infobase", _cluster_params(
            infobaseServer="", infobaseRef="  ", infobaseFile=rooted(_NO_DB_DIR)))
        error = assert_error(result, "file registration with blank optional server fields")
        assert_error_quality(error, names=["edt_standalone_register_no_db_e2e"], suggests=["create"])
        assert "not both" not in error and "required together" not in error, error
    finally:
        shutil.rmtree(_NO_DB_DIR, ignore_errors=True)
    assert_no_diff()


@e2e_test(tool="create_infobase", kind="action")
def test_server_registration_nonexistent_project():
    result = call("create_infobase", _cluster_params(projectName=NONEXISTENT_PROJECT))
    error = assert_error(result, "cluster registration project resolution")
    assert_error_quality(error, names=[NONEXISTENT_PROJECT], suggests=["list_projects"])
    assert_no_diff()


@e2e_test(tool="create_infobase", kind="action")
def test_server_registration_application_roundtrip():
    _server_registration_roundtrip(set_default=False)


@e2e_test(tool="create_infobase", kind="action")
def test_server_registration_sets_and_cleans_an_explicit_default():
    _server_registration_roundtrip(set_default=True)


def _server_registration_roundtrip(set_default):
    """Register a synthetic address, read its real EDT binding, remove ONLY registration.

    The tool never creates, updates or deletes this synthetic database. EDT may attempt a
    Designer connection during association if a runtime is installed; binding read-back
    must still work independently of database reachability.
    """
    probe = "McpRegistrationProbe_" + os.urandom(8).hex()
    name = "McpServerRegistration_" + probe
    before = call("get_applications", {"projectName": PROJECT})
    assert_ok(before, "probe must be absent before registration")
    assert not any(app.get("name") == name for app in before.structured["applications"]), before.structured
    if set_default and before.structured["defaultApplication"] != "none":
        from harness import E2ESkip
        raise E2ESkip("default-write probe requires a measured absent default; preserve the fixture's existing/unknown preference")
    application_id = None
    registration_id = None
    anchor_probe = "McpRegistrationProbe_" + os.urandom(8).hex()
    anchor_name = "McpServerRegistration_" + anchor_probe
    anchor_registration_id = None
    try:
        if set_default and not before.structured["applications"]:
            # With just one application EDT returns an implicit default even if setDefault
            # is a no-op. Keep a second owned application so that defect MUST fail below.
            anchor = call("create_infobase", _cluster_params(infobaseName=anchor_name,
                          infobaseRef=anchor_probe, setDefault=False))
            anchor_registration_id = (anchor.structured or {}).get("registrationId")
            assert_ok(anchor, "register a second application to exclude EDT's implicit-default fallback")
            assert anchor.structured["boundToProject"] is True, anchor.structured
        params = _cluster_params(infobaseName=name, infobaseRef=probe, setDefault=set_default)
        # A real secure-storage provider is required for the credential variant, like the
        # other live credential tests; CI still exercises normal launcher deregistration.
        if os.environ.get("EDT_MCP_LIVE_INFOBASE") == "1":
            params.update(user="CleanupProbe", password="synthetic-cleanup-password")
        result = call("create_infobase", params)
        registration_id = (result.structured or {}).get("registrationId")
        assert_ok(result, "register cluster address")
        data = result.structured
        if "user" in params:
            assert data["verification"] == "verified", data
        assert data["action"] == "registered", data
        assert data["infobaseServer"] == "localhost:1541", data
        assert data["infobaseRef"] == probe, data
        assert "infobaseFile" not in data, data
        assert data["boundToProject"] is True, data
        application_id = data["applicationId"]
        assert registration_id, data
        apps = call("get_applications", {"projectName": PROJECT})
        assert_ok(apps, "read cluster binding")
        matches = [app for app in apps.structured["applications"] if app.get("id") == application_id]
        assert len(matches) == 1, apps.structured
        assert matches[0]["type"] == "com.e1c.g5.dt.applications.type.infobase", matches
        assert matches[0]["name"] == name, matches
        if set_default:
            assert len(apps.structured["applications"]) >= 2, apps.structured
            assert apps.structured["defaultApplication"] == "resolved", apps.structured
            assert apps.structured["defaultApplicationId"] == application_id, apps.structured
        # A retry must refuse before adding a second UUID or changing the existing binding.
        duplicate = call("create_infobase", _cluster_params(infobaseName=name, infobaseRef=probe))
        duplicate_error = assert_error(duplicate, "duplicate cluster address")
        assert_error_quality(duplicate_error, names=["address"], suggests=["get_applications"])
        apps = call("get_applications", {"projectName": PROJECT})
        assert_ok(apps, "binding after duplicate refusal")
        assert [app["id"] for app in apps.structured["applications"] if app.get("name") == name] == [application_id]
    finally:
        try:
            cleanup_apps = call("get_applications", {"projectName": PROJECT})
            assert_ok(cleanup_apps, "read uniquely named probe for cleanup")
            for app in cleanup_apps.structured["applications"]:
                if app.get("name") in {name, anchor_name}:
                    removed = call("delete_infobase", {"projectName": PROJECT, "applicationId": app["id"],
                                     "deleteRegistration": True, "confirm": True})
                    assert_ok(removed, "remove only synthetic cluster registration")
                    assert removed.structured["deleteRegistration"] is True, removed.structured
                    assert removed.structured["databaseFilesDeleted"] is False, removed.structured
        finally:
            leftovers = 0
            cleanup_errors = []
            for cleanup_name, cleanup_probe, cleanup_id in (
                    (name, probe, registration_id),
                    (anchor_name, anchor_probe, anchor_registration_id)):
                try:
                    leftovers += cleanup_cluster_registration_probe(
                        cleanup_name, "localhost:1541", cleanup_probe, cleanup_id)
                except Exception as exc:
                    cleanup_errors.append(f"{cleanup_name}: {exc}")
            assert not cleanup_errors, "Fallback cleanup errors: " + "; ".join(cleanup_errors)
            assert leftovers == 0, "EDT leaked %d launcher registrations; removed by fallback cleanup" % leftovers
    apps = call("get_applications", {"projectName": PROJECT})
    assert_ok(apps, "verify cluster registration removal")
    assert not any(app.get("id") == application_id for app in apps.structured["applications"]), apps.structured
    assert not any(app.get("name") in {name, anchor_name} for app in apps.structured["applications"]), apps.structured
    if set_default:
        assert apps.structured["defaultApplication"] == "none", apps.structured
        assert "defaultApplicationId" not in apps.structured, apps.structured
    assert_no_diff("cluster registration must not write source files")


@e2e_test(tool="create_infobase", kind="action")
def test_zero_wait_registration_and_deletion_end_with_the_direct_answers():
    """waitSeconds 0 hands create_infobase and delete_infobase to jobs: each answer is the finished one or a running
    job, get_job_status brings the same final answer, and get_applications shows what really happened."""
    probe = "McpRegistrationProbe_" + os.urandom(8).hex()
    name = "McpServerRegistration_" + probe
    registration_id = None
    try:
        started = call("create_infobase", _cluster_params(infobaseName=name, infobaseRef=probe, waitSeconds=0))
        assert_ok(started, "zero-wait registration")
        _assert_pending_or_final(started, "create_infobase", "registered")
        created = follow_pending(started, "zero-wait registration")
        registration_id = (created.structured or {}).get("registrationId")
        assert_ok(created, "the registration job must end in success")
        assert created.structured["action"] == "registered", created.structured
        assert created.structured["infobaseRef"] == probe, created.structured
        assert created.structured["boundToProject"] is True, created.structured
        assert "jobId" not in created.structured, created.structured
        application_id = created.structured["applicationId"]
        apps = call("get_applications", {"projectName": PROJECT})
        assert any(app.get("id") == application_id for app in apps.structured["applications"]), apps.structured

        target = {"projectName": PROJECT, "applicationId": application_id, "waitSeconds": 0}
        previewing = call("delete_infobase", target)
        _assert_pending_or_final(previewing, "delete_infobase", "preview")
        preview = follow_pending(previewing, "zero-wait deletion preview")
        assert preview.structured["action"] == "preview", preview.structured
        assert preview.structured["confirmationRequired"] is True, preview.structured
        deleting = call("delete_infobase", dict(target, confirm=True))
        assert_ok(deleting, "zero-wait deletion")
        _assert_pending_or_final(deleting, "delete_infobase", "deleted")
        deleted = follow_pending(deleting, "zero-wait deletion")
        assert_ok(deleted, "the deletion job must end in success")
        assert deleted.structured["action"] == "deleted", deleted.structured
        assert deleted.structured["applicationId"] == application_id, deleted.structured
        registration_id = None
        apps = call("get_applications", {"projectName": PROJECT})
        assert not any(app.get("id") == application_id for app in apps.structured["applications"]), apps.structured
    finally:
        assert cleanup_cluster_registration_probe(name, "localhost:1541", probe, registration_id) == 0 \
            or registration_id, "the deletion job left its launcher registration"
    assert_no_diff("jobs of infobase registrations must not write source files")


def _assert_pending_or_final(result, tool, action):
    data = result.structured
    if data.get("status") != "running":
        assert data["action"] == action, data
        return
    assert data["jobId"] and data["project"] == PROJECT, data
    assert "action" not in data, data
    outcome = "it changes nothing" if action == "preview" else "get_applications"
    for text in ("get_job_status", "do not call %s again" % tool, "cancel_job", outcome):
        assert text in data["message"], data


@e2e_test(tool="create_infobase", kind="action")
def test_out_of_range_wait_seconds_is_refused_before_a_job():
    error = assert_error(call("create_infobase", _cluster_params(waitSeconds=46)), "an out-of-range waitSeconds")
    assert_error_quality(error, names=["waitSeconds", "46"], suggests=["0 to 45"])
    assert_no_diff()


# LIVE ROUND-TRIP (Tier-2 — gated behind EDT_MCP_LIVE_INFOBASE=1)

@e2e_test(tool="create_infobase", kind="action")
def test_live_create_verify_delete_roundtrip():
    """Full create -> verify via get_applications -> delete round-trip.

    REQUIRES: EDT_MCP_LIVE_INFOBASE=1 (a live EDT stand with a 1C platform runtime
    registered and the TestConfiguration project open).

    This test:
    1. Creates a new FILE infobase at a temp directory.
    2. Verifies it appears in get_applications as type …type.infobase, and that the
       create result's applicationId — echoed whenever the platform gave the
       application one — matches it.
    3. Removes it via delete_infobase (preview, then confirm).
    4. Verifies it is gone from get_applications.
    5. Cleans up the temp directory.

    NOTE: this test drives the 1cv8 CREATEINFOBASE process (heavy, ~10-30 s) and
    is NOT run in headless CI. The result proves that the platform probe, background
    Job, association, and read-back chain all work end-to-end on the live stand.
    """
    requires_live_infobase("create_infobase live round-trip")

    _ensure_infobase_absent()
    try:
        # 1. Create
        r_create = call("create_infobase",
                        {"projectName": PROJECT,
                         "infobaseFile": rooted(_LIVE_IB_DIR),
                         "infobaseName": _LIVE_IB_NAME})
        assert_ok(r_create, "create_infobase live")
        sc = r_create.structured
        assert isinstance(sc, dict), "structured must be a dict: %r" % sc
        assert sc.get("action") == "created", "action must be 'created': %r" % sc
        assert sc.get("project") == PROJECT, "project must be echoed: %r" % sc
        assert os.path.isdir(_LIVE_IB_DIR), \
            "infobase directory must exist after creation: %s" % _LIVE_IB_DIR
        # The answer names the directory by its Allowed root, never by the absolute folder.
        assert sc.get("infobaseFile") == rooted(_LIVE_IB_DIR), \
            "infobaseFile must be the root form %r: %r" % (rooted(_LIVE_IB_DIR), sc)
        assert_not_contains(r_create.text + str(sc), os.path.realpath(_LIVE_IB_DIR),
                            "the create answer must not print the absolute folder")

        # 2. Verify via get_applications
        r_apps = call("get_applications", {"projectName": PROJECT})
        assert_ok(r_apps, "get_applications after create")
        apps = r_apps.structured.get("applications", [])
        ib_type = "com.e1c.g5.dt.applications.type.infobase"
        found = [a for a in apps if a.get("name") == _LIVE_IB_NAME
                 and a.get("type") == ib_type]
        assert found, \
            ("new infobase '%s' must appear in get_applications with type %s; got: %r"
             % (_LIVE_IB_NAME, ib_type, apps))

        new_app_id = found[0].get("id")
        assert new_app_id, "newly created infobase must carry an id in get_applications"

        # applicationId in the create result must match.
        result_app_id = sc.get("applicationId")
        if result_app_id:
            assert result_app_id == new_app_id, \
                ("create result applicationId %r must match get_applications id %r"
                 % (result_app_id, new_app_id))

        # 3. Preview delete (must NOT remove).
        r_prev = call("delete_infobase",
                      {"projectName": PROJECT, "applicationId": new_app_id})
        assert_ok(r_prev, "delete_infobase preview")
        assert r_prev.structured.get("action") == "preview", \
            "no-confirm delete must return action='preview'"
        assert r_prev.structured.get("confirmationRequired") is True, \
            "preview must set confirmationRequired=true"

        # 4. Confirm delete.
        r_del = call("delete_infobase",
                     {"projectName": PROJECT, "applicationId": new_app_id,
                      "deleteRegistration": True, "confirm": True})
        assert_ok(r_del, "delete_infobase confirm")
        assert r_del.structured.get("action") == "deleted", \
            "confirm delete must report action='deleted'"

        # 5. Verify gone.
        r_apps2 = call("get_applications", {"projectName": PROJECT})
        assert_ok(r_apps2, "get_applications after delete")
        apps2 = r_apps2.structured.get("applications", [])
        still_there = [a for a in apps2 if a.get("name") == _LIVE_IB_NAME]
        assert not still_there, \
            ("infobase '%s' must be gone from get_applications after delete; found: %r"
             % (_LIVE_IB_NAME, still_there))

    finally:
        _ensure_infobase_absent()

    assert_no_diff("the round-trip must not touch the committed fixture (TestConfiguration)")


@e2e_test(tool="create_infobase", kind="action")
def test_live_standalone_register_over_existing_infobase():
    """#271 happy path: wrap an EXISTING file infobase with a standalone server via
    applicationKind='standaloneServer' + mode='register'.

    REQUIRES: EDT_MCP_LIVE_INFOBASE=1 (a live EDT stand with BOTH a 1C platform runtime and a 1C
    standalone-server runtime (platform >= 8.3.23) registered, and TestConfiguration open).

    This test:
    1. Creates a plain FILE infobase (mode='create') at a temp directory — this writes the 1Cv8.1CD.
    2. Registers a standalone server OVER that SAME directory (mode='register'); the existing database
       must be reused (no new DB materialized), so action=='registered' and webUrl/port are reported.
       #275: also passes user/password -- standaloneServer+register is the ONE standalone-server
       combination that accepts connection credentials -- and asserts the result acknowledges they
       were stored (the message notes it; storing does not require the user to actually exist in the
       infobase, only actual authentication would).
    3. Verifies get_applications lists a wst-server application for the directory.
    4. Cleans up: delete the standalone-server registration (keeping the database), then delete the
       plain infobase registration, then the temp directory.
    """
    requires_live_infobase("create_infobase standalone-register round-trip")

    _ensure_standalone_register_absent()
    try:
        # 1. Seed an existing FILE infobase (writes 1Cv8.1CD on disk).
        r_seed = call("create_infobase",
                      {"projectName": PROJECT,
                       "infobaseFile": rooted(_SRV_IB_DIR),
                       "infobaseName": _SRV_IB_NAME})
        assert_ok(r_seed, "seed plain infobase for standalone-register")
        assert os.path.isfile(os.path.join(_SRV_IB_DIR, "1Cv8.1CD")), \
            "the seed step must write a 1Cv8.1CD into %s" % _SRV_IB_DIR

        # 2. Register a standalone server OVER the existing infobase, ALSO passing connection
        #    credentials (#275): standaloneServer+register is the one standalone-server combination
        #    that accepts them.
        r_reg = call("create_infobase",
                     {"projectName": PROJECT,
                      "infobaseFile": rooted(_SRV_IB_DIR),
                      "infobaseName": _SRV_IB_NAME,
                      "applicationKind": "standaloneServer",
                      "mode": "register",
                      "user": "Admin",
                      "password": ""})
        assert_ok(r_reg, "standalone register over existing infobase")
        sc = r_reg.structured
        assert isinstance(sc, dict), "structured must be a dict: %r" % sc
        assert sc.get("action") == "registered", \
            "standalone register must report action='registered': %r" % sc
        assert sc.get("applicationKind") == "standaloneServer", \
            "result must echo applicationKind='standaloneServer': %r" % sc
        assert sc.get("webUrl"), "a registered standalone server must expose a webUrl: %r" % sc
        assert sc.get("port"), "a registered standalone server must report its web port: %r" % sc
        # The existing database must still be on disk (register must not have removed/rewritten it).
        assert os.path.isfile(os.path.join(_SRV_IB_DIR, "1Cv8.1CD")), \
            "the existing 1Cv8.1CD must remain after register: %s" % _SRV_IB_DIR
        # #275: the result must acknowledge the stored connection credentials (a success note, or --
        # non-fatally -- a WARNING naming why storage failed; either way NOT silently dropped).
        message = sc.get("message") or ""
        assert ("stored connection credentials" in message.lower()
                or "connection credentials were not stored" in message.lower()), \
            "message must acknowledge the credentials request (stored or an explicit WARNING): %r" % sc

        # 3. Verify a wst-server application now exists for the directory.
        r_apps = call("get_applications", {"projectName": PROJECT})
        assert_ok(r_apps, "get_applications after standalone register")
        apps = r_apps.structured.get("applications", [])
        srv_type = "com.e1c.g5.dt.applications.type.wst-server"
        found = [a for a in apps if a.get("name") == _SRV_IB_NAME
                 and a.get("type") == srv_type]
        assert found, \
            ("registered standalone server '%s' must appear in get_applications with type %s; got: %r"
             % (_SRV_IB_NAME, srv_type, apps))

        # 4. Clean up: remove the server registration (keep the DB), then the plain registration.
        srv_app_id = found[0].get("id")
        if srv_app_id:
            r_del_srv = call("delete_infobase",
                             {"projectName": PROJECT, "applicationId": srv_app_id, "confirm": True})
            assert_ok(r_del_srv, "delete standalone-server registration")
            # The database directory must survive (we did NOT ask to delete the database files).
            assert os.path.isfile(os.path.join(_SRV_IB_DIR, "1Cv8.1CD")), \
                "deleting only the server registration must keep the database on disk"
    finally:
        _ensure_standalone_register_absent()

    assert_no_diff("the round-trip must not touch the committed fixture (TestConfiguration)")


@e2e_test(tool="create_infobase", kind="action")
def test_live_standalone_register_os_empty_credentials_is_not_verifiable():
    """A standalone-server registration with OS access and no user/password must carry the
    three-state credential result. This exact shape matches EDT's default fallback, so it is
    accepted but cannot be reported as a verified or failed credential store."""
    requires_live_infobase("create_infobase OS credential-verification result")

    _ensure_standalone_register_absent()
    try:
        # Reuse the standalone-register fixture: seed the existing file infobase first, then wrap it.
        r_seed = call("create_infobase",
                      {"projectName": PROJECT,
                       "infobaseFile": rooted(_SRV_IB_DIR),
                       "infobaseName": _SRV_IB_NAME})
        assert_ok(r_seed, "seed plain infobase for OS credential verification")
        assert os.path.isfile(os.path.join(_SRV_IB_DIR, "1Cv8.1CD")), \
            "the OS-verification fixture must contain 1Cv8.1CD"

        r_reg = call("create_infobase",
                     {"projectName": PROJECT,
                      "infobaseFile": rooted(_SRV_IB_DIR),
                      "infobaseName": _SRV_IB_NAME,
                      "applicationKind": "standaloneServer",
                      "mode": "register",
                      "access": "OS"})
        assert_ok(r_reg, "standalone register with OS access and empty credentials")
        sc = r_reg.structured
        assert isinstance(sc, dict), "structured must be a dict: %r" % sc
        assert sc.get("action") == "registered", \
            "OS-access case must complete the standalone registration: %r" % sc
        assert sc.get("applicationKind") == "standaloneServer", \
            "OS-access case must report the standalone-server kind: %r" % sc

        assert "verification" in sc, \
            "a credential write that reached read-back must report verification: %r" % sc
        assert sc["verification"] == "not_verifiable", \
            "OS access with empty credentials must be not_verifiable: %r" % sc
        assert "verificationReason" in sc, \
            "not_verifiable must carry verificationReason: %r" % sc
        expected_reason = (
            "OS access with an empty user and empty password is also EDT's default fallback, "
            "so the read-back cannot prove that a stored entry exists."
        )
        assert sc["verificationReason"] == expected_reason, \
            "not_verifiable must carry the exact EDT-fallback reason: %r" % sc

        message = sc.get("message") or ""
        message_lower = message.lower()
        assert "edt accepted the connection-credentials update" in message_lower, \
            "not_verifiable must report the accepted write without claiming verification: %r" % sc
        assert "read-back could not verify a stored entry" in message_lower, \
            "not_verifiable must state what read-back could not establish: %r" % sc
        assert "stored connection credentials" not in message_lower, \
            "not_verifiable must not claim a confirmed credential store: %r" % sc
        assert "connection credentials were not stored" not in message_lower, \
            "not_verifiable is distinct from a failed credential write: %r" % sc
    finally:
        _ensure_standalone_register_absent()

    assert_no_diff("the OS-verification round-trip must not touch the committed fixture")


@e2e_test(tool="create_infobase", kind="action")
def test_unrooted_infobase_path_is_rejected_before_registration():
    before = snapshot_application_bindings(PROJECT)
    names = [name for name, _ in allowed_roots()]
    absolute = os.path.realpath(os.path.join(tempfile.gettempdir(), "edt_create_ib_absolute_e2e"))
    for value, rule in (("relative-database", "does not start with a configured root name"),
                        (absolute, "must be '<root>/<relative path>'")):
        result = call("create_infobase", {"projectName": PROJECT, "mode": "register",
                                          "infobaseFile": value})
        error = assert_error(result, "unrooted infobaseFile %r" % value)
        assert_error_quality(error, names=["infobaseFile"], suggests=[rule] + names)
        for _, folder in allowed_roots():
            assert_not_contains(error, folder, "the refusal names roots, never their folders")
    assert snapshot_application_bindings(PROJECT) == before, "a refused path changed application bindings"
    assert_no_diff("unrooted paths must be refused before registration")
