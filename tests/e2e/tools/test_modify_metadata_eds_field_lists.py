"""
e2e tests for modify_metadata on the three FIELD LISTS of an external data source Table - keyFields,
inputByString and dataLockFields (issue #1131).

A Table (ExternalDataSource.<Source>.Table.<Table>) holds three lists of its OWN fields. Like the field
lists of a BasicDbObject (issue #740) they are FIELD_LIST properties: the value is a JSON array of
field addresses, `ExternalDataSource.<Source>.Table.<Table>.Field.<Name>` (the name EDT itself writes
into the table's .mdo), full replace, `[]` clears, type / kind tokens may be Russian, the field is named
by its programmatic Name. Only the table's own fields are accepted - a field of another table is refused
as EDT's designer does - and nothing is written when any entry is refused.

keyFields is offered for every field of the table except its fixed Ref; inputByString and
dataLockFields by the field's type. `tableDataType=ObjectData` needs one key field, otherwise EDT keeps
a validation marker on the table.

reset: kind="write-metadata" -> the orchestrator restores the fixture and model after each test; the
data source and its tables are created here through create_metadata, no fixture file is added.
"""

import json
import time
import xml.etree.ElementTree as ET

from harness import (
    PROJECT,
    _fail,
    assert_error,
    assert_error_quality,
    assert_ok,
    assert_tree_unchanged,
    call,
    e2e_test,
    read_disk,
    split_markdown_row,
    tree_snapshot,
    wait_for_project_ready,
)

EDS = "ExternalDataSource.E2E1131Source"
TABLE = EDS + ".Table.T"
OTHER = EDS + ".Table.U"
ID = TABLE + ".Field.Id"
NAME = TABLE + ".Field.Title"
OTHER_ID = OTHER + ".Field.Id"
TABLE_MDO = "src/ExternalDataSources/E2E1131Source/Tables/T/T.mdo"

RU_EDS = ("\u0412\u043d\u0435\u0448\u043d\u0438\u0439"
          "\u0418\u0441\u0442\u043e\u0447\u043d\u0438\u043a"
          "\u0414\u0430\u043d\u043d\u044b\u0445")
RU_TABLE = "\u0422\u0430\u0431\u043b\u0438\u0446\u0430"
RU_FIELD = "\u041f\u043e\u043b\u0435"

FIELD_LIST = "FIELD_LIST"


def _create(fqn):
    assert wait_for_project_ready(), "EDT must finish indexing before create"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "create " + fqn)


def _seed():
    """The data source with table T (fields Id, Title - String(10) as EDT creates them) and table U (Id)."""
    _create(EDS)
    _create(TABLE)
    _create(ID)
    _create(NAME)
    _create(OTHER)
    _create(OTHER_ID)


def _set(fqn, prop, value):
    assert wait_for_project_ready(), "EDT must finish indexing before modify"
    return call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
                                    "properties": [{"name": prop, "value": value}]})


def _assert_written(r, prop, ctx):
    assert_ok(r, ctx)
    s = r.structured or {}
    if s.get("action") != "modified" or prop not in (s.get("applied") or []) or s.get("persisted") is not True:
        _fail("expected action=modified, %r applied and persisted [%s]: %r" % (prop, ctx, s))


def _stored(xml_text, element):
    """The ordered texts of the table's own <element> children (keyFields / inputByString / dataLockFields)."""
    root = ET.fromstring(xml_text)
    return [(child.text or "").strip() for child in root
            if child.tag.rsplit("}", 1)[-1] == element]


def _poll_stored(element, expected, ctx, timeout=20):
    """Polls the table's .mdo until its <element> list is EXACTLY `expected` (the export may trail the reply)."""
    deadline = time.time() + timeout
    while True:
        actual = _stored(read_disk(TABLE_MDO), element)
        if actual == expected:
            return
        if time.time() >= deadline:
            _fail("expected <%s> on disk to be exactly %r, got %r [%s]" % (element, expected, actual, ctx))
        time.sleep(0.5)


def _row(fqn, prop):
    """The assignable-table row of one property as [Property, Kind, Current, Allowed]."""
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn], "assignable": True})
    assert_ok(r, "get_metadata_details(assignable) for " + fqn)
    for line in (r.text or "").splitlines():
        cells = split_markdown_row(line)
        if len(cells) >= 4 and cells[0] == prop:
            return cells
    _fail("the assignable table of %s has no row for %r:\n%s" % (fqn, prop, (r.text or "")[:1500]))


def _current(cells):
    if cells[1] != FIELD_LIST:
        _fail("expected Kind %s, got %r: %r" % (FIELD_LIST, cells[1], cells))
    try:
        return json.loads(cells[2])
    except ValueError:
        _fail("the Current cell of a field list must be a JSON array: %r" % (cells,))


def _poll_allowed(prop, wanted, ctx, timeout=90):
    """Polls the Allowed cell until it names every wanted field: the offered fields are derived data."""
    deadline = time.time() + timeout
    while True:
        cells = _row(TABLE, prop)
        allowed = [a.strip() for a in cells[3].split(",") if a.strip()]
        if all(w in allowed for w in wanted):
            return allowed
        if time.time() >= deadline:
            _fail("the offered fields of %s.%s never included %r [%s]; last row: %r"
                  % (TABLE, prop, wanted, ctx, cells))
        time.sleep(1.0)


# ──────────────────────────────────────────────────────────────────────────────
# Happy - ObjectData with keyFields, written, stored in English, read back, no validation marker
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_eds_table_key_fields_make_an_object_data_table_valid():
    _seed()
    allowed = _poll_allowed("keyFields", [ID, NAME], "every own field is offered as a key field")
    if OTHER_ID in allowed:
        _fail("another table's field must not be offered: %r" % (allowed,))

    _assert_written(_set(TABLE, "tableDataType", "ObjectData"), "tableDataType", "make the table object data")
    _assert_written(_set(TABLE, "keyFields", [ID]), "keyFields", "set the key field")
    _poll_stored("keyFields", [ID], "the English write")
    if _current(_row(TABLE, "keyFields")) != [ID]:
        _fail("Current must read the stored key field back: %r" % (_row(TABLE, "keyFields"),))

    # ObjectData with its one key field leaves no validation marker on the table
    assert_ok(call("revalidate_objects", {"projectName": PROJECT, "objects": [TABLE]}), "validate the table")
    deadline = time.time() + 90
    while True:
        errors = call("get_project_errors", {"projectName": PROJECT, "objectFqns": [TABLE], "severity": "ERRORS"})
        assert_ok(errors, "markers of the table")
        if (errors.structured or {}).get("problemsFound") == 0:
            break
        if time.time() >= deadline:
            _fail("the object-data table with a key field still has markers: %r" % ((errors.structured or {}),))
        time.sleep(2.0)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_eds_table_field_lists_round_trip_in_both_languages_and_clear():
    _seed()
    _poll_allowed("keyFields", [ID, NAME], "own fields offered")
    ru_name = RU_EDS + ".E2E1131Source." + RU_TABLE + ".T." + RU_FIELD + ".Title"

    _assert_written(_set(TABLE, "keyFields", [NAME, ID]), "keyFields", "two key fields in order")
    _poll_stored("keyFields", [NAME, ID], "the order is kept")
    _assert_written(_set(TABLE, "keyFields", [ru_name]), "keyFields", "a Russian address")
    _poll_stored("keyFields", [NAME], "a Russian write is stored in English")
    _assert_written(_set(TABLE, "keyFields", _current(_row(TABLE, "keyFields"))), "keyFields",
                    "sending Current back is accepted")
    _poll_stored("keyFields", [NAME], "sending Current back changes nothing")

    _poll_allowed("inputByString", [ID], "a String field is offered for input by string")
    _assert_written(_set(TABLE, "inputByString", [ID]), "inputByString", "input by string")
    _poll_stored("inputByString", [ID], "inputByString on disk")
    _poll_allowed("dataLockFields", [ID], "a String field is offered for data locking")
    _assert_written(_set(TABLE, "dataLockFields", [NAME, ID]), "dataLockFields", "data lock fields")
    _poll_stored("dataLockFields", [NAME, ID], "dataLockFields on disk")
    if _current(_row(TABLE, "dataLockFields")) != [NAME, ID]:
        _fail("Current must read the data lock fields back in order")

    for prop in ("keyFields", "inputByString", "dataLockFields"):
        _assert_written(_set(TABLE, prop, []), prop, "[] clears " + prop)
        _poll_stored(prop, [], "the list is cleared on disk")
        if _current(_row(TABLE, prop)) != []:
            _fail("a cleared list must read []: " + prop)


# ──────────────────────────────────────────────────────────────────────────────
# Negative - own fields only; every refusal names what it refused; nothing is written
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_eds_table_field_lists_refuse_foreign_unknown_and_duplicate_fields_atomically():
    _seed()
    _poll_allowed("keyFields", [ID, NAME], "own fields offered")
    before = tree_snapshot()

    for prop in ("keyFields", "inputByString", "dataLockFields"):
        e = assert_error(_set(TABLE, prop, [OTHER_ID]), "another table's field in " + prop)
        assert_error_quality(e, names=[OTHER_ID, OTHER], suggests=[TABLE],
                             ctx="a table's list holds that table's own fields only (" + prop + ")")

    e = assert_error(_set(TABLE, "keyFields", [ID, OTHER_ID]), "one good and one foreign entry")
    assert_error_quality(e, names=[OTHER_ID], suggests=[TABLE], ctx="one bad entry refuses the whole value")

    nope = TABLE + ".Field.Nope"
    e = assert_error(_set(TABLE, "keyFields", [nope]), "an unknown field")
    assert_error_quality(e, names=[nope], suggests=[ID], ctx="the offered fields are listed")

    ru_id = RU_EDS + ".E2E1131Source." + RU_TABLE + ".T." + RU_FIELD + ".Id"
    e = assert_error(_set(TABLE, "keyFields", [ID, ru_id]), "the same field twice")
    assert_error_quality(e, names=[ID, ru_id], suggests=["twice"], ctx="a duplicate across spellings")

    e = assert_error(_set(TABLE, "keyFields", {"address": ID}), "an object, not an array")
    assert_error_quality(e, names=['{"address"'], suggests=["JSON array"], ctx="the shape, with the bad value")

    assert_tree_unchanged(before, "a refused field list must change nothing")
    if _stored(read_disk(TABLE_MDO), "keyFields"):
        _fail("a refused value must leave keyFields empty on disk")
