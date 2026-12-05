"""
e2e tests for modify_metadata WRITING a role's access rights - the `rights` / `roleProperties`
payload on a `Role.<Name>` FQN (#454), including the first write on a freshly created role.

#452: the writer once materialised a RoleDescription without registering it as a BM top object, so
the first rights write on a role with no model died with `Failed to persist reference value
...RoleDescriptionImpl@<hash>`. A role created through create_metadata now already owns a registered,
empty rights model. These tests therefore prove the reachable first-write path without relying on
file creation: before the write, both the rendered matrix and the existing `Rights.rights` resource
are required to carry NO row for the guarded object; afterwards, both must carry the authored cell.
No assertion can be satisfied merely because create_metadata produced the empty resource first.

WHAT THE PLATFORM DOES WITH A RIGHT VALUE (measured in RightsModelUtil, EDT 2026.2 - not assumed).
AddRightValuesTask calls `changeObjectRight(newValue, defaultValue, ...)`, and
`getDefaultRightValue` derives that default from the ROLE's own flags: `setForNewObjects` for a
top object, `setForAttributesByDefault` for an attribute / tabular section / dimension /
resource. A value EQUAL to the default is not authored at all - an existing cell is DELETED and
an emptied object node removed. A freshly created role has both flags false (a deliberate
choice: seeding them true would turn a caller's `value:"set"` on a top object into a pruned
no-op reported as success), so `set` is authored while `unset` IS the default and prunes. That
is why the round-trip test flips `setForNewObjects` to true before it denies the right: without
the flip the second write would erase the cell and "denied" could never appear, on any build.

reset: kind="write-metadata" -> reset_fixture()+reset_model() after each test.

FIXTURE TRUTH (TestConfiguration, English Names)
  - TestConfiguration ships NO `src/Roles/` folder at all. There is no role to reuse and no rights
    matrix to read, so every test here SEEDS ITS OWN role with create_metadata. The seeded role and
    its empty rights resource are reverted by the write-metadata reset.
  - The only role that exists anywhere in the fixtures (`tests_DefaultRole`) lives in the `tests`
    EXTENSION project, which the per-test reset_fixture does NOT cover and which the PROJECT_DIR-
    scoped disk helpers cannot address. Nothing here may write into it.
  - Catalog.Catalog is the guarded object: the fixture's only catalog, and a TOP object, so its
    default right value comes from `setForNewObjects` (see above), not from
    `setForAttributesByDefault`.
  - A role's rights live in their OWN resource beside the role's .mdo, at
    `src/Roles/<Name>/Rights.rights` - not inside `<Name>.mdo`. Positive disk assertions poll that
    exact file; refusal/setup assertions read it directly and require the guarded object to be absent.
    poll_diff_contains is never used because a role write touches more than one file.
  - The on-disk shape is the v8 roles XML (`http://v8.1c.ru/8.2/roles`), where the object node is
    `<object><name>FQN</name><right><name>Read</name><value>true</value></right></object>` and the
    RightValue enum literals serialize as `true` (Set) / `false` (Unset) / `provided` (Provided).
    The right's name is stored in its invariant ENGLISH form whatever language the caller used.
"""

import os
import xml.etree.ElementTree as ET

from harness import (
    call,
    read_disk,
    read_fixture_file,
    TESTS_PROJECT,
    TESTS_PROJECT_REL,
    restore_extension_fixture,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_disk_lacks,
    assert_tree_unchanged,
    poll_disk_contains,
    poll_disk_contains_all,
    split_markdown_row,
    tree_snapshot,
    wait_for_project_ready,
    e2e_test,
    PROJECT,
    PROJECT_DIR,
)

# The guarded object every test grants/denies a right on: the fixture's only Catalog, and a TOP
# object (so its default right value follows setForNewObjects - see the module docstring).
GUARDED_OBJECT = "Catalog.Catalog"

# "Read" written in Russian, spelled from code points so this source file stays pure ASCII:
# U+0427 U+0442 U+0435 U+043D U+0438 U+0435. The `right` name is bilingual on the way IN
# (RoleRightsWriter matches Right.getName() OR Right.getNameRu()), which one test drives directly.
RIGHT_READ_RU = "\u0427\u0442\u0435\u043d\u0438\u0435"

# The matrix table's header row, skipped when the rendered table is parsed back into triples.
_MATRIX_HEADER = ["Object", "Right", "Value"]


def _seed_role(name):
    """create_metadata a fresh Role and return its FQN.

    A role created this way already has an empty rights model and its own Rights.rights resource."""
    fqn = "Role." + name
    r = call("create_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(r, "seed role " + fqn)
    poll_disk_contains(_rights_file(name), "<setForNewObjects>",
                       ctx="create_metadata must export the seeded role's empty rights resource")
    wait_for_project_ready()
    return fqn


def _rights_file(name):
    """The role's rights resource, relative to the project dir (the PROJECT_DIR-scoped helpers'
    address space) - a SEPARATE file from the role's own .mdo."""
    return "src/Roles/%s/Rights.rights" % name


def _rights_file_text(name):
    """The role's existing Rights.rights exactly as it is on disk right now.

    Failing when the file is missing prevents an absent resource from satisfying a guarded-object
    absence assertion by accident."""
    full = os.path.join(PROJECT_DIR, *_rights_file(name).split("/"))
    if not os.path.isfile(full):
        raise AssertionError("the seeded role's rights resource does not exist: %s" % _rights_file(name))
    with open(full, encoding="utf-8", errors="replace") as f:
        return f.read()


def _details(fqn):
    """The default (non-full, default-language) get_metadata_details render of one Role FQN.

    For a Role FQN the whole rendered section IS the rights document, so no slicing is needed
    before the section helpers below. The read-side options (full / language /
    roleObjectOffset) belong to test_get_metadata_details_role.py and are deliberately not
    exercised from here: this file is about what the WRITE put there."""
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
    assert_ok(r, "get_metadata_details for " + fqn)
    return r.text or ""


def _matrix_rows(text):
    """The `## Rights matrix` table as a list of (object, right, value) triples.

    Scoped to that section - the document also renders `## Properties`, `## Row-level security
    (RLS)` and `## RLS templates`, and a whole-document scan for a 3-cell row would let another
    table's shape decide the verdict. Rows are split with the shared escape-aware parser
    (harness.split_markdown_row, pinned by test_markdown_table.py): a metadata FQN cannot contain a
    '|', but production escapes cells unconditionally and a naive split would silently reshape a
    row the moment anything rendered here ever could."""
    parts = text.split("## Rights matrix", 1)
    if len(parts) < 2:
        return []
    body = parts[1].split("\n## ", 1)[0]
    rows = []
    for line in body.splitlines():
        cells = split_markdown_row(line)
        if len(cells) != 3 or cells == _MATRIX_HEADER or set(cells) == {"---"}:
            continue
        rows.append(tuple(cells))
    return rows


# ──────────────────────────────────────────────────────────────────────────────
# FIRST WRITE — the empty rights resource created with the role gains its first cell
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_rights_first_write_on_a_freshly_created_role_lands_on_disk():
    """A role created by create_metadata must accept its first rights write end to end.

    The steps are ordered so that a failure cannot be misread. The role is first PROVEN to have a
    rendered empty matrix and an existing rights resource that neither carries the guarded object.
    Then the call must report success AND `persisted` - the matrix is its own BM resource with its own
    FQN, so a write that reached the model but not the disk would otherwise pass. Only then must the
    file and the reader both carry the new cell. A create that omitted the resource fails setup; a
    modify that did not author the cell fails the postconditions."""
    name = "E2ERoleRightsFresh"
    fqn = _seed_role(name)

    before = _details(fqn)
    assert_contains(before, "## Rights matrix",
                    "a freshly created role must render its concrete empty rights model")
    before_rows = _matrix_rows(before)
    assert all(obj != GUARDED_OBJECT for obj, _right, _value in before_rows), (
        "setup: the guarded object must have no pre-existing matrix row; rows were %r" % before_rows)
    assert_not_contains(_rights_file_text(name), GUARDED_OBJECT,
                        "setup: the existing rights resource must not already carry the guarded "
                        "object this call is meant to add")

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "rights": [{"object": GUARDED_OBJECT, "right": "Read", "value": "set"}],
    })
    assert_ok(r, "the FIRST rights write on a freshly created role")
    structured = r.structured or {}
    assert structured.get("persisted") is True, (
        "the rights write must report persisted=true: the matrix lives in its own resource and is "
        "force-exported by its own FQN, so persistence is a separate claim from success: %r"
        % (structured,))
    assert (structured.get("applied") or {}).get("rights") == 1, \
        "exactly one rights entry must be reported applied: %r" % (structured,)

    poll_disk_contains(_rights_file(name), "<name>%s</name>" % GUARDED_OBJECT,
                       ctx="the guarded object must reach the role's own rights resource")
    poll_disk_contains(_rights_file(name), "<value>true</value>",
                       ctx="a granted right serializes as the 'true' RightValue literal")

    after = _details(fqn)
    assert_contains(after, "## Properties",
                    "a role with a rights model renders its three role-property booleans")
    assert (GUARDED_OBJECT, "Read", "allowed") in _matrix_rows(after), \
        "the granted right must read back as an 'allowed' matrix row:\n%s" % after


# ──────────────────────────────────────────────────────────────────────────────
# #471 — every rights entry, including its RLS fields, resolves before any commit
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_rights_bad_rls_field_refuses_without_granting_the_right():
    """#471: an RLS-field resolution refusal must not leave the right value committed.

    The object, right and RLS condition are valid; only the requested field name is bogus. Before
    the fix the value task committed first, then field resolution refused the call, so the caller saw
    an error while get_metadata_details exposed a silently widened `allowed` right. The read-back is
    therefore the central assertion: this test must fail if the writer merely preserves the error
    message while still granting the right."""
    name = "E2ERoleRightsBadRlsField"
    fqn = _seed_role(name)
    bogus_field = "E2EFieldThatDoesNotExist"
    before = tree_snapshot()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "rights": [{
            "object": GUARDED_OBJECT,
            "right": "Read",
            "value": "set",
            "rls": "WHERE TRUE",
            "rlsFields": [bogus_field],
        }],
    })
    e = assert_error(r, "an unknown RLS field on an otherwise valid rights entry")
    assert_error_quality(e, names=[bogus_field], suggests=["rlsFields"],
                         ctx="the refusal must name the bad field and explain how to request a "
                             "whole-object restriction instead")

    assert_not_contains(_rights_file_text(name), GUARDED_OBJECT,
                        "the refusal must not add the guarded object's cell to the existing rights "
                        "resource")
    after = _details(fqn)
    assert_contains(after, "## Rights matrix",
                    "the refusal must leave the fresh role's empty rights model readable")
    after_rows = _matrix_rows(after)
    assert all(obj != GUARDED_OBJECT for obj, _right, _value in after_rows), (
        "the refused call must leave NO row for %s; matrix rows were %r"
        % (GUARDED_OBJECT, after_rows))
    assert_tree_unchanged(before,
                          "the RLS-field refusal must leave the seeded role byte-for-byte unchanged")


# ──────────────────────────────────────────────────────────────────────────────
# Round trip — grant, then deny the SAME object+right; each proven in the reader
# AND in the file on disk
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_rights_round_trip_grant_then_deny():
    """set -> `allowed` + `<value>true</value>`, then unset -> `denied` + `<value>false</value>`.

    The `setForNewObjects` flip in the middle is neither decoration nor a second subject: a value
    equal to the guarded object's DEFAULT right value is PRUNED by the platform instead of authored
    (RightsModelUtil.changeObjectRight deletes the existing cell and drops the emptied object node),
    and a fresh role's default for a top object is UNSET. Denying without the flip would therefore
    erase the cell on every build, and this test would be measuring the wrong thing while looking
    green in the reader ("no non-default rights" is not "denied", but a weaker assertion would not
    have noticed). The flip is asserted to have LANDED before the denial is attempted, so a failing
    denial can never be blamed on a flag that never changed.

    The second write also exercises the UPDATE branch (an existing cell whose value changes in
    place), which is why the file is required to no longer carry the granted value afterwards."""
    name = "E2ERoleRightsRoundTrip"
    fqn = _seed_role(name)
    rel = _rights_file(name)

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "rights": [{"object": GUARDED_OBJECT, "right": "Read", "value": "set"}],
    })
    assert_ok(r, "grant Read on " + GUARDED_OBJECT)
    poll_disk_contains(rel, "<value>true</value>",
                       ctx="the granted right must land in the role's rights resource")
    assert (GUARDED_OBJECT, "Read", "allowed") in _matrix_rows(_details(fqn)), \
        "the granted right must read back as 'allowed' before it is denied"

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "roleProperties": {"setForNewObjects": True},
    })
    assert_ok(r, "flip setForNewObjects so that 'unset' stops being the default value")
    poll_disk_contains(rel, "<setForNewObjects>true</setForNewObjects>",
                       ctx="the flag flip must be on disk BEFORE the denial is attempted - "
                           "otherwise the denial equals the default and the platform prunes the "
                           "cell instead of authoring it")

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "rights": [{"object": GUARDED_OBJECT, "right": "Read", "value": "unset"}],
    })
    assert_ok(r, "deny Read on " + GUARDED_OBJECT)
    poll_disk_contains(rel, "<value>false</value>",
                       ctx="a denied right serializes as the 'false' RightValue literal")
    assert_disk_lacks(rel, "<value>true</value>",
                      ctx="the existing cell must be UPDATED in place, not left standing beside a "
                          "second one (the poll above already synchronised with the export, so "
                          "this reads a settled file)")
    assert (GUARDED_OBJECT, "Read", "denied") in _matrix_rows(_details(fqn)), \
        "the denied right must read back as a 'denied' matrix row, not vanish from the matrix"


# ──────────────────────────────────────────────────────────────────────────────
# Bilingual — the `right` name is accepted in Russian and normalized on the way out
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_rights_accepts_a_russian_right_name():
    """A right addressed in Russian resolves to the same platform right as its English name.

    Both halves are asserted, because either alone would be weak: that the WRITE resolved the name
    is proven on disk, where the platform stores the invariant English form regardless of the
    language the caller used (so a build that stored the caller's string verbatim would fail here);
    that the READ is not merely echoing it back is proven by the default-language render, which must
    show the English name and must NOT contain the Russian one anywhere in the document."""
    name = "E2ERoleRightsBilingual"
    fqn = _seed_role(name)

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "rights": [{"object": GUARDED_OBJECT, "right": RIGHT_READ_RU, "value": "set"}],
    })
    assert_ok(r, "grant the Russian-named Read right")
    poll_disk_contains(_rights_file(name), "<name>Read</name>",
                       ctx="the rights resource stores the invariant English right name, whichever "
                           "language the caller addressed it in")

    text = _details(fqn)
    assert (GUARDED_OBJECT, "Read", "allowed") in _matrix_rows(text), \
        "the right granted under its Russian name must read back as the English 'Read':\n%s" % text
    assert_not_contains(text, RIGHT_READ_RU,
                        "the default-language read of an 'en' configuration must render the "
                        "English right name, not the Russian one the write was addressed with")


# ──────────────────────────────────────────────────────────────────────────────
# #897 — a right on a NESTED subsystem, addressed by its chain
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_rights_on_a_nested_subsystem_store_its_whole_chain():
    """`rights[].object` = `Subsystem.<Parent>.Subsystem.<Child>` grants the right on the CHILD.

    Before #897 the writer resolved the object through the containment grammar, which has no step to
    a nested subsystem, and refused with "Object not found ... Did you mean: <Parent>?". EDT itself
    stores such a right under the WHOLE chain, every token English
    (`<object><name>Subsystem.P.Subsystem.C</name><right><name>View</name>...`), so the disk
    assertion pins that exact element - a right granted on the parent instead would carry
    `<name>Subsystem.P</name>` and fail it. The object is addressed with Russian type tokens to prove
    the chain is bilingual on the way in and canonical on the way out."""
    parent, child = "Subsystem", "E2ERightsNested"
    chain = "Subsystem.%s.Subsystem.%s" % (parent, child)
    chain_ru = "Подсистема.%s." \
               "Подсистема.%s" % (parent, child)
    r = call("create_metadata", {"projectName": PROJECT, "fqn": chain})
    assert_ok(r, "seed the nested subsystem " + chain)
    wait_for_project_ready()
    name = "E2ERoleRightsNestedSub"
    fqn = _seed_role(name)
    assert_not_contains(_rights_file_text(name), child,
                        "setup: the fresh rights resource must not already name the nested subsystem")

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "rights": [{"object": chain_ru, "right": "View", "value": "set"}],
    })
    assert_ok(r, "grant View on the nested subsystem")
    assert (r.structured or {}).get("persisted") is True, \
        "the rights write must report persisted=true: %r" % (r.structured,)
    poll_disk_contains(_rights_file(name), "<name>%s</name>" % chain,
                       ctx="the right is stored under the nested subsystem's whole chain, as EDT "
                           "stores it")
    assert_disk_lacks(_rights_file(name), "<name>Subsystem.%s</name>" % parent,
                      ctx="the right must not land on the parent subsystem")
    assert (chain, "View", "allowed") in _matrix_rows(_details(fqn)), \
        "the granted right must read back under the full chain as an 'allowed' matrix row"


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_rights_on_a_missing_nested_chain_teach_the_chain():
    """A chain that names no subsystem is refused with the subsystem addressing text, not the
    "Did you mean: <Parent>" of the leading Type.Name pair, which offers a different subsystem."""
    name = "E2ERoleRightsNestedMiss"
    fqn = _seed_role(name)
    missing = "Subsystem.Subsystem.Subsystem.E2ENoSuchNestedRights"
    before = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "rights": [{"object": missing, "right": "View", "value": "set"}],
    })
    e = assert_error(r, "a right on a nested chain that names no subsystem")
    assert_error_quality(e, names=[missing],
                         suggests=["'Subsystem.<Parent>.Subsystem.<Child>'", "list_subsystems"],
                         ctx="the refusal names the address and teaches the chain")
    assert_not_contains(e, "Did you mean", "the parent is not a suggestion for a missing child")
    assert_tree_unchanged(before, "a refused rights write must leave the seeded role unchanged")


# ──────────────────────────────────────────────────────────────────────────────
# Negative — a role payload cannot ride along with a generic properties change
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_rights_combined_with_properties_is_refused_and_writes_nothing():
    """A `rights` payload combined with a generic `properties` change is refused, and the refusal
    writes NOTHING - neither half of the call is applied.

    The "changed nothing" claim is measured from a snapshot taken AFTER the seed, not from HEAD:
    seeding the role legitimately dirties the tree, so plain assert_no_diff here would fail on the
    setup instead of on the operation under test (harness.tree_snapshot exists for exactly this
    shape). The existing rights resource is additionally required to carry no guarded-object cell,
    which is the specific thing a half-applied call would have added."""
    name = "E2ERoleRightsMixed"
    fqn = _seed_role(name)

    before = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "comment", "value": "must not be applied"}],
        "rights": [{"object": GUARDED_OBJECT, "right": "Read", "value": "set"}],
    })
    e = assert_error(r, "a role rights payload combined with a generic properties change")
    assert_error_quality(e, names=["properties"], suggests=["separately"],
                         ctx="the refusal must name the payload that cannot be mixed and say what "
                             "to do instead (set the role's own properties in a separate call)")

    assert_not_contains(_rights_file_text(name), GUARDED_OBJECT,
                        "a refused mixed payload must not add the guarded object's cell to the "
                        "existing rights resource")
    assert_tree_unchanged(before,
                          "a refused role rights write must leave the project byte-for-byte as the "
                          "seed left it")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_rights_two_valid_rights_commit_in_a_single_call():
    """Two rights on ONE object submitted in a single call must both land - the per-right plan
    applies each entry through its own AddRightValuesTask, so a regression that drops the second
    entry (e.g. the sorter NPE workaround family) shows up here first."""
    name = "E2ERoleRightsMulti"
    fqn = _seed_role(name)

    before_rows = _matrix_rows(_details(fqn))
    assert all(obj != GUARDED_OBJECT for obj, _right, _value in before_rows), (
        "setup: the guarded object must have no pre-existing matrix row; rows were %r" % before_rows)
    assert_not_contains(_rights_file_text(name), GUARDED_OBJECT,
                        "setup: the rights resource must not already carry the guarded object")

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "rights": [
            {"object": GUARDED_OBJECT, "right": "Read", "value": "set"},
            {"object": GUARDED_OBJECT, "right": "Update", "value": "set"},
        ],
    })
    assert_ok(r, "two valid rights on one object in a single call")
    structured = r.structured or {}
    assert (structured.get("applied") or {}).get("rights") == 2, \
        "both rights entries must be reported applied: %r" % (structured,)

    text = poll_disk_contains_all(
        _rights_file(name),
        ["<name>%s</name>" % GUARDED_OBJECT, "<name>Read</name>", "<name>Update</name>"],
        ctx="the guarded object and both rights must land on disk in one export")
    after_rows = _matrix_rows(_details(fqn))
    got = sorted((obj, right) for obj, right, _value in after_rows if obj == GUARDED_OBJECT)
    assert got == [(GUARDED_OBJECT, "Read"), (GUARDED_OBJECT, "Update")], \
        "both rights must render in the matrix: %r" % (got,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_rights_out_of_class_right_is_refused_and_writes_nothing():
    """Class-scoped resolution: a right the object's class does not carry (Use belongs to HTTP/web
    services, not to catalogs) must be REFUSED before any write, with the refusal naming the
    rejected right and the class's own rights; the role must stay unchanged on disk and in the
    rendered matrix. Before the per-class fix this call committed an inapplicable right that later
    tripped the platform's rights sorter."""
    name = "E2ERoleRightsOutOfClass"
    fqn = _seed_role(name)

    before = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "rights": [{"object": GUARDED_OBJECT, "right": "Use", "value": "set"}],
    })
    e = assert_error(r, "a Use right addressed at a catalog (Use belongs to services, not catalogs)")
    assert_error_quality(e, names=["Use"],
                         ctx="the refusal must name the rejected right (Use) and the object, and "
                             "list the rights the catalog actually carries")

    assert_not_contains(_rights_file_text(name), GUARDED_OBJECT,
                        "a refused out-of-class right must not add the guarded object's cell")
    assert_tree_unchanged(before,
                          "a refused out-of-class write must leave the project byte-for-byte as the "
                          "seed left it")
    rows = _matrix_rows(_details(fqn))
    assert all(obj != GUARDED_OBJECT for obj, _right, _value in rows), (
        "the refused right must not render in the role's matrix; rows were %r" % rows)


# #1038: copy restriction templates without resending their condition text.
_ROLE_NS_1038 = {"r": "http://v8.1c.ru/8.2/roles"}


def _template_disk_1038(name, fixture_rel=None):
    text = (read_fixture_file(fixture_rel, _rights_file(name)) if fixture_rel
            else read_disk(_rights_file(name)))
    root = ET.fromstring(text)
    templates = root.findall("r:restrictionTemplate", _ROLE_NS_1038)
    return {item.find("r:name", _ROLE_NS_1038).text:
            item.find("r:condition", _ROLE_NS_1038).text or "" for item in templates}


def _write_templates_1038(fqn, templates, project=None, **payload):
    return call("modify_metadata", {"projectName": project or PROJECT, "fqn": fqn,
                                    "templates": templates, **payload})


def _assert_template_model_1038(fqn, name, condition, project=None):
    result = call("get_metadata_details", {"projectName": project or PROJECT, "objectFqns": [fqn]})
    assert_ok(result, "read back copied RLS template")
    rows = [split_markdown_row(line) for line in result.text.splitlines()]
    expected = [name, condition.replace("\n", " ").replace("\r", "").strip()]
    assert expected in rows, "template model must carry the copied name and full condition"


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_template_1038_same_project_exact_text_retry_and_edit():
    source_name, target_name = "E2EИсточник1038", "E2ETemplateTarget1038"
    source, target = _seed_role(source_name), _seed_role(target_name)
    name = "ДляОбъекта(ПолеОбъекта)"
    condition = ('// Сохранить текст | \"значение\"\n' * 420) + "ГДЕ Истина\n// END1038"
    assert_ok(_write_templates_1038(source, [{"name": name, "condition": condition}]), "seed source template")
    assert _template_disk_1038(source_name) == {name: condition}
    source_before = _rights_file_text(source_name)

    entry = {"name": name, "fromRole": "Роль." + source_name}
    copied = _write_templates_1038(target, [entry])
    assert_ok(copied, "copy by Russian type token and Cyrillic programmatic Name")
    assert copied.structured["applied"]["templates"] == 1, copied.structured
    assert _template_disk_1038(target_name) == {name: condition}  # BEFORE another MCP call
    _assert_template_model_1038(target, name, condition)

    before = tree_snapshot()
    path = os.path.join(PROJECT_DIR, *_rights_file(target_name).split("/"))
    mtime = os.stat(path).st_mtime_ns
    entry["fromRole"] = source  # Same source addressed with the English type token.
    retry = _write_templates_1038(target, [entry])
    assert_ok(retry, "identical add is a successful no-op")
    assert retry.structured["applied"]["templates"] == 1, retry.structured
    assert retry.structured["persisted"] is False, retry.structured
    assert os.stat(path).st_mtime_ns == mtime, "identical add must not rewrite Rights.rights"
    assert_tree_unchanged(before, "identical add changes no disk bytes")

    replacement = "WHERE Ref.Owner = &Owner\n// ExplicitEdit1038"
    assert_ok(_write_templates_1038(source, [{"op": "edit", "name": name, "condition": replacement}]),
              "change the source condition")
    assert _template_disk_1038(source_name) == {name: replacement}
    assert _template_disk_1038(target_name) == {name: condition}, "copy must not retain a live source reference"
    entry["op"] = "edit"
    assert_ok(_write_templates_1038(target, [entry]), "explicit edit replaces the copied condition")
    assert _template_disk_1038(target_name) == {name: replacement}
    _assert_template_model_1038(target, name, replacement)
    assert source_before != _rights_file_text(source_name), "setup must really have edited the source"


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_template_1038_cross_project_from_name_into_extension():
    source_name, target_name = "E2ETemplateBase1038", "E2ETemplateExtension1038"
    source = _seed_role(source_name)
    condition = 'WHERE Ref.Code = "Exact|Value"\n// CrossProject1038'
    assert_ok(_write_templates_1038(source, [{"name": "Original", "condition": condition}]),
              "seed base-project template")
    assert _template_disk_1038(source_name) == {"Original": condition}
    source_before = tree_snapshot()
    try:
        target = "Role." + target_name
        assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT, "fqn": target}), "seed extension role")
        wait_for_project_ready()
        result = _write_templates_1038(target, [{"name": "Renamed", "fromRole": source,
                                               "fromProject": PROJECT, "fromName": "Original"}],
                                       project=TESTS_PROJECT)
        assert_ok(result, "copy from base project into extension with a different target name")
        assert result.structured["applied"]["templates"] == 1, result.structured
        assert _template_disk_1038(target_name, TESTS_PROJECT_REL) == {"Renamed": condition}
        _assert_template_model_1038(target, "Renamed", condition, project=TESTS_PROJECT)
        assert_tree_unchanged(source_before, "cross-project copy never writes to the base project")
    finally:
        restore_extension_fixture("#1038 cross-project template copy")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_template_1038_missing_sources_refuse_before_any_write():
    source_name, target_name = "E2ETemplateSourceMissing1038", "E2ETemplateAtomic1038"
    source, target = _seed_role(source_name), _seed_role(target_name)
    cases = [
        ({"fromRole": "Role.E2ENoSource1038"}, "E2ENoSource1038", "get_metadata_objects"),
        ({"fromRole": source, "fromProject": "E2ENoProject1038"}, "E2ENoProject1038", "list_projects"),
        ({"fromRole": source, "fromName": "E2ENoTemplate1038"}, "E2ENoTemplate1038", "get_metadata_details"),
        ({"fromRole": "Catalog.Catalog"}, "Catalog.Catalog", "get_metadata_objects"),
    ]
    for fields, bad_value, suggestion in cases:
        before = tree_snapshot()
        result = _write_templates_1038(target, [{"name": "Earlier", "condition": "WHERE TRUE"},
                                               {"name": "Copied", **fields}],
                                       rights=[{"object": GUARDED_OBJECT, "right": "Read", "value": "set"}])
        error = assert_error(result, "missing or invalid template source")
        assert_error_quality(error, names=[bad_value], suggests=[suggestion])
        assert_tree_unchanged(before, "source resolution refuses before earlier templates or rights commit")
        assert _template_disk_1038(target_name) == {}
        details = _details(target)
        assert all(obj != GUARDED_OBJECT for obj, _right, _value in _matrix_rows(details)), details
        assert_not_contains(details, "Earlier", "earlier template must not reach the model")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_template_1038_conflict_and_payload_validation_are_atomic():
    source_name, target_name = "E2ETemplateSourceConflict1038", "E2ETemplateConflict1038"
    source, target = _seed_role(source_name), _seed_role(target_name)
    assert_ok(_write_templates_1038(source, [{"name": "T", "condition": "WHERE TRUE"}]), "seed source")
    assert_ok(_write_templates_1038(target, [{"name": "T", "condition": "WHERE FALSE"}]), "seed target")
    assert _template_disk_1038(target_name) == {"T": "WHERE FALSE"}
    cases = [
        ({"name": "T", "fromRole": source}, "T", "edit"),
        ({"name": "T", "fromRole": source, "condition": "WHERE TRUE"}, "fromRole", "only one"),
        ({"name": "T"}, "condition", "supply"),
        ({"name": "T", "condition": "C", "fromProject": PROJECT}, "fromProject", "fromRole"),
        ({"name": "T", "condition": "C", "fromName": "Other"}, "fromName", "fromRole"),
        ({"op": "delete", "name": "T", "fromRole": source}, "delete", "omit"),
    ]
    for entry, bad_value, suggestion in cases:
        before = tree_snapshot()
        result = _write_templates_1038(target, [{"name": "Earlier", "condition": "WHERE TRUE"}, entry],
                                       rights=[{"object": GUARDED_OBJECT, "right": "Read", "value": "set"}])
        error = assert_error(result, "conflicting or invalid template payload")
        assert_error_quality(error, names=[bad_value], suggests=[suggestion])
        assert_tree_unchanged(before, "template refusal leaves the whole mixed call unchanged")
        assert _template_disk_1038(target_name) == {"T": "WHERE FALSE"}
        _assert_template_model_1038(target, "T", "WHERE FALSE")
