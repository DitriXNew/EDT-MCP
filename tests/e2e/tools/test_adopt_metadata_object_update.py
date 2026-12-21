"""
e2e tests for adopt_metadata_object action='status' and action='update' (issue #1429).

WHAT IT DOES (read AdoptedUpdate.java for the exact branches):
  status (read-only) answers whether the extension's adopted copy is behind its source in the base
  configuration and lists the differences; update runs EDT's own updater
  (IModelObjectAdopter.updateAdopted, the "Update adopted form" command), exports what it touched and
  reads the staleness again.

ENVIRONMENT / SCOPE:
  The extension fixture `TestConfiguration.tests` adopts `Catalog.Catalog.Form.ItemForm`; its stored base
  copy (`BaseForm/Form.form`) is what EDT copied at adoption, so a fresh fixture is up to date. The update
  test changes the SOURCE form in the base (create_metadata adds a decoration), so it mutates both fixtures
  and restores the extension through harness.restore_extension_fixture in every exit path but a timeout:
  a transport timeout, or the server's own bound answering mutationOutcomeUnknown while EDT's update
  still runs - both stop the run without cleanup.

DIFF: status and the refusals assert no change to either fixture; the update asserts the extension's
stored base copy AND its own form gained the new decoration on disk.
"""

from harness import (
    E2ECallTimeout,
    abort_further_calls,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_no_diff,
    assert_no_diff_rel,
    poll_disk_contains_all,
    restore_extension_fixture,
    wait_for_project_ready,
    e2e_test,
    PROJECT,
    TESTS_PROJECT,
    TESTS_PROJECT_REL,
)

_FORM = "Catalog.Catalog.Form.ItemForm"
# "Справочник" / "Форма" - the Russian type tokens, written as escapes like the Java tests.
_RU_FORM_FQN = "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.Catalog.\u0424\u043e\u0440\u043c\u0430.ItemForm"
_EXT_FORM_DIR = "src/Catalogs/Catalog/Forms/ItemForm/"


def _structured(r, ctx):
    s = r.structured
    if not isinstance(s, dict):
        raise AssertionError("expected structuredContent dict [%s]; got %r / text=%r"
                             % (ctx, s, (r.text or "")[:200]))
    return s


def _status(fqn, ctx):
    r = call("adopt_metadata_object", {"projectName": PROJECT, "fqn": fqn, "action": "status"})
    assert_ok(r, ctx)
    return _structured(r, ctx)


def _stop_if_still_running(r):
    """The server stopped waiting for EDT's update (its 45 s bound): the update may still be writing
    the fixtures, so no cleanup may run - freeze them and stop the run like a transport timeout."""
    s = r.structured
    if r.is_error and isinstance(s, dict) and s.get("mutationOutcomeUnknown") is True:
        abort_further_calls("adopt_metadata_object update answered with an unknown outcome")
        raise E2ECallTimeout("adopt_metadata_object update may still be running: " + (r.text or ""))


def _expect(s, ctx, **expected):
    for key, value in expected.items():
        if s.get(key) != value:
            raise AssertionError("expected %s=%r [%s]; got %r" % (key, value, ctx, s))


@e2e_test(tool="adopt_metadata_object", kind="write")
def test_status_of_a_fresh_adoption_is_up_to_date():
    """The fixture's adopted ItemForm matches its source: EDT's base copy leaves out the main attribute
    'Object' and the data paths that start at it, handlers and ids, and none of that may read as staleness.

    Mutation thinking: a comparison that did not leave out what EDT's copier drops reports the missing
    data paths of Code/Description/Attribute as differences here; a status that wrote anything fails the
    diff checks; the Russian spelling must address the same form."""
    for fqn in (_FORM, _RU_FORM_FQN):
        s = _status(fqn, "status of the fixture's adopted form via %r" % fqn)
        _expect(s, "fresh adoption", action="status", fqn=_FORM, extensionProject=TESTS_PROJECT,
                kind="form", updatable=True, staleness="upToDate", differenceCount=0)
        if s.get("differences") != []:
            raise AssertionError("an up-to-date copy lists no differences; got %r" % (s.get("differences"),))
    assert_no_diff("status must not touch the base project")
    assert_no_diff_rel(TESTS_PROJECT_REL, "status must not touch the extension")


@e2e_test(tool="adopt_metadata_object", kind="write-metadata")
def test_status_reports_a_source_change_and_update_applies_it():
    """A decoration added to the SOURCE form makes the adopted copy behind; status names it without
    writing; update brings it into the stored base copy and into the extension's form, and the copy is
    up to date afterwards.

    Mutation thinking: a status that compared the extension's own form (not its base copy), or the base
    copy with itself, never reports the decoration; an update that skipped EDT's merge leaves the
    extension's Form.form without it; an update that did not export leaves BaseForm/Form.form stale on
    disk; a post-update staleness read before the export would still say behind."""
    deco = "E2EUpdateSourceDeco"
    try:
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": _FORM + ".Decoration." + deco}),
                  "add a decoration to the source form in the base")
        wait_for_project_ready()

        s = _status(_FORM, "status after the source changed")
        _expect(s, "behind", action="status", staleness="behind", updatable=True)
        added = [d for d in s.get("differences") or []
                 if d.get("path") == "items[%s]" % deco and d.get("change") == "added"]
        if not added:
            raise AssertionError("status must name the added decoration items[%s]; got %r"
                                 % (deco, s.get("differences")))
        assert_no_diff_rel(TESTS_PROJECT_REL, "status must not touch the extension")

        r = call("adopt_metadata_object", {"projectName": PROJECT, "fqn": _FORM, "action": "update"})
        _stop_if_still_running(r)
        assert_ok(r, "update the adopted form from its source")
        u = _structured(r, "update payload")
        _expect(u, "update", action="updated", fqn=_FORM, extensionProject=TESTS_PROJECT, kind="form",
                staleness="upToDate")
        if u.get("writtenProjects") != [TESTS_PROJECT]:
            raise AssertionError("an update writes the EXTENSION only; got writtenProjects=%r"
                                 % (u.get("writtenProjects"),))
        if not any(d.get("path") == "items[%s]" % deco for d in u.get("appliedDifferences") or []):
            raise AssertionError("the update must list what it applied; got %r" % (u.get("appliedDifferences"),))

        poll_disk_contains_all(_EXT_FORM_DIR + "BaseForm/Form.form", ["<name>%s</name>" % deco],
                               ctx="the stored base copy holds the source's new decoration",
                               fixture_rel=TESTS_PROJECT_REL)
        poll_disk_contains_all(_EXT_FORM_DIR + "Form.form", ["<name>%s</name>" % deco],
                               ctx="EDT's merge brought the decoration into the extension's form",
                               fixture_rel=TESTS_PROJECT_REL)

        wait_for_project_ready()
        _expect(_status(_FORM, "status after the update"), "after update", staleness="upToDate",
                differenceCount=0)
    except E2ECallTimeout:
        # NO cleanup: the timed-out call may still be writing these files; the orchestrator aborts.
        raise
    except BaseException:
        restore_extension_fixture("an adopted-form update")
        raise
    else:
        restore_extension_fixture("an adopted-form update")


@e2e_test(tool="adopt_metadata_object", kind="write")
def test_a_kind_edt_cannot_update_is_reported_and_refused():
    """CommonModule.Calc is adopted, but EDT has no updater for a common module: status says so and keeps
    no staleness, update refuses with the kinds it can update and the tool to use instead."""
    s = _status("CommonModule.Calc", "status of an adopted common module")
    _expect(s, "not updatable", action="status", updatable=False, staleness="notTracked")
    if "differences" in s:
        raise AssertionError("an untracked copy lists no differences; got %r" % (s,))

    r = call("adopt_metadata_object", {"projectName": PROJECT, "fqn": "CommonModule.Calc", "action": "update"})
    err = assert_error(r, "update of a kind EDT cannot update")
    assert_error_quality(err, names=["CommonModule.Calc", "managed forms", "templates"],
                         suggests=["modify_metadata"], ctx="the refusal lists what EDT can update")
    assert_no_diff("a refused update must not touch the base project")
    assert_no_diff_rel(TESTS_PROJECT_REL, "a refused update must not touch the extension")


@e2e_test(tool="adopt_metadata_object", kind="write")
def test_status_of_an_object_the_extension_did_not_adopt_errors():
    """CommonModule.OK exists in the base but not in the extension: there is no copy to check."""
    r = call("adopt_metadata_object", {"projectName": PROJECT, "fqn": "CommonModule.OK", "action": "status"})
    err = assert_error(r, "status of an object that is not adopted")
    assert_error_quality(err, names=["CommonModule.OK", TESTS_PROJECT], suggests=["action='adopt'"],
                         ctx="not adopted names the object, the extension and the way to adopt it")
    assert_no_diff_rel(TESTS_PROJECT_REL, "a refused status must not touch the extension")


@e2e_test(tool="adopt_metadata_object", kind="write")
def test_an_unknown_action_and_an_adopt_only_option_are_refused():
    r = call("adopt_metadata_object", {"projectName": PROJECT, "fqn": _FORM, "action": "refresh"})
    err = assert_error(r, "unknown action")
    assert_error_quality(err, names=["refresh"], suggests=["status", "update"],
                         ctx="an unknown action names the value and the valid ones")

    r = call("adopt_metadata_object", {"projectName": PROJECT, "fqn": _FORM, "action": "status",
                                       "includeReferencedPictures": True})
    err = assert_error(r, "pictures with status")
    assert_error_quality(err, names=["includeReferencedPictures", "status"], suggests=["adopt"],
                         ctx="an adopt-only option is refused for status")
    assert_no_diff("a refused call must not touch the base project")
    assert_no_diff_rel(TESTS_PROJECT_REL, "a refused call must not touch the extension")
