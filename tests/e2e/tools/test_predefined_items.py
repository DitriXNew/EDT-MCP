"""
e2e tests for PREDEFINED-item authoring (#293): create_metadata / modify_metadata /
delete_metadata / get_metadata_details on a dedicated FQN grammar

    <OwnerType>.<OwnerName>.Predefined.<ItemName>

OwnerType in {Catalog, ChartOfCharacteristicTypes}. This is a deliberately CROSS-TOOL
file (the documented one-file-per-tool exception, like test_extension_coverage.py /
test_dcs.py): the feature spans five existing tools (rename_metadata_object since #983), each of which
already has its own primary per-tool file — this file's tool= tags match those real,
already-covered tool names, so it adds DEPTH for this one feature rather than
duplicating each tool's general contract tests.

ARCHITECTURE (see the frozen spec, .claude/work/293-predefined/spec.md,
"PLAN-REVIEW CORRECTIONS"): the predefined content is a PLAIN EMF CONTAINMENT on the
owner (`MdClass.xcore`: `contains CatalogPredefined predefined`), not a separate
external-property top object. There is therefore no separate content resource to
attach; the owner's OWN FQN is force-exported. The owner's xcore comment notes the
original XML layout "is held in another resource" — the platform serializer MAY still
split the predefined items into a sibling `Predefined.xml` next to the owner's `.mdo`,
or inline them — this is the serializer's business. The disk assertion below therefore
does NOT hardcode a filename: it walks the owner's whole `src/Catalogs/<Name>/`
subtree and accepts a hit in ANY file (tolerates either layout).

No autonumbering: an omitted `code` is left UNSET (never invented). `code` is STRICT
JSON-typed, matched to the owner's code type (a Catalog's String/Number `codeType`; a
ChartOfCharacteristicTypes' plain String). A fresh Catalog created via create_metadata
gets the SAME "New"-wizard defaults create_metadata's top-level path always produces
(codeType=String, codeLength=9) — the happy-path code value below is chosen to fit.

Fixture: NO Catalog / ChartOfCharacteristicTypes with predefined items ships in
TestConfiguration, so every test SEEDS its own fresh top object with create_metadata
first (reverted by the write-metadata reset like every other seeded-object test in
this suite).

reset: kind="write-metadata" -> the orchestrator runs reset_fixture()+reset_model()
after each test.
"""

import os
import re
import time
import xml.etree.ElementTree as ET

from harness import (
    call,
    rename_call,
    read_disk,
    read_fixture_file,
    restore_extension_fixture,
    poll_disk_contains,
    settle_or_fail,
    split_markdown_row,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_no_diff,
    assert_tree_unchanged,
    poll_diff_contains,
    tree_snapshot,
    wait_for_project_ready,
    e2e_test,
    PROJECT,
    PROJECT_DIR,
    TESTS_PROJECT,
    TESTS_PROJECT_REL,
    _fail,
)


def _seed_catalog(name):
    """Creates a fresh Catalog top object (the EDT 'New'-wizard defaults: codeType=String,
    codeLength=9) and waits for the derived-data rebuild to settle, so the predefined-item
    creates right after it do not hit the transient BUILDING write-guard."""
    r = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog." + name})
    assert_ok(r, "seed catalog Catalog." + name)
    settle_or_fail("seed Catalog." + name)
    return "Catalog." + name


def _seed_characteristic_types(name):
    r = call("create_metadata", {"projectName": PROJECT, "fqn": "ChartOfCharacteristicTypes." + name})
    assert_ok(r, "seed ChartOfCharacteristicTypes." + name)
    settle_or_fail("seed ChartOfCharacteristicTypes." + name)
    return "ChartOfCharacteristicTypes." + name


def _poll_name_under_catalog_dir(catalog_name, needle, timeout=15):
    """Polls the owner's WHOLE on-disk subtree (src/Catalogs/<Name>/) for `needle` in ANY
    file — tolerates the predefined content landing inline in the owner's own .mdo OR split
    into a sibling Predefined.xml (the serializer's choice, per the xcore comment); the item
    name must appear in SOME file either way. Never hardcodes a filename."""
    base = os.path.join(PROJECT_DIR, "src", "Catalogs", catalog_name)
    deadline = time.time() + timeout
    while time.time() < deadline:
        if os.path.isdir(base):
            for root, _dirs, files in os.walk(base):
                for fn in files:
                    full = os.path.join(root, fn)
                    try:
                        with open(full, encoding="utf-8", errors="replace") as f:
                            if needle in f.read():
                                return
                    except OSError:
                        pass
        time.sleep(0.5)
    _fail("expected %r to appear in SOME file under src/Catalogs/%s/ but it did not "
          "(checked for %ds)" % (needle, catalog_name, timeout))


# ══════════════════════════════════════════════════════════════════════════════
# Happy path: seed -> create folder -> create item (parent + code + description) ->
# details (owner section + item FQN) -> modify -> delete -> details no longer shows it
# ══════════════════════════════════════════════════════════════════════════════

@e2e_test(tool="create_metadata", kind="write-metadata")
def test_full_predefined_item_cycle():
    catalog = "E2EPredefCatalog"
    owner = _seed_hierarchical_catalog(catalog, folders=())

    # 1) Create a FOLDER.
    rf = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": owner + ".Predefined.Warm",
        "properties": [{"name": "isFolder", "value": True}],
    })
    assert_ok(rf, "create predefined FOLDER Warm")
    assert rf.structured.get("action") == "created", "must report created: %r" % (rf.structured,)
    assert rf.structured.get("kind") == "CatalogPredefinedItem", \
        "kind must be the concrete predefined-item EClass: %r" % (rf.structured,)

    # 2) Create an item INTO that folder, with code + description.
    rc = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": owner + ".Predefined.Red",
        "properties": [
            {"name": "parent", "value": "Warm"},
            {"name": "code", "value": "001"},
            {"name": "description", "value": "Bright red"},
        ],
    })
    assert_ok(rc, "create predefined item Red under Warm")
    assert rc.structured.get("action") == "created", "must report created: %r" % (rc.structured,)

    # The predefined content is a PLAIN containment on the owner (#293) -> only the OWNER's
    # own .mdo/on-disk subtree is dirtied; force-export targets the owner FQN. Tolerates either
    # an inlined .mdo or a sibling Predefined.xml (the serializer's choice).
    poll_diff_contains("Warm", ctx="the new folder must land on disk somewhere under the owner")
    _poll_name_under_catalog_dir(catalog, "Red")
    _poll_name_under_catalog_dir(catalog, "001")

    # 3) get_metadata_details on the OWNER renders the "Predefined items" section (both items,
    # the child's Parent column pointing at the folder).
    details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [owner]})
    assert_ok(details, "get_metadata_details on the owner")
    assert_contains(details.text, "Predefined items", "owner details must render the section header")
    assert_contains(details.text, "Warm", "owner details must list the folder")
    assert_contains(details.text, "Red", "owner details must list the nested item")
    assert_contains(details.text, "Bright red", "owner details must show the item's description")

    # Full mode must NOT carry less (issue #288 lesson) - the section renders there too.
    details_full = call("get_metadata_details",
                        {"projectName": PROJECT, "objectFqns": [owner], "full": True})
    assert_ok(details_full, "get_metadata_details full mode")
    assert_contains(details_full.text, "Predefined items", "full mode must still render the section")

    # 4) get_metadata_details on the ITEM FQN renders just that one item's properties.
    item_fqn = owner + ".Predefined.Red"
    item_details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [item_fqn]})
    assert_ok(item_details, "get_metadata_details on the item FQN")
    # The exact single-item HEADING, not the bare words: "Predefined item" is a substring of the
    # owner section's "Predefined items", so a dispatch regression to the owner render would
    # otherwise slip through this assertion.
    assert_contains(item_details.text, "## Predefined item:", "must render the single-item view")
    assert_contains(item_details.text, "001", "must show the item's code")
    assert_contains(item_details.text, "Bright red", "must show the item's description")
    assert_contains(item_details.text, "Warm", "must show the item's parent")

    # 5) modify_metadata changes the description.
    rm = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": item_fqn,
        "properties": [{"name": "description", "value": "Crimson red"}],
    })
    assert_ok(rm, "modify predefined item description")
    assert rm.structured.get("action") == "modified", "must report modified: %r" % (rm.structured,)

    item_details_after_modify = call("get_metadata_details",
                                     {"projectName": PROJECT, "objectFqns": [item_fqn]})
    assert_ok(item_details_after_modify, "get_metadata_details after modify")
    assert_contains(item_details_after_modify.text, "Crimson red",
                    "the modified description must be visible")
    assert_not_contains(item_details_after_modify.text, "Bright red",
                        "the OLD description must be gone")

    # 6) delete_metadata: preview first (no mutation), then confirm. The tree is already dirty
    # from the seeding above, so no-mutation is proven by a before/after SNAPSHOT around the
    # preview call, not by assert_no_diff (which demands a fully clean tree).
    snap_before_preview = tree_snapshot()
    preview = call("delete_metadata", {"projectName": PROJECT, "fqn": item_fqn})
    assert_ok(preview, "preview delete of the predefined item")
    assert preview.structured.get("action") == "preview", \
        "a bare call must preview, not execute: %r" % (preview.structured,)
    assert_tree_unchanged(snap_before_preview,
                          "a preview (confirm absent) must not mutate the model")

    confirm = call("delete_metadata", {"projectName": PROJECT, "fqn": item_fqn, "confirm": True})
    assert_ok(confirm, "confirm delete of the predefined item")
    assert confirm.structured.get("action") == "executed", \
        "confirm=true must execute: %r" % (confirm.structured,)

    # 7) get_metadata_details on the owner no longer shows the deleted item, but the folder
    # (a sibling, untouched) survives.
    details_after_delete = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [owner]})
    assert_ok(details_after_delete, "get_metadata_details after delete")
    assert_not_contains(details_after_delete.text, "Red",
                        "the deleted item must no longer be listed")
    assert_contains(details_after_delete.text, "Warm",
                    "the sibling folder must survive a targeted item delete")


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_folder_delete_cascades_children_preview_reports_count():
    catalog = "E2EPredefCascade"
    owner = _seed_hierarchical_catalog(catalog, folders=("Group",))
    for name in ("Item1", "Item2"):
        r = call("create_metadata", {
            "projectName": PROJECT, "fqn": owner + ".Predefined." + name,
            "properties": [{"name": "parent", "value": "Group"}],
        })
        assert_ok(r, "seed child " + name)

    preview = call("delete_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Group"})
    assert_ok(preview, "preview folder delete")
    assert preview.structured.get("action") == "preview", \
        "a bare call must preview: %r" % (preview.structured,)
    # The preview message must warn about the cascade with the exact count PHRASE, anchored on
    # both sides ("its 2 nested item(s)") - a bare "2" would match the '2' in this owner's own
    # name, and an unanchored "2 nested item" would still match a wrong "12 nested item(s)".
    msg = (preview.structured or {}).get("message", "")
    assert_contains(msg, "its 2 nested item(s)",
                    "the preview must report the exact nested-item cascade count")
    # And the structured items must list the folder AND every cascaded descendant by name.
    item_names = [row.get("name") for row in (preview.structured or {}).get("items", [])]
    assert item_names == ["Group", "Item1", "Item2"], \
        "preview items must list the folder and both cascaded children: %r" % (item_names,)

    confirm = call("delete_metadata",
                   {"projectName": PROJECT, "fqn": owner + ".Predefined.Group", "confirm": True})
    assert_ok(confirm, "confirm folder delete cascades children")

    details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [owner]})
    assert_ok(details, "get_metadata_details after cascade delete")
    assert_not_contains(details.text, "Item1", "cascaded child Item1 must be gone")
    assert_not_contains(details.text, "Item2", "cascaded child Item2 must be gone")
    assert_not_contains(details.text, "Group", "the deleted folder itself must be gone")


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_characteristic_types_predefined_item():
    # ChartOfCharacteristicTypes' code is a plain String (no codeType matching needed).
    types = "E2EPredefTypes"
    owner = _seed_characteristic_types(types)

    r = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": owner + ".Predefined.Weight",
        "properties": [{"name": "code", "value": "W1"}],
    })
    assert_ok(r, "create predefined item on ChartOfCharacteristicTypes")
    assert r.structured.get("kind") == "ChartOfCharacteristicTypesPredefinedItem", \
        "kind must be the concrete EClass: %r" % (r.structured,)

    mdo = ET.fromstring(read_disk("src/ChartsOfCharacteristicTypes/%s/%s.mdo" % (types, types)))
    assert mdo.findtext("hierarchical", "false") == "false"
    assert mdo.findtext(".//items/name") == "Weight"
    before = tree_snapshot()
    _refuse_placement("create_metadata", owner, "E2EFlatGroup", "is not hierarchical", "plain item at the top level",
                      isFolder=True)
    assert_tree_unchanged(before, "flat characteristic chart refusal")
    details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [owner]})
    assert_ok(details, "get_metadata_details on ChartOfCharacteristicTypes owner")
    assert_contains(details.text, "Weight", "must list the new item")
    assert_contains(details.text, "W1", "must show its code")
    assert_not_contains(details.text, "E2EFlatGroup", "the refused folder must be absent")


# ══════════════════════════════════════════════════════════════════════════════
# Negatives
# ══════════════════════════════════════════════════════════════════════════════

@e2e_test(tool="create_metadata", kind="write-metadata")
def test_chart_of_accounts_predefined_missing_owner_is_reported():
    # ChartOfAccounts predefined items are supported now (see test_predefined_coa.py), so a
    # non-existent chart name is a genuine owner-lookup miss: the refusal must be the actionable
    # "owner not found" naming the missing chart - never a crash, never a stale "not yet supported".
    r = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "ChartOfAccounts.NoSuchChart.Predefined.Cash",
    })
    err = assert_error(r, "a create under a non-existent ChartOfAccounts must be refused")
    assert_error_quality(err, names=["NoSuchChart"], suggests=["not found"])
    assert_no_diff("a refused create must not mutate the project")


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_document_owner_kind_is_rejected():
    r = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Document.NoSuchDoc.Predefined.X",
    })
    err = assert_error(r, "a Document owner must be rejected (no predefined items)")
    assert_error_quality(err, suggests=["predefined items"])
    assert_no_diff("a refused create must not mutate the project")


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_duplicate_predefined_item_is_rejected():
    catalog = "E2EPredefDup"
    owner = _seed_catalog(catalog)
    r1 = call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Blue"})
    assert_ok(r1, "seed the first item")

    r2 = call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Blue"})
    err = assert_error(r2, "an exact-name duplicate must be rejected")
    assert_error_quality(err, names=["Blue"], suggests=["already exists"])


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_bad_parent_is_rejected():
    catalog = "E2EPredefBadParent"
    owner = _seed_hierarchical_catalog(catalog, folders=())

    # The tree is already dirty from the seeded catalog - prove the refused create added nothing
    # via a before/after snapshot (assert_no_diff would fail on the seed's own diff).
    snap = tree_snapshot()
    r = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": owner + ".Predefined.Child",
        "properties": [{"name": "parent", "value": "NoSuchFolder"}],
    })
    err = assert_error(r, "an unknown parent folder must be rejected")
    assert_error_quality(err, names=["NoSuchFolder"], suggests=["not found"])
    assert_tree_unchanged(snap, "a refused create must not mutate the project")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_rename_via_modify_is_refused():
    catalog = "E2EPredefRename"
    owner = _seed_catalog(catalog)
    call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Blue"})

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": owner + ".Predefined.Blue",
        "properties": [{"name": "name", "value": "Navy"}],
    })
    err = assert_error(r, "renaming a predefined item through modify must be refused")
    assert_error_quality(err, suggests=["rename_metadata_object"])


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_parent_move_on_a_flat_catalog_is_refused():
    catalog = "E2EPredefMove"
    owner = _seed_catalog(catalog)
    for name in ("Group", "Blue"):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined." + name}),
                  "seed plain item " + name)
    snap = tree_snapshot()

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": owner + ".Predefined.Blue",
        "properties": [{"name": "parent", "value": "Group"}],
    })
    err = assert_error(r, "a move on a catalog that is not hierarchical must be refused")
    assert_error_quality(err, names=["Catalog." + catalog], suggests=["is not hierarchical"])
    assert_tree_unchanged(snap, "a refused move must not mutate the project")


# ══════════════════════════════════════════════════════════════════════════════
# Issue #983: moving (modify_metadata 'parent') and renaming (rename_metadata_object) an
# existing predefined item keep its UUID - the id attribute of its element in the owner's .mdo.
# ══════════════════════════════════════════════════════════════════════════════

def _item_uuid(catalog_name, item_name, timeout=15):
    """The id of predefined item item_name in the owner's .mdo, polled until it is on disk."""
    rel = os.path.join("src", "Catalogs", catalog_name, catalog_name + ".mdo")
    pattern = re.compile(r'<(?:items|content) id="([0-9a-f-]{36})">\s*<name>' + re.escape(item_name) + "</name>")
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with open(os.path.join(PROJECT_DIR, rel), encoding="utf-8") as f:
                m = pattern.search(f.read())
            if m:
                return m.group(1)
        except OSError:
            pass
        time.sleep(0.5)
    _fail("predefined item %r did not appear with an id in %s within %ds" % (item_name, rel, timeout))


def _item_parent(owner, item_name):
    details = call("get_metadata_details",
                   {"projectName": PROJECT, "objectFqns": [owner + ".Predefined." + item_name]})
    assert_ok(details, "get_metadata_details on " + item_name)
    m = re.search(r"\| Parent \| ([^|]*) \|", details.text)
    assert m, "the single-item view must have a Parent row: %r" % details.text[:600]
    return m.group(1).strip()


def _seed_hierarchical_catalog(name, folders=("Warm", "Cold"), **settings):
    owner = _seed_catalog(name)
    properties = [{"name": "hierarchical", "value": True}]
    properties.extend({"name": key, "value": value} for key, value in settings.items())
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": owner, "properties": properties})
    assert_ok(r, "make " + owner + " hierarchical")
    settle_or_fail("enable hierarchy on " + owner)
    for folder in folders:
        rf = call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined." + folder,
                                      "properties": [{"name": "isFolder", "value": True}]})
        assert_ok(rf, "create folder " + folder)
    return owner


def _assert_catalog_tree(owner, expected, project=PROJECT):
    """Compare all (name, description, folder, parent) rows on disk first, then in the live model."""
    catalog = owner.split(".")[1]
    path = "src/Catalogs/%s/%s.mdo" % (catalog, catalog)
    root = ET.fromstring(read_fixture_file(TESTS_PROJECT_REL, path) if project == TESTS_PROJECT else read_disk(path))
    disk = []
    for parent in root.iter():
        for node in parent:
            if node.tag in ("items", "content") and node.get("id"):
                disk.append((node.findtext("name"), node.findtext("description"),
                             "Yes" if node.findtext("isFolder", "false") == "true" else "No",
                             parent.findtext("name") if node.tag == "content" else "-"))
    assert disk == expected, (disk, expected)
    details = call("get_metadata_details", {"projectName": project, "objectFqns": [owner]})
    assert_ok(details, "read back " + owner)
    assert_contains(details.text, "### Predefined items")
    table = details.text.split("### Predefined items", 1)[1].strip().split("\n\n", 1)[0]
    rows = [split_markdown_row(line) for line in table.splitlines()[2:]]
    assert [(row[0], row[2], row[4], row[5]) for row in rows] == expected, table


def _refuse_placement(tool, owner, name, reason, hint, project=PROJECT, **properties):
    result = call(tool, {"projectName": project, "fqn": owner + ".Predefined." + name,
                         "properties": [{"name": key, "value": value} for key, value in properties.items()]})
    err = assert_error(result, tool + " must refuse " + name)
    assert_error_quality(err, names=[owner, reason], suggests=[hint, "Nothing was changed"])
    assert isinstance(result.structured, dict) and result.structured["success"] is False, result.structured
    assert "mutationCommitted" not in result.structured and "mutationOutcomeUnknown" not in result.structured


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_predefined_flat_catalog_refuses_folders_and_nesting():
    owner = _seed_catalog("E2EFlatPredefined")
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Blue"}),
              "plain top-level item on a flat catalog")
    expected = [("Blue", "Blue", "No", "-")]
    _assert_catalog_tree(owner, expected)
    before = tree_snapshot()
    reason = "is not hierarchical"
    hint = "plain item at the top level"
    _refuse_placement("create_metadata", owner, "Group", reason, hint, isFolder=True)
    _refuse_placement("create_metadata", owner, "Nested", reason, hint, parent="Blue")
    _refuse_placement("modify_metadata", owner, "Blue", reason, hint, description="Changed", isFolder=True)
    assert_tree_unchanged(before, "flat catalog refusals")
    _assert_catalog_tree(owner, expected)


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_predefined_adopted_owners_lack_the_base_hierarchy_settings():
    try:
        catalog = _seed_hierarchical_catalog("E2EAdoptTree", folders=("Warm",))
        chart = _seed_characteristic_types("E2EAdoptTypes")
        assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": chart,
                                           "properties": [{"name": "hierarchical", "value": True}]}),
                  "make the base chart hierarchical")
        settle_or_fail("base hierarchy settings")
        base = tree_snapshot()
        reason = "The extension's adopted copy of {} does not carry the hierarchy settings"
        hint = "Use a plain item at the top level"
        for owner, directory in ((catalog, "Catalogs"), (chart, "ChartsOfCharacteristicTypes")):
            name = owner.split(".")[1]
            path = "src/%s/%s/%s.mdo" % (directory, name, name)
            assert ET.fromstring(read_disk(path)).findtext("hierarchical") == "true"
            adopted = call("adopt_metadata_object", {"projectName": PROJECT, "fqn": owner,
                                                      "extensionProjectName": TESTS_PROJECT})
            assert_ok(adopted, "adopt " + owner)
            assert adopted.structured["action"] == "adopted", adopted.structured
            copy = ET.fromstring(read_fixture_file(TESTS_PROJECT_REL, path))
            assert copy.findtext("objectBelonging") == "Adopted" and copy.find("hierarchical") is None
            settle_or_fail("adopted " + owner)
            before = tree_snapshot(fixture_rel=TESTS_PROJECT_REL)
            _refuse_placement("create_metadata", owner, "Group", reason.format(owner), hint,
                              project=TESTS_PROJECT, isFolder=True)
            _refuse_placement("create_metadata", owner, "Nested", reason.format(owner), hint,
                              project=TESTS_PROJECT, parent="Warm")
            assert_tree_unchanged(before, "adopted owner refusals", fixture_rel=TESTS_PROJECT_REL)
            details = call("get_metadata_details", {"projectName": TESTS_PROJECT, "objectFqns": [owner]})
            assert_ok(details, "read back the adopted owner")
            assert_contains(details.text, "**Origin:** core (adopted)")
            assert_not_contains(details.text, "### Predefined items")

        # With state None, the persistence guard refuses modifications before the hierarchy check.
        assert_ok(call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": catalog,
                                           "properties": [{"name": "predefined", "state": "Extended"}]}),
                  "keep the extension's own predefined items")
        assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT, "fqn": catalog + ".Predefined.Blue"}),
                  "plain item on the adopted catalog")
        expected = [("Blue", "Blue", "No", "-")]
        _assert_catalog_tree(catalog, expected, TESTS_PROJECT)
        before = tree_snapshot(fixture_rel=TESTS_PROJECT_REL)
        _refuse_placement("modify_metadata", catalog, "Blue", reason.format(catalog), hint,
                          project=TESTS_PROJECT, description="Changed", isFolder=True)
        _refuse_placement("modify_metadata", catalog, "Blue", reason.format(catalog), hint,
                          project=TESTS_PROJECT, parent="Warm")
        assert_tree_unchanged(before, "adopted item refusals", fixture_rel=TESTS_PROJECT_REL)
        _assert_catalog_tree(catalog, expected, TESTS_PROJECT)
        assert_tree_unchanged(base, "the base must stay unchanged")
        _assert_catalog_tree(catalog, [("Warm", "Warm", "Yes", "-")])
    finally:
        restore_extension_fixture("predefined hierarchy on adopted owners")


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_predefined_hierarchy_of_items_nests_plain_items_only():
    owner = _seed_hierarchical_catalog("E2EItemHierarchy", folders=(), hierarchyType="HierarchyOfItems",
                                       limitLevelCount=True, levelCount=2)
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Base"}),
              "plain parent")
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Piece",
                                       "properties": [{"name": "parent", "value": "Base"}]}),
              "an item can hold another item")
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Leaf",
                                       "properties": [{"name": "parent", "value": "Piece"}]}),
              "level 3 item")
    expected = [("Base", "Base", "No", "-"), ("Piece", "Piece", "No", "Base"),
                ("Leaf", "Leaf", "No", "Piece")]
    _assert_catalog_tree(owner, expected)
    before = tree_snapshot()
    reason = "hierarchy of items"
    hint = "nest plain items"
    _refuse_placement("create_metadata", owner, "Extra", "item 'Extra' at level 4, past the limit of 3",
                      "shallower parent", parent="Leaf")
    _refuse_placement("create_metadata", owner, "Group", reason, hint, isFolder=True)
    _refuse_placement("modify_metadata", owner, "Piece", reason, hint, isFolder=True, parent="",
                      description="Changed")
    assert_tree_unchanged(before, "no folders in a hierarchy of items")
    _assert_catalog_tree(owner, expected)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_predefined_repair_after_catalog_becomes_subordinate():
    owner = _seed_hierarchical_catalog("E2EOwnedPredefined", folders=("Root",))
    nested = owner + ".Predefined.Nested"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": nested,
                                       "properties": [{"name": "parent", "value": "Root"},
                                                      {"name": "isFolder", "value": True}]}), "nested folder")
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": owner,
                                       "content": [{"op": "add", "metadata": "Catalog.Catalog"}]}), "add owner")
    settle_or_fail("add a catalog owner")
    root = ("Root", "Root", "Yes", "-")
    before = tree_snapshot()
    _refuse_placement("modify_metadata", owner, "Nested", "subordinate catalog", "Use a plain item at the top level",
                      parent="")
    assert_tree_unchanged(before, "a folder cannot move as a folder")
    _assert_catalog_tree(owner, [root, ("Nested", "Nested", "Yes", "Root")])

    moved = call("modify_metadata", {"projectName": PROJECT, "fqn": nested,
                                     "properties": [{"name": "parent"}, {"name": "isFolder", "value": False}]})
    assert_ok(moved, "move to the root and clear the folder flag together")
    assert moved.structured["destination"] == "top level", moved.structured
    _assert_catalog_tree(owner, [root, ("Nested", "Nested", "No", "-")])

    cleared = call("modify_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Root",
                                       "properties": [{"name": "parent", "value": None},
                                                      {"name": "isFolder", "value": False}]})
    assert_ok(cleared, "clear a root folder with an explicit root destination")
    assert cleared.structured["destination"] == "top level", cleared.structured
    _assert_catalog_tree(owner, [("Root", "Root", "No", "-"), ("Nested", "Nested", "No", "-")])


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_predefined_level_limit_on_create_and_folder_change():
    owner = _seed_hierarchical_catalog("E2EPredefinedLimit", folders=("Root",), limitLevelCount=True, levelCount=2)
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Second",
                                       "properties": [{"name": "parent", "value": "Root"},
                                                      {"name": "isFolder", "value": True}]}), "level 2 folder")
    leaf = owner + ".Predefined.Leaf"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": leaf,
                                       "properties": [{"name": "parent", "value": "Second"}]}), "level 3 item")
    folders = [("Root", "Root", "Yes", "-"), ("Second", "Second", "Yes", "Root")]
    expected = folders + [("Leaf", "Leaf", "No", "Second")]
    _assert_catalog_tree(owner, expected)
    before = tree_snapshot()
    _refuse_placement("create_metadata", owner, "Extra", "folder 'Extra' at level 3, past the limit of 2",
                      "shallower parent", parent="Second", isFolder=True)
    _refuse_placement("modify_metadata", owner, "Leaf", "folder 'Leaf' at level 3, past the limit of 2",
                      "shallower parent", description="Changed", isFolder=True)
    _refuse_placement("modify_metadata", owner, "Second", "1 child item(s)",
                      "Move or delete them first", description="Changed", isFolder=False)
    assert_tree_unchanged(before, "level and child refusals must leave the whole tree intact")
    _assert_catalog_tree(owner, expected)

    moved = call("modify_metadata", {"projectName": PROJECT, "fqn": leaf,
                                     "properties": [{"name": "isFolder", "value": True},
                                                    {"name": "parent", "value": "Root"}]})
    assert_ok(moved, "move up and convert in one call")
    assert moved.structured["destination"] == "under 'Root'", moved.structured
    _assert_catalog_tree(owner, folders + [("Leaf", "Leaf", "Yes", "Root")])


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_move_predefined_item_keeps_its_uuid():
    catalog = "E2EPredefMoveUuid"
    owner = _seed_hierarchical_catalog(catalog)
    rc = call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Red",
                                  "properties": [{"name": "parent", "value": "Warm"}]})
    assert_ok(rc, "create Red under Warm")
    uuid = _item_uuid(catalog, "Red")

    moved = call("modify_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Red",
                                     "properties": [{"name": "parent", "value": "Cold"}]})
    assert_ok(moved, "move Red under Cold")
    assert moved.structured.get("destination") == "under 'Cold'", moved.structured
    assert "parent" in (moved.structured.get("applied") or []), moved.structured
    assert _item_parent(owner, "Red") == "Cold", "the item must now sit under Cold"
    poll_disk_contains(os.path.join("src", "Catalogs", catalog, catalog + ".mdo"), uuid,
                       ctx="the moved item keeps its id on disk")
    assert _item_uuid(catalog, "Red") == uuid, "a move must keep the item's UUID"

    # An omitted value moves the item to the top level.
    top = call("modify_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Red",
                                   "properties": [{"name": "parent"}]})
    assert_ok(top, "move Red to the top level")
    assert top.structured.get("destination") == "top level", top.structured
    assert _item_parent(owner, "Red") == "-", "the item must now be at the top level"
    assert _item_uuid(catalog, "Red") == uuid, "a move to the top level must keep the item's UUID"


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_move_predefined_item_to_an_invalid_parent_is_refused_before_writing():
    catalog = "E2EPredefMoveBad"
    owner = _seed_hierarchical_catalog(catalog)
    rc = call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Red",
                                  "properties": [{"name": "parent", "value": "Warm"},
                                                 {"name": "isFolder", "value": True}]})
    assert_ok(rc, "create folder Red under Warm")
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Plain"}),
              "create the plain item Plain")
    wait_for_project_ready()
    snap = tree_snapshot()

    cases = (
        ("Plain", ["is not a folder"]),
        ("Nope", ["Parent predefined item not found: 'Nope'"]),
    )
    for parent, suggests in cases:
        r = call("modify_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Red",
                                     "properties": [{"name": "parent", "value": parent},
                                                    {"name": "description", "value": "Changed"}]})
        err = assert_error(r, "moving under %r must be refused" % parent)
        assert_error_quality(err, names=[parent], suggests=suggests + ["Nothing was changed"])
    # The folder Warm holds Red, so moving Warm under Red's child is a cycle.
    rw = call("modify_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Warm",
                                  "properties": [{"name": "parent", "value": "Red"}]})
    err = assert_error(rw, "moving a folder under its own descendant must be refused")
    assert_error_quality(err, names=["Warm", "Red"], suggests=["one of its own descendants"])
    assert_tree_unchanged(snap, "a refused move must not mutate the project, nor any property in the same call")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_rename_predefined_item_keeps_its_uuid_and_rewrites_bsl_references():
    catalog = "E2EPredefRenameUuid"
    owner = _seed_catalog(catalog)
    module_fqn = "CommonModule.E2EPredefRenameModule"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Anchor"}),
              "seed the predefined item Anchor")
    uuid = _item_uuid(catalog, "Anchor")
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": module_fqn,
                                       "commonModuleKind": "ServerCall"}), "seed the module")
    wait_for_project_ready()
    source = ("Function GetAnchor() Export\n"
              "\tA = Catalogs.%s.Anchor;\n"
              "\tB = PredefinedValue(\"Catalog.%s.Anchor\");\n"
              "\tReturn A;\n"
              "EndFunction\n" % (catalog, catalog))
    assert_ok(call("write_module_source", {"projectName": PROJECT, "fqn": module_fqn,
                                           "moduleType": "Module", "mode": "create",
                                           "source": source}), "write the referencing BSL")
    settle_or_fail("the predefined-item rename (it needs the module indexed)")

    item_fqn = owner + ".Predefined.Anchor"
    deadline = time.time() + 120
    preview = None
    while time.time() < deadline:
        preview = rename_call({"projectName": PROJECT, "objectFqn": item_fqn, "newName": "Pivot"})
        assert_ok(preview, "preview the predefined-item rename")
        if "referenceChanges: 2" in preview.text:
            break
        time.sleep(3)
    assert_contains(preview.text, "referenceChanges: 2",
                    "the preview must list both BSL references once the module is indexed")
    assert_contains(preview.text, "CommonModule.E2EPredefRenameModule", "the preview names the module")

    done = rename_call({"projectName": PROJECT, "objectFqn": item_fqn, "newName": "Pivot", "confirm": True})
    assert_ok(done, "confirm the predefined-item rename")
    assert_contains(done.text, "action: executed", "the rename must execute")

    module_rel = os.path.join("src", "CommonModules", "E2EPredefRenameModule", "Module.bsl")
    poll_disk_contains(module_rel, "Catalogs.%s.Pivot" % catalog, ctx="the manager reference is rewritten")
    text = read_disk(module_rel)
    assert_contains(text, 'PredefinedValue("Catalog.%s.Pivot")' % catalog, "the PredefinedValue path is rewritten")
    assert_not_contains(text, ".Anchor", "no reference keeps the old name")
    assert _item_uuid(catalog, "Pivot") == uuid, "the renamed item must keep its UUID"
    old = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [item_fqn]})
    assert_not_contains(old.text, "## Predefined item:", "the old FQN no longer resolves")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_rename_predefined_item_to_a_taken_name_is_refused():
    catalog = "E2EPredefRenameClash"
    owner = _seed_hierarchical_catalog(catalog)
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Red",
                                       "properties": [{"name": "parent", "value": "Warm"}]}), "create Red")
    snap = tree_snapshot()

    r = rename_call({"projectName": PROJECT, "objectFqn": owner + ".Predefined.Red",
                     "newName": "COLD", "confirm": True})
    err = assert_error(r, "a name another item of the owner has must be refused")
    assert_error_quality(err, names=["Cold", owner], suggests=["already exists", "Nothing was renamed"])
    assert_tree_unchanged(snap, "a refused rename must not mutate the project")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_nonexistent_predefined_item_is_rejected():
    catalog = "E2EPredefDelMissing"
    owner = _seed_catalog(catalog)

    r = call("delete_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.NoSuchItem"})
    err = assert_error(r, "deleting a non-existent predefined item must fail")
    assert_error_quality(err, names=["NoSuchItem"], suggests=["not found"])


# ══════════════════════════════════════════════════════════════════════════════
# CCT valueType (issue #296 P2): a ChartOfCharacteristicTypesPredefinedItem's VALUE TYPE
# (getType()/setType(TypeDescription)), built via the SAME {types:[{kind, ...}]} payload
# shape an mdclass attribute's `type` property uses. CCT-only - rejected outright for a
# Catalog predefined item.
# ══════════════════════════════════════════════════════════════════════════════

@e2e_test(tool="create_metadata", kind="write-metadata")
def test_characteristic_types_value_type_create_details_modify():
    types = "E2EPredefValueType"
    owner = _seed_characteristic_types(types)
    item_fqn = owner + ".Predefined.Weight"

    # 1) Create with a String(50) value type.
    rc = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": item_fqn,
        "properties": [{"name": "valueType", "value": {"types": [{"kind": "String", "length": 50}]}}],
    })
    assert_ok(rc, "create CCT predefined item with a valueType")
    poll_diff_contains("Weight", ctx="the new item must land on disk")

    # 2) The owner's "Predefined items" table renders a Type column carrying the value type.
    details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [owner]})
    assert_ok(details, "get_metadata_details on the owner")
    assert_contains(details.text, "Weight", "owner details must list the new item")
    assert_contains(details.text, "String", "owner Predefined items table must show the value type")

    # 3) The single-item view renders a "Value type" row.
    item_details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [item_fqn]})
    assert_ok(item_details, "get_metadata_details on the item FQN")
    assert_contains(item_details.text, "Value type", "single-item view must render the Value type row")
    assert_contains(item_details.text, "String", "single-item view must show the String value type")

    # 4) modify_metadata re-sets it (alias 'type', same shape) to a different kind.
    rm = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": item_fqn,
        "properties": [{"name": "type", "value": {"types": [{"kind": "Boolean"}]}}],
    })
    assert_ok(rm, "modify predefined item valueType via the 'type' alias")
    assert "valueType" in (rm.structured.get("applied") or []), \
        "valueType must be reported applied: %r" % (rm.structured,)

    item_details_after = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [item_fqn]})
    assert_ok(item_details_after, "get_metadata_details after modify")
    assert_contains(item_details_after.text, "Boolean", "the NEW value type must be visible")

    # 5) An explicit JSON null CLEARS the value type.
    r_clear = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": item_fqn,
        "properties": [{"name": "valueType", "value": None}],
    })
    assert_ok(r_clear, "clear the value type with an explicit null")

    item_details_cleared = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [item_fqn]})
    assert_ok(item_details_cleared, "get_metadata_details after clearing valueType")
    assert_not_contains(item_details_cleared.text, "Boolean",
                        "the cleared value type must no longer be shown")


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_value_type_rejected_for_catalog_item():
    catalog = "E2EPredefValueTypeCatalog"
    owner = _seed_catalog(catalog)

    # The tree is already dirty from the seeded catalog - prove the refused create added
    # nothing via a before/after snapshot (assert_no_diff would fail on the seed's own diff).
    snap = tree_snapshot()
    r = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": owner + ".Predefined.Blue",
        "properties": [{"name": "valueType", "value": {"types": [{"kind": "String"}]}}],
    })
    err = assert_error(r, "valueType on a Catalog predefined item must be rejected")
    assert_error_quality(err, suggests=["ChartOfCharacteristicTypes"])
    assert_tree_unchanged(snap, "a refused create must not mutate the project")

    # Same refusal on modify_metadata, against an already-existing plain item.
    call("create_metadata", {"projectName": PROJECT, "fqn": owner + ".Predefined.Blue"})
    rm = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": owner + ".Predefined.Blue",
        "properties": [{"name": "valueType", "value": {"types": [{"kind": "String"}]}}],
    })
    err_mod = assert_error(rm, "valueType via modify_metadata on a Catalog item must be rejected too")
    assert_error_quality(err_mod, suggests=["ChartOfCharacteristicTypes"])


# ══════════════════════════════════════════════════════════════════════════════
# Incoming-reference check (fix-round on the #293 predefined-item delete safety check):
# collectPredefinedItemBlockingReferences reuses MetadataReferenceService's metadata+BSL
# reference-collection engine (the same one find_references uses). These tests cover:
#   - a deterministic NEGATIVE: a pristine, unreferenced item deletes cleanly, blocking=false
#     (the reference check must never false-positive on the item's own structural
#     owner-source linkage - the narrowed isOwnerSelfReference exclusion).
#   - a REAL incoming reference (a scratch CommonModule's BSL code reading the item via its
#     owner's manager member, e.g. `Catalogs.X.Item`) must BLOCK a non-forced delete and be
#     overridable with force=true. This capability is CONFIRMED on the live stand: the Xtext
#     scope provider resolves the usage to the predefined item's own EMF URI, so the scan's
#     collectBslReferences finds it (~5s). The test therefore FAILS (not skips) if the
#     reference is not reported within the poll budget - a timeout is a real regression in the
#     reference scan's BSL URI resolution / indexing, which would let a referenced item be deleted.
# ══════════════════════════════════════════════════════════════════════════════

@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_unreferenced_predefined_item_deletes_without_blocking():
    # Deterministic baseline: the reference check must never false-positive on a pristine
    # item - it must report blocking=false and delete cleanly with no force needed.
    catalog = "E2EPredefNoRef"
    owner = _seed_catalog(catalog)
    item_fqn = owner + ".Predefined.Lonely"

    rc = call("create_metadata", {"projectName": PROJECT, "fqn": item_fqn})
    assert_ok(rc, "seed an unreferenced predefined item")

    preview = call("delete_metadata", {"projectName": PROJECT, "fqn": item_fqn})
    assert_ok(preview, "preview delete of an unreferenced predefined item")
    assert preview.structured.get("blocking") is False, \
        "a pristine, unreferenced predefined item must never be reported as blocking: %r" % (preview.structured,)
    assert not (preview.structured.get("blockingReferences") or []), \
        "blockingReferences must be empty for an unreferenced item: %r" % (preview.structured,)

    confirm = call("delete_metadata", {"projectName": PROJECT, "fqn": item_fqn, "confirm": True})
    assert_ok(confirm, "confirm delete of an unreferenced predefined item")
    assert confirm.structured.get("action") == "executed", \
        "an unreferenced item's delete must execute cleanly (no force needed): %r" % (confirm.structured,)


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_predefined_item_bsl_reference_blocks_delete_without_force():
    catalog = "E2EPredefBslRef"
    owner = _seed_catalog(catalog)
    item_name = "Anchor"
    item_fqn = owner + ".Predefined." + item_name
    module_name = "E2EPredefBslRefModule"
    module_fqn = "CommonModule." + module_name

    rc = call("create_metadata", {"projectName": PROJECT, "fqn": item_fqn})
    assert_ok(rc, "seed the predefined item " + item_name)

    rm = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": module_fqn,
        "commonModuleKind": "ServerCall",
    })
    assert_ok(rm, "seed a scratch CommonModule to hold the referencing BSL")
    wait_for_project_ready()

    try:
        # A real incoming BSL reference: the module reads the predefined item via its
        # owner's dynamic manager member (English dialect keeps the source ASCII).
        source = (
            "Function GetAnchor() Export\n"
            "\tReturn Catalogs.%s.%s;\n"
            "EndFunction\n" % (catalog, item_name)
        )
        rw = call("write_module_source", {
            "projectName": PROJECT,
            "fqn": module_fqn,
            "moduleType": "Module",
            "mode": "create",
            "source": source,
        })
        assert_ok(rw, "write BSL referencing the predefined item")
        poll_diff_contains("GetAnchor", ctx="the referencing module source must land on disk")
        wait_for_project_ready()

        # Poll with PREVIEW calls (confirm omitted) - NON-mutating - until the Xtext BSL index
        # has (re)indexed the new module and the reference-collection engine reports blocking.
        # Deliberately NOT polling with confirm=true: that call EXECUTES immediately whenever
        # it is not (yet) blocked, which would delete the item for real on the very first
        # attempt and defeat the whole point of waiting for the index to catch up.
        timeout = 120
        deadline = time.time() + timeout
        found_blocking = False
        while time.time() < deadline:
            preview = call("delete_metadata", {"projectName": PROJECT, "fqn": item_fqn})
            assert_ok(preview, "preview delete while polling for the BSL reference")
            if preview.structured.get("blocking") is True:
                found_blocking = True
                break
            time.sleep(3)

        if not found_blocking:
            # This capability is CONFIRMED on the live stand (the Xtext scope provider resolves
            # `Catalogs.X.Item` to the predefined item's own EMF URI, so collectBslReferences on that
            # URI finds the module reference in ~5s). A timeout here is therefore a real REGRESSION
            # (a URI-resolution / indexing break that would let a referenced item be deleted), NOT a
            # skip - fail hard so the pre-push suite catches it.
            _fail(
                "the BSL reference to the predefined item (Catalogs.%s.%s from CommonModule.%s) was "
                "not reported as blocking within %ds. This capability is verified live, so a timeout "
                "means a regression in the predefined-item reference scan (BSL URI resolution / index)."
                % (catalog, item_name, module_name, timeout)
            )

        # Now prove the confirm=true (no force) path ALSO blocks - a single call, now that the
        # preview above confirmed the index has caught the reference.
        blocked = call("delete_metadata", {"projectName": PROJECT, "fqn": item_fqn, "confirm": True})
        err = assert_error(blocked, "a BSL-referenced predefined item delete without force must be blocked")
        assert_error_quality(err, names=[item_name], suggests=["force"],
                             ctx="a blocked predefined-item delete names the target and points at force=true")
        assert blocked.structured.get("action") == "blocked", \
            "a BSL-referenced predefined item delete without force must be blocked: %r" % (blocked.structured,)
        assert blocked.structured.get("blocking") is True, \
            "a BSL-referenced predefined item delete must report blocking=true: %r" % (blocked.structured,)
        assert (blocked.structured.get("blockingReferencesCount") or 0) >= 1, \
            "the blocked delete must report at least one blocking reference: %r" % (blocked.structured,)
        refs = blocked.structured.get("blockingReferences") or []
        assert any(module_name in str(row) for row in refs), \
            "the blocking reference list must name the referencing module %r: %r" % (module_name, refs)
        # The item must survive an unforced, blocked delete.
        details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [owner]})
        assert_ok(details, "get_metadata_details after a blocked delete")
        assert_contains(details.text, item_name,
                        "a blocked delete must NOT remove the still-referenced predefined item")

        # force=true must override the block and execute the delete.
        rf = call("delete_metadata", {
            "projectName": PROJECT, "fqn": item_fqn, "confirm": True, "force": True,
        })
        assert_ok(rf, "force=true must override the reference block")
        assert rf.structured.get("action") == "executed", \
            "force=true delete must execute despite the blocking reference: %r" % (rf.structured,)
        assert rf.structured.get("forced") is True, "a forced delete must echo forced=true: %r" % (rf.structured,)

        details_after_force = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [owner]})
        assert_ok(details_after_force, "get_metadata_details after the forced delete")
        assert_not_contains(details_after_force.text, item_name,
                            "force=true must remove the predefined item")
    finally:
        # Clean up the scratch module (the seeded catalog is reverted by the write-metadata
        # reset like every other seeded-object test in this file). Best-effort: the item/module
        # may already be gone depending on which branch above ran.
        call("delete_metadata", {"projectName": PROJECT, "fqn": module_fqn, "confirm": True})
