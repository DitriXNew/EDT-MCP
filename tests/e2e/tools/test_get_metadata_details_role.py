"""
e2e tests for get_metadata_details' ROLE branch - the access-rights matrix READ side (#454).

A Role FQN does not render the generic property block: GetMetadataDetailsTool.processFqn routes it
to RoleRightsReader, which renders one document - `# Role Rights: <fqn>`, then `## Properties`
(the three role booleans), `## Rights matrix` (Object | Right | Value), `## Row-level security
(RLS)` and `## RLS templates` - followed by the shared `**Origin:**` footer. A role whose
`Role.getRights()` is not a concrete RoleDescription renders the single note
`_(this role has no editable rights model)_` instead, and nothing else.

This file covers the six things only the wire can prove about that reader:

  * the created empty state - a role created by create_metadata already carries a concrete rights
    model, so the caller sees the full document with an empty matrix and the default properties;
  * the VALUE labels - `allowed` (RightValue.SET) and `denied` (RightValue.UNSET) for two
    authored objects;
  * the TRI-STATE - `provided` is a third value, NOT a synonym for "denied": it is dropped from
    the default view (RoleRightsReader.isNonDefault is the eIsSet filter) and shows as `default`
    only under `full: true`. Any assertion about a PROVIDED cell therefore REQUIRES `full: true` -
    without it the assertion passes vacuously, because the row is absent either way;
  * `roleObjectOffset` - the matrix is paged by OBJECT in the default view and under `full: true`;
  * `language` - for a Role FQN the language CODE also selects the language of the RIGHT NAMES
    (RoleRightsReader.rightNameOf reads Right.getNameRu() for "ru", Right.getName() otherwise).
    Both fixtures declare a single Language.English with code `en`, so this bilingual read is the
    only assertion in the whole suite that can observe that wiring at all. The language is always
    chosen by CODE (`en` / `ru`), never by a language display name (CLAUDE.md don't #2);
  * the Object cell of a SUBORDINATE target (#685) - a right on `Catalog.<C>.Attribute.<A>` is
    listed under that full address, the form modify_metadata accepts in `rights[].object`, and the
    cell as read is written back to remove the right.

The whole-call negative matrix for this tool (missing projectName, missing/empty objectFqns, a
non-existent project, the per-object `## Errors` channel) lives in test_get_metadata_details.py and
is deliberately not repeated here; this file is the role-specific READ contract.

reset: kind="write-metadata" -> reset_fixture()+reset_model() after each test. These are reads, but
every one of them has to SEED the role it reads (see the fixture note), so they mutate the model and
must pay the full reset - a `kind="read"` test would leave the seeded role behind for the next test.

RUNNING THIS SLICE: `--filter role_rights`. run_all.py matches the filter against the TEST
NAME or the TOOL NAME, never the file name, so every test here is named
`test_role_rights_read_*`; the tool name `get_metadata_details` would otherwise be the only
handle and would drag in the whole base file. The same `role_rights` marker also selects the
write-side file, which is intended: the two are the two halves of #454 and the runner
executes them serially anyway.

FIXTURE TRUTH: the shipped TestConfiguration has NO Roles/ folder and no role at all, and only one
Catalog (Catalog.Catalog). Every test seeds what it needs under a unique name via create_metadata,
so nothing here depends on a role or a second object pre-existing.

PLATFORM TRUTH behind test_role_rights_read_matrix_renders_allowed_and_denied, read out of the
2026.2 bytecode of RightsModelUtil rather than assumed: AddRightValuesTask applies every cell
through `changeObjectRight(newValue, getDefaultRightValue(object, role), ...)`, which REFUSES
to create a cell whose value equals that default, and REMOVES an existing cell that drops onto
it (removeEmptyObjectRights then drops the whole `<object>` node once it empties). For a
NON-adopted top object in a base configuration that default is
`getRightValue(RoleDescription.isSetForNewObjects())`: with the flag false a `set` write lands
and an `unset` write is pruned to nothing, and with the flag true it is the other way round.
So a role cannot hold an `allowed` AND a `denied` cell written under one setting of that flag,
and the test flips `setForNewObjects` BETWEEN its two writes - which is why it spends four
modify_metadata calls instead of one. Ordering inside a single call cannot substitute:
RoleRightsWriter.apply runs rights[] BEFORE roleProperties, so a flag sent alongside the cells
arrives too late to change their default.

For a SUBORDINATE target (an attribute / tabular section / dimension / resource) the same default
comes from `RoleDescription.isSetForAttributesByDefault()` instead, and a role created by
create_metadata has that flag false too - so on a fresh role `unset` on an attribute IS the default
and is pruned. test_role_rights_read_attribute_row_carries_its_full_address relies on exactly
that; the measurement is recorded in test_modify_metadata_role_rights.py's module docstring
(WHAT THE PLATFORM DOES WITH A RIGHT VALUE).
"""

import os

from harness import (
    call,
    assert_ok,
    assert_contains,
    assert_not_contains,
    assert_disk_lacks,
    poll_disk_contains,
    poll_disk_lacks,
    split_markdown_row,
    wait_for_project_ready,
    e2e_test,
    PROJECT,
    PROJECT_DIR,
)


# The note RoleRightsReader.render reserves for a genuinely missing RoleDescription. A role created
# through the tools must never render it.
_NO_MATRIX_NOTE = "_(this role has no editable rights model)_"

_MATRIX_HEADING = "## Rights matrix"

# Right names as the platform spells them. The Russian one is built from CODE POINTS so this source
# file stays pure ASCII (CLAUDE.md don't #7): U+0427 U+0442 U+0435 U+043D U+0438 U+0435 is the
# Cyrillic "Chtenie" - the nameRu of the very same Right whose name is "Read".
_RIGHT_READ = "Read"
_RIGHT_READ_RU = "\u0427\u0442\u0435\u043d\u0438\u0435"
_RIGHT_UPDATE = "Update"

# Value labels (RoleRightsReader.rightValueLabel): SET / UNSET / PROVIDED.
_ALLOWED = "allowed"
_DENIED = "denied"
_DEFAULT = "default"

# The rights matrix is its own BM resource next to Role.mdo, named by EDT's own
# ROLES_FOLDER_NAME / RIGHTS_FILE_NAME constants (Roles/<Name>/Rights.rights).
def _rights_file(role_name):
    return "src/Roles/%s/Rights.rights" % role_name


def _rights_file_text(role_name):
    """The role's Rights.rights exactly as it is on disk right now, or None when the file does not
    exist at all.

    The created-role test polls for the resource first, then uses this plain read to pin every
    default property in that one file rather than accepting a match from another changed file."""
    full = os.path.join(PROJECT_DIR, *_rights_file(role_name).split("/"))
    if not os.path.isfile(full):
        return None
    with open(full, encoding="utf-8", errors="replace") as f:
        return f.read()


# ---------------------------------------------------------------------------
# Seeding helpers
# ---------------------------------------------------------------------------

def _seed_role(name):
    """Creates Role.<name> and returns its FQN. The role already has an empty rights model."""
    r = call("create_metadata", {"projectName": PROJECT, "fqn": "Role." + name})
    assert_ok(r, "seed Role.%s" % name)
    wait_for_project_ready()
    return "Role." + name


def _seed_catalog(name):
    """Creates a SECOND rights-bearing object. Catalog.Catalog is the fixture's only one, and the
    matrix is paged BY OBJECT, so the paging / two-value tests need one more. A Catalog is used
    (rather than a subsystem or session parameter) so both objects carry the very same right names,
    which keeps the assertions about Read / Chtenie applicable to either of them."""
    r = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog." + name})
    assert_ok(r, "seed Catalog.%s" % name)
    wait_for_project_ready()
    return "Catalog." + name


def _write_rights(role_fqn, entries):
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": role_fqn, "rights": entries})
    assert_ok(r, "modify_metadata rights %r on %s" % (entries, role_fqn))
    return r


def _set_rights_for_new_objects(role_fqn, value):
    """Sets the role flag that decides the DEFAULT right value for every object in the role (see
    the PLATFORM TRUTH paragraph in the module docstring)."""
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": role_fqn,
                                 "roleProperties": {"setForNewObjects": value}})
    assert_ok(r, "modify_metadata roleProperties setForNewObjects=%r on %s" % (value, role_fqn))
    return r


def _read_role(role_fqn, **options):
    """Reads one Role FQN. `options` are passed through verbatim (full / language /
    roleObjectOffset), so a test never hides which view it asked for."""
    args = {"projectName": PROJECT, "objectFqns": [role_fqn]}
    args.update(options)
    r = call("get_metadata_details", args)
    assert_ok(r, "get_metadata_details %s %r" % (role_fqn, options))
    return r.text or ""


# ---------------------------------------------------------------------------
# Rendered-document parsing
# ---------------------------------------------------------------------------

def _matrix_section(text):
    """The text of the `## Rights matrix` section only.

    Scoped deliberately: the object FQN of a restricted object is ALSO printed in the RLS section,
    so a whole-document substring search could not tell a matrix row from an RLS row - and a
    pagination assertion built on that could not fail when paging broke."""
    idx = text.find(_MATRIX_HEADING)
    if idx < 0:
        raise AssertionError("the rendered role document has no %r section:\n%s"
                             % (_MATRIX_HEADING, text[:600]))
    rest = text[idx + len(_MATRIX_HEADING):]
    end = rest.find("\n## ")
    return rest if end < 0 else rest[:end]


def _matrix_rows(text):
    """The matrix's data rows as (object, right, value) tuples, in rendered order.

    Rows go through the shared escape-aware harness parser, never a naive split('|'): production
    escapes a literal '|' inside a cell as '\\|' precisely so it is not a delimiter, and a naive
    split would cut such a row into four cells, which an exact-3 filter would then DROP - a real
    row, silently invisible to the assertion."""
    rows = []
    for line in _matrix_section(text).splitlines():
        cells = split_markdown_row(line)
        if len(cells) != 3:
            continue
        if cells == ["Object", "Right", "Value"] or set(cells) == {"---"}:
            continue
        rows.append(tuple(cells))
    return rows


def _matrix_objects(rows):
    """The distinct object FQNs of the matrix rows, in rendered order (the paged unit is the
    OBJECT, not the row, so paging assertions are made on this)."""
    seen = []
    for obj, _right, _value in rows:
        if obj not in seen:
            seen.append(obj)
    return seen


def _cell(rows, obj, right):
    """The value rendered for one object+right, or None when that cell is not in the view."""
    for row_obj, row_right, row_value in rows:
        if row_obj == obj and row_right == right:
            return row_value
    return None


# ---------------------------------------------------------------------------
# The created empty model
# ---------------------------------------------------------------------------

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_role_rights_read_created_role_already_has_its_rights_model():
    """A role created through create_metadata has a concrete, empty rights model immediately, so
    the reader renders the full document and the three default properties exist on disk.

    RoleRightsReader still has a note path for a legacy role whose rights model is genuinely absent.
    No tool can produce that state now, so the note path is covered by unit tests only. This e2e pins
    both reachable halves of the new contract: the MODEL renders an empty matrix, and the DISK carries
    the separate Rights.rights resource that makes the role valid for the configurator."""
    name = "E2ERoleEmptyMatrix"
    role_fqn = _seed_role(name)

    poll_disk_contains(_rights_file(name), "<setForNewObjects>",
                       ctx="create_metadata must export the role's own rights resource")
    rights_text = _rights_file_text(name)
    assert rights_text is not None, "%s must exist after role creation" % _rights_file(name)
    for prop in ("setForNewObjects", "setForAttributesByDefault",
                 "independentRightsOfChildObjects"):
        assert_contains(rights_text, "<%s>" % prop,
                        "the empty rights resource must carry its %s default" % prop)

    text = _read_role(role_fqn)
    assert_contains(text, "# Role Rights: " + role_fqn,
                    "a Role FQN renders the rights document, headed by the normalized FQN")
    assert_contains(text, "## Properties",
                    "the fresh role's concrete rights model renders its properties")
    assert_contains(text, _MATRIX_HEADING,
                    "the fresh role's concrete rights model renders an empty matrix section")
    assert _matrix_rows(text) == [], "a fresh role must have no authored rights rows:\n%s" % text
    assert_not_contains(text, _NO_MATRIX_NOTE,
                        "the missing-model note must not replace a concrete empty rights model")
    assert_contains(text, "**Origin:** core",
                    "the role still resolved as a base object, so the origin footer is rendered")
    assert_not_contains(text, "## Errors",
                        "the created rights model must not produce a per-object resolution failure")


# ---------------------------------------------------------------------------
# The value labels
# ---------------------------------------------------------------------------

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_role_rights_read_matrix_renders_allowed_and_denied():
    """The default view lists one row per authored cell, grouped by object, with the tri-state
    label of its value: SET -> `allowed`, UNSET -> `denied`.

    The two writes are made under OPPOSITE settings of `setForNewObjects` on purpose - see the
    PLATFORM TRUTH paragraph in the module docstring: a cell whose value equals the role's current
    default is never created (and an existing one is removed), so a role cannot carry both an
    `allowed` and a `denied` cell written under one setting of that flag. The flip is what makes
    the `denied` half a real cell rather than a pruned no-op.

    Both halves are verified: the matrix as the reader renders it (MODEL) and the two `<object>`
    entries in the role's own Rights.rights (DISK). Without the disk check a reader that invented
    rows from an unflushed model would still pass; without the model check a correct file rendered
    wrongly would."""
    name = "E2ERoleMatrix"
    role_fqn = _seed_role(name)
    other = _seed_catalog("E2ERightsCatalog")

    # Default = UNSET while the flag is false, so this SET cell is non-default and is kept.
    _set_rights_for_new_objects(role_fqn, False)
    _write_rights(role_fqn, [{"object": "Catalog.Catalog", "right": _RIGHT_READ, "value": "set"}])
    # Default = SET once the flag is true, so this UNSET cell is non-default and is kept too.
    _set_rights_for_new_objects(role_fqn, True)
    assert_disk_lacks(_rights_file(name), "<name>%s</name>" % other, ctx="no stored row for the second object")
    default = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [other], "right": _RIGHT_READ})
    assert_ok(default, "a role with no reference grants Read")
    assert_contains(default.text, "| " + role_fqn + " | Read | allowed | set rights for new objects | no |",
                    "the default alone grants Read")
    assert_not_contains(default.text, "explicit row", "there is no authored right on this catalog")
    _write_rights(role_fqn, [{"object": other, "right": _RIGHT_READ, "value": "unset"}])

    poll_disk_contains(_rights_file(name), "<name>Catalog.Catalog</name>",
                       ctx="the allowed cell's object must reach the role's rights resource")
    poll_disk_contains(_rights_file(name), "<name>%s</name>" % other,
                       ctx="the denied cell's object must reach the role's rights resource")

    text = _read_role(role_fqn)
    rows = _matrix_rows(text)
    assert _cell(rows, "Catalog.Catalog", _RIGHT_READ) == _ALLOWED, (
        "a SET cell must render as %r; matrix rows were %r" % (_ALLOWED, rows))
    assert _cell(rows, other, _RIGHT_READ) == _DENIED, (
        "an UNSET cell must render as %r - a label that collapsed the tri-state onto a boolean "
        "would render it as %r; matrix rows were %r" % (_DENIED, _ALLOWED, rows))
    assert_contains(text, "**Objects with non-default rights:** 2",
                    "both objects carry an authored cell, so the summary count is 2")


# ---------------------------------------------------------------------------
# The tri-state
# ---------------------------------------------------------------------------

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_role_rights_read_provided_hidden_by_default_shown_in_full():
    """`provided` is the THIRD RightValue, not a spelling of "denied": the right falls back to its
    inherited/default value. RoleRightsReader treats it as the untouched metamodel default (the
    eIsSet filter), so its row is dropped from the default view and rendered as `default` only
    under `full: true`.

    Both directions are asserted, which is what makes this test able to fail: an assertion made
    WITHOUT `full: true` would pass vacuously (the row is absent whether or not the reader can
    render it), and an assertion made only WITH it could not tell the filter from a reader that
    renders everything always.

    Both cells are written on the SAME object, deliberately: the object then qualifies for the
    default view through its `set` cell, so the `provided` cell's absence there is the row filter
    at work and not merely the object-level filter that would drop the object either way.

    The on-disk shape of a `provided` cell is NOT asserted - `Provided` is first in the
    RightValue enum and therefore the EMF attribute default, so the saver omits it; pinning that
    absence would pin a shape 1C itself never writes (see the branch's PR body)."""
    name = "E2ERoleTriState"
    role_fqn = _seed_role(name)
    _write_rights(role_fqn, [
        {"object": "Catalog.Catalog", "right": _RIGHT_READ, "value": "set"},
        {"object": "Catalog.Catalog", "right": _RIGHT_UPDATE, "value": "provided"},
    ])
    poll_disk_contains(_rights_file(name), "<name>Catalog.Catalog</name>",
                       ctx="the authored object must reach the role's rights resource")

    default_rows = _matrix_rows(_read_role(role_fqn))
    assert _cell(default_rows, "Catalog.Catalog", _RIGHT_READ) == _ALLOWED, (
        "the authored SET cell must still be visible in the default view; rows were %r"
        % (default_rows,))
    assert _cell(default_rows, "Catalog.Catalog", _RIGHT_UPDATE) is None, (
        "a PROVIDED cell is the untouched default and must NOT be listed in the default view; "
        "rows were %r" % (default_rows,))
    assert [r for r in default_rows if r[2] == _DEFAULT] == [], (
        "no %r-valued row may appear in the default view at all; rows were %r"
        % (_DEFAULT, default_rows))

    full_rows = _matrix_rows(_read_role(role_fqn, full=True))
    assert _cell(full_rows, "Catalog.Catalog", _RIGHT_UPDATE) == _DEFAULT, (
        "under full:true the PROVIDED cell must render, and as %r - not as %r and not as %r; "
        "rows were %r" % (_DEFAULT, _ALLOWED, _DENIED, full_rows))
    assert _cell(full_rows, "Catalog.Catalog", _RIGHT_READ) == _ALLOWED, (
        "full:true adds the default cells, it does not replace the authored ones; rows were %r"
        % (full_rows,))


# ---------------------------------------------------------------------------
# Pagination
# ---------------------------------------------------------------------------

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_role_rights_read_object_offset_pages_the_matrix():
    """`roleObjectOffset` skips whole OBJECTS in the default view and under
    `full: true`.

    The expected page-1 object is taken from the page-0 rendering rather than hardcoded: the
    matrix collection is run through EDT's runtime-order sorter after every write, so which
    object sorts first is the platform's business, not this test's. What the test pins is the
    RELATION - page 1 shows the object page 0 showed second, and not the one it showed first -
    which is exactly what an offset that stopped being applied would break."""
    name = "E2ERolePaging"
    role_fqn = _seed_role(name)
    other = _seed_catalog("E2EPagingCatalog")
    _write_rights(role_fqn, [
        {"object": "Catalog.Catalog", "right": _RIGHT_READ, "value": "set"},
        {"object": other, "right": _RIGHT_READ, "value": "set"},
    ])
    poll_disk_contains(_rights_file(name), "<name>%s</name>" % other,
                       ctx="both authored objects must reach the role's rights resource")

    page0 = _matrix_objects(_matrix_rows(_read_role(role_fqn, roleObjectOffset=0)))
    assert len(page0) == 2, (
        "both authored objects must be listed at offset 0 - the paging assertions below mean "
        "nothing otherwise; objects were %r" % (page0,))
    first, second = page0

    page1_text = _read_role(role_fqn, roleObjectOffset=1)
    page1 = _matrix_objects(_matrix_rows(page1_text))
    assert page1 == [second], (
        "offset 1 must render exactly the SECOND object (%r) and skip the first (%r); objects "
        "were %r" % (second, first, page1))
    assert_contains(page1_text, "(showing objects 2-2 of 2)",
                    "the window notice must report the object window actually rendered")

    full0 = _matrix_objects(_matrix_rows(_read_role(role_fqn, full=True)))
    assert sorted(full0) == sorted(page0), full0
    full_text = _read_role(role_fqn, full=True, roleObjectOffset=1)
    assert _matrix_objects(_matrix_rows(full_text)) == full0[1:], full_text
    assert_contains(full_text, "(showing objects 2-2 of 2)")
    assert_not_contains(full_text, "capped at 1000")


# ---------------------------------------------------------------------------
# Language
# ---------------------------------------------------------------------------

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_role_rights_read_language_code_selects_right_names():
    """For a Role FQN the `language` CODE also picks the language of the RIGHT NAMES: the reader
    reads Right.getNameRu() for "ru" and Right.getName() otherwise.

    This is the only assertion in the suite that can observe that wiring. Both fixtures declare a
    single Language.English whose code is `en`, so every synonym-based bilingual assertion
    elsewhere reads the same text in both languages; the right names come from the PLATFORM, which
    ships both spellings whatever the configuration declares. A build that stopped forwarding the
    resolved code into the reader would keep every other test green and fail only here.

    The language is chosen by CODE, never by a language display name (CLAUDE.md don't #2), and the
    two readings are compared cell-for-cell, so a `ru` read that silently fell back to English
    fails instead of passing on a substring that is present either way."""
    name = "E2ERoleLanguage"
    role_fqn = _seed_role(name)
    _write_rights(role_fqn, [{"object": "Catalog.Catalog", "right": _RIGHT_READ, "value": "set"}])
    poll_disk_contains(_rights_file(name), "<name>Catalog.Catalog</name>",
                       ctx="the authored object must reach the role's rights resource")

    # No `language`: the configuration default code, which TestConfiguration declares as "en".
    default_names = [right for obj, right, _v in _matrix_rows(_read_role(role_fqn))
                     if obj == "Catalog.Catalog"]
    assert default_names == [_RIGHT_READ], (
        "the default-language read must name the right %r; it named %r"
        % (_RIGHT_READ, default_names))

    ru_names = [right for obj, right, _v in _matrix_rows(_read_role(role_fqn, language="ru"))
                if obj == "Catalog.Catalog"]
    assert ru_names == [_RIGHT_READ_RU], (
        "the language='ru' read must name the same right by its Russian platform name; it named "
        "%r (a fallback to the English %r means the code never reached the reader)"
        % (ru_names, _RIGHT_READ))


# ---------------------------------------------------------------------------
# The Object cell of a subordinate target (#685)
# ---------------------------------------------------------------------------

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_role_rights_read_attribute_row_carries_its_full_address():
    """A right on an ATTRIBUTE is listed under the attribute's full address, not the catalog's.

    The issue's reproduction (#685): a role grants Read on a catalog and View on one of its
    attributes. On disk Rights.rights holds two distinct `<object>` nodes, but the reader used to
    name a non-top target by its TOP object's FQN, so both rows read `Catalog.<C>` and the attribute
    row could not be told from a right on the catalog itself. The Object cell is now the address
    modify_metadata accepts in `rights[].object`, and the test proves that symmetry by feeding the
    cell it READ back into a write: `unset` on the attribute equals its default on a fresh role
    (setForAttributesByDefault is false - see this module's PLATFORM TRUTH, last paragraph), so the platform
    prunes the cell and drops the emptied object node, and the second read no longer lists it while
    the catalog's row stays.

    Cells are pinned whole (object + right + value), never as substrings: the catalog's FQN is a
    prefix of the attribute's address, so a substring check could not tell the two rows apart.
    Everything this test creates (catalog, attribute, role) is reverted by the write-metadata reset."""
    role_name = "E2ERoleSubordinateAddress"
    role_fqn = _seed_role(role_name)
    catalog_fqn = _seed_catalog("E2ERightsAddrCatalog")
    attribute_fqn = catalog_fqn + ".Attribute.Kod2"
    r = call("create_metadata", {"projectName": PROJECT, "fqn": attribute_fqn})
    assert_ok(r, "seed " + attribute_fqn)
    wait_for_project_ready()

    _write_rights(role_fqn, [
        {"object": catalog_fqn, "right": _RIGHT_READ, "value": "set"},
        {"object": attribute_fqn, "right": "View", "value": "set"},
    ])
    poll_disk_contains(_rights_file(role_name), "<name>%s</name>" % attribute_fqn,
                       ctx="the attribute's own object node must reach the role's rights resource")
    poll_disk_contains(_rights_file(role_name), "<name>%s</name>" % catalog_fqn,
                       ctx="the catalog's object node must reach the role's rights resource")

    rows = _matrix_rows(_read_role(role_fqn, full=True))
    assert _cell(rows, catalog_fqn, _RIGHT_READ) == _ALLOWED, (
        "the catalog's right must stay under the catalog's FQN; rows were %r" % (rows,))
    assert _cell(rows, attribute_fqn, "View") == _ALLOWED, (
        "the attribute's right must be listed under its full address %r; rows were %r"
        % (attribute_fqn, rows))
    assert _cell(rows, catalog_fqn, "View") is None, (
        "the attribute's View right must not be filed under the catalog's FQN; rows were %r" % (rows,))
    assert attribute_fqn in _matrix_objects(rows) and catalog_fqn in _matrix_objects(rows), (
        "the two targets must render two DISTINCT Object cells; objects were %r"
        % (_matrix_objects(rows),))

    # Read -> write symmetry: the Object cell exactly as it was READ is a valid rights[].object.
    read_address = [obj for obj, right, _v in rows if right == "View"]
    assert read_address == [attribute_fqn], (
        "exactly one View row, named by the attribute's address, was expected; got %r" % (read_address,))
    _write_rights(role_fqn, [{"object": read_address[0], "right": "View", "value": "unset"}])
    poll_disk_lacks(_rights_file(role_name), "<name>%s</name>" % attribute_fqn,
                    ctx="unset equals the attribute's default on a fresh role, so the platform must "
                        "prune the cell and drop the emptied object node")

    after = _matrix_rows(_read_role(role_fqn, full=True))
    assert _cell(after, attribute_fqn, "View") is None, (
        "the right removed through the address the reader printed must be gone; rows were %r" % (after,))
    assert _cell(after, catalog_fqn, _RIGHT_READ) == _ALLOWED, (
        "removing the attribute's right must leave the catalog's right in place; rows were %r" % (after,))
