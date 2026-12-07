"""
e2e tests for create_metadata of managed FORMS owned by a nested object of an external data source
(issue #1130): a Table (ExternalDataSource.E.Table.T.Form.F), a Cube (...Cube.C.Form.F) and a cube
DimensionTable (...Cube.C.DimensionTable.DT.Form.F).

The form kinds are the ones the EDT designer offers for each owner - Table: OBJECT, RECORD, LIST, CHOICE;
Cube: RECORD, RECORD_SET, LIST; DimensionTable: OBJECT, LIST, CHOICE. generateContent runs the designer's
form wizard, setAsDefault fills the owner's default-form slot of that kind (a Cube record set has none).
Another kind, an unknown owner, an owner that is not a Table / Cube / DimensionTable, a duplicate and
objectFields are refused before anything is written.

The data source, table, cube and dimension table are created here through create_metadata; no file is
added to a fixture directory. reset: kind="write-metadata" -> the orchestrator restores the fixture and
model after each test. All tests carry "eds_form" in their name.
"""

import os
import re
import time

from harness import (
    PROJECT,
    PROJECT_DIR,
    _fail,
    assert_error,
    assert_error_quality,
    assert_ok,
    assert_tree_unchanged,
    call,
    e2e_test,
    poll_disk_contains_all,
    tree_snapshot,
    wait_for_project_ready,
)

SOURCE = "E2E1130Source"
EDS = "ExternalDataSource." + SOURCE
TABLE = EDS + ".Table.T"
CUBE = EDS + ".Cube.C"
DIM = CUBE + ".DimensionTable.DT"
ROOT = "src/ExternalDataSources/" + SOURCE
TABLE_DIR = ROOT + "/Tables/T"
CUBE_DIR = ROOT + "/Cubes/C"
DIM_DIR = CUBE_DIR + "/DimensionTables/DT"

RU_EDS = ("\u0412\u043d\u0435\u0448\u043d\u0438\u0439"
          "\u0418\u0441\u0442\u043e\u0447\u043d\u0438\u043a"
          "\u0414\u0430\u043d\u043d\u044b\u0445")
RU_TABLE = "\u0422\u0430\u0431\u043b\u0438\u0446\u0430"
RU_FORM = "\u0424\u043e\u0440\u043c\u0430"


def _create(fqn, **options):
    assert wait_for_project_ready(), "EDT must finish indexing before create"
    args = {"projectName": PROJECT, "fqn": fqn}
    args.update(options)
    return call("create_metadata", args)


def _seed(*owners):
    assert_ok(_create(EDS), "create the data source")
    for owner in owners:
        assert_ok(_create(owner), "create " + owner)


def _form_files(owner_dir, name):
    """Every Form.form of a form called `name` somewhere below the owner's directory."""
    found = []
    for folder, _dirs, files in os.walk(os.path.join(PROJECT_DIR, *owner_dir.split("/"))):
        if "Form.form" in files and os.path.basename(folder) == name:
            found.append(os.path.join(folder, "Form.form"))
    return found


def _poll_form_file(owner_dir, name, ctx, timeout=30):
    deadline = time.time() + timeout
    while True:
        found = _form_files(owner_dir, name)
        if found:
            with open(found[0], encoding="utf-8", errors="replace") as f:
                return f.read()
        if time.time() >= deadline:
            _fail("no Form.form of form %s below %s [%s]" % (name, owner_dir, ctx))
        time.sleep(0.5)


def _assert_created(result, owner_fqn, name, ctx, canonical=True):
    assert_ok(result, ctx)
    s = result.structured or {}
    if s.get("action") != "created" or s.get("name") != name or s.get("persisted") is not True:
        _fail("expected action=created, name=%s, persisted=true [%s]: %r" % (name, ctx, s))
    if canonical and s.get("fqn") != owner_fqn + ".Form." + name:
        _fail("expected fqn %s.Form.%s [%s]: %r" % (owner_fqn, name, ctx, s))


def _assert_registered(owner_dir, owner_name, form, slot, ctx):
    """The form is registered in the owner's .mdo, and the default slot (when asked) points at it."""
    mdo = "%s/%s.mdo" % (owner_dir, owner_name)
    text = poll_disk_contains_all(mdo, ["<forms", "<name>%s</name>" % form], ctx="%s registers %s" % (mdo, form))
    if slot is not None and not re.search(r"<%s>[^<]*%s</%s>" % (slot, form, slot), text):
        _fail("expected <%s> to reference %s in %s [%s]:\n%s" % (slot, form, mdo, ctx, text[:2000]))
    if slot is None and re.search(r"<default\w*Form>[^<]*%s</default" % form, text):
        _fail("form %s must not be a default form [%s]:\n%s" % (form, ctx, text[:2000]))


def _check_kind(owner_fqn, owner_dir, owner_name, name, kind, slot, set_default=True):
    r = _create(owner_fqn + ".Form." + name, formType=kind, generateContent=True, setAsDefault=set_default)
    _assert_created(r, owner_fqn, name, "create %s form %s" % (kind, name))
    xml = _poll_form_file(owner_dir, name, "the %s form content" % kind)
    if "<main>true</main>" not in xml:
        _fail("the generated %s form must carry its main attribute [%s]: %s" % (kind, name, xml[:1500]))
    _assert_registered(owner_dir, owner_name, name, slot if set_default else None, kind + " " + name)


# ------------------------------------------------------------
# Happy - a Table owns object, record, list and choice forms
# ------------------------------------------------------------

@e2e_test(tool="create_metadata", kind="write-metadata")
def test_eds_form_table_object_record_list_choice():
    _seed(TABLE)
    for name, kind, slot in (("ObjForm", "OBJECT", "defaultObjectForm"),
                             ("RecForm", "RECORD", "defaultRecordForm"),
                             ("ListForm", "LIST", "defaultListForm"),
                             ("ChoiceForm", "CHOICE", "defaultChoiceForm")):
        _check_kind(TABLE, TABLE_DIR, "T", name, kind, slot)


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_eds_form_table_russian_tokens_empty_form_not_default():
    _seed(TABLE)
    fqn = RU_EDS + "." + SOURCE + "." + RU_TABLE + ".T." + RU_FORM + ".RuForm"
    r = _create(fqn)
    _assert_created(r, TABLE, "RuForm", "create an empty form through Russian tokens", canonical=False)
    _assert_registered(TABLE_DIR, "T", "RuForm", None, "Russian address, no generateContent / setAsDefault")
    _poll_form_file(TABLE_DIR, "RuForm", "the empty form still has its content file")


# ------------------------------------------------------------
# Happy - a Cube owns record, record set and list forms
# ------------------------------------------------------------

@e2e_test(tool="create_metadata", kind="write-metadata")
def test_eds_form_cube_record_record_set_list():
    _seed(CUBE)
    _check_kind(CUBE, CUBE_DIR, "C", "RecForm", "RECORD", "defaultRecordForm")
    _check_kind(CUBE, CUBE_DIR, "C", "ListForm", "LIST", "defaultListForm")
    # A record set has no default-form slot: created without setAsDefault.
    _check_kind(CUBE, CUBE_DIR, "C", "SetForm", "RECORD_SET", None, set_default=False)


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_eds_form_cube_omitted_form_type_is_record():
    _seed(CUBE)
    r = _create(CUBE + ".Form.Default", generateContent=True, setAsDefault=True)
    _assert_created(r, CUBE, "Default", "an omitted formType on a Cube")
    _assert_registered(CUBE_DIR, "C", "Default", "defaultRecordForm", "RECORD is the Cube default")


# ------------------------------------------------------------
# Happy - a cube dimension table owns object, list and choice forms
# ------------------------------------------------------------

@e2e_test(tool="create_metadata", kind="write-metadata")
def test_eds_form_dimension_table_object_list_choice():
    _seed(CUBE, DIM)
    for name, kind, slot in (("ObjForm", "OBJECT", "defaultObjectForm"),
                             ("ListForm", "LIST", "defaultListForm"),
                             ("ChoiceForm", "CHOICE", "defaultChoiceForm")):
        _check_kind(DIM, DIM_DIR, "DT", name, kind, slot)
    # The Cube's own directory holds the dimension table; its forms are not the Cube's.
    cube_mdo = poll_disk_contains_all(CUBE_DIR + "/C.mdo", ["<dimensionTables>"], ctx="the Cube registers DT")
    if "<name>ObjForm</name>" in cube_mdo:
        _fail("a dimension table form must not be registered on the Cube: " + cube_mdo[:1500])


# ------------------------------------------------------------
# Negative - every refusal comes before any write
# ------------------------------------------------------------

@e2e_test(tool="create_metadata", kind="write-metadata")
def test_eds_form_refusals_leave_the_tree_unchanged():
    _seed(TABLE, CUBE, DIM)
    assert_ok(_create(TABLE + ".Form.Taken"), "a form that the duplicate case collides with")
    before = tree_snapshot()
    cases = (
        # (fqn, options, text that the error names, text that tells what to do)
        (CUBE + ".Form.Bad", {"formType": "OBJECT"}, ["OBJECT"], ["RECORD, RECORD_SET, LIST"]),
        (CUBE + ".Form.Bad", {"formType": "CHOICE"}, ["CHOICE"], ["Cube"]),
        (TABLE + ".Form.Bad", {"formType": "RECORD_SET"}, ["RECORD_SET"], ["OBJECT, RECORD, LIST, CHOICE"]),
        (DIM + ".Form.Bad", {"formType": "RECORD"}, ["RECORD"], ["OBJECT, LIST, CHOICE"]),
        (DIM + ".Form.Bad", {"formType": "nonsense"}, ["nonsense"], ["OBJECT"]),
        (CUBE + ".Form.Bad", {"formType": "RECORD_SET", "setAsDefault": True}, ["RECORD_SET"],
         ["setAsDefault=false"]),
        (TABLE + ".Form.Bad", {"formType": "OBJECT", "objectFields": []}, ["objectFields"],
         ["Omit objectFields"]),
        (EDS + ".Table.Missing.Form.Bad", {}, ["Missing"], ["get_metadata_objects"]),
        (CUBE + ".DimensionTable.Missing.Form.Bad", {}, ["Missing"], ["get_metadata_objects"]),
        (EDS + ".Cube.Missing.Form.Bad", {}, ["Missing"], ["get_metadata_objects"]),
        (TABLE + ".Form.Taken", {}, ["Taken"], ["exists"]),
        (TABLE + ".Form.Taken", {"expectedNotExists": True}, ["Taken"], ["expectedNotExists"]),
        (TABLE + ".Form.1Bad", {}, ["1Bad"], ["letter"]),
    )
    for fqn, options, names, suggests in cases:
        e = assert_error(_create(fqn, **options), "refused %s %r" % (fqn, options))
        assert_error_quality(e, names=names, suggests=suggests, ctx="%s %r" % (fqn, options))
        assert_tree_unchanged(before, ctx="refused %s %r must write nothing" % (fqn, options))


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_eds_form_owner_that_is_not_a_form_owner_is_refused():
    _seed(TABLE)
    assert_ok(_create(TABLE + ".Field.Id"), "a field that is no form owner")
    before = tree_snapshot()
    e = assert_error(_create(TABLE + ".Field.Id.Form.Bad"), "a Field is not a form owner")
    assert_error_quality(e, names=["Field.Id"], suggests=["Table", "Cube", "DimensionTable"], ctx="Field owner")
    assert_tree_unchanged(before, ctx="a refused owner must write nothing")
    e = assert_error(_create(TABLE + ".Form.Bad.Attribute.A"), "a form member of a missing nested form")
    assert_error_quality(e, ctx="form member on an EDS table form")
    assert_tree_unchanged(before, ctx="a refused member must write nothing")
