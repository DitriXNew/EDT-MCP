"""
e2e tests for the control STATE of an extension's adopted properties - issues #1063 and #1062 (kinds: read,
write-metadata).

The extension fixture (TESTS_PROJECT, over PROJECT) carries the block the issue's reporter had on his root:
compatibilityMode / interfaceCompatibilityMode / defaultLanguage Checked, commandInterface /
mainSectionCommandInterface / defaultRoles Extended. Before #1063 the read of the root was refused
("Cannot check controlled properties for 'Configuration'") and no call could change a state.

  - get_metadata_details(["Configuration"], controlledMismatches:true) lists each non-None state of the root
    with the extension's value, the base's value and MATCH / MISMATCH / UNCHECKED;
  - modify_metadata {name, state:"None"} removes the property's value AND state line from the root's .mdo
    (EDT's writer drops a native value whose state is None) and the validator's marker for the root is gone;
    {state:"Checked"} puts the base's value back with the state;
  - keepMappingToExtendedConfigurationObjectsByIDs (issue #1062 item 2) is an ordinary value of an
    extension's root;
  - an adopted OWNED form (Catalog.Catalog.Form.ItemForm) is addressed like any adopted object: its state
    lives in the form's block in the owner's .mdo;
  - a state that is not the state of a value in the .mdo is refused with its reason: the root's synonym (the
    extension's own text, always written) and content kept in a file of its own (a form's 'form', the
    command interfaces, the modules); so is an address that names no metadata object;
  - a type EDT controls per type (an adopted attribute's 'type' from platform 8.3.18) takes none of the four
    states, None included;
  - the refusals come before anything is written.

Every test name contains "extension_states", so `--filter extension_states` selects the set. Each write
restores the fixture it touched.
"""

import re

from harness import (
    E2ECallTimeout,
    PROJECT,
    PROJECT_REL,
    TESTS_PROJECT,
    TESTS_PROJECT_REL,
    _fail,
    assert_contains,
    assert_error,
    assert_error_quality,
    assert_no_diff,
    assert_no_diff_rel,
    assert_not_contains,
    assert_ok,
    call,
    e2e_test,
    poll_disk_contains_all,
    read_fixture_file,
    project_error_rows,
    restore_extension_fixture,
    wait_for_project_ready,
)

ROOT_MDO = "src/Configuration/Configuration.mdo"
CATALOG_MDO = "src/Catalogs/Catalog/Catalog.mdo"
ADOPTED_FORM = "Catalog.Catalog.Form.ItemForm"
CONTENT = "(content in a file of its own)"
MATCHING_CHECK = "md-ext-legacy-check-adopted-md-object-properties-matching"
_BLOCK = re.compile(r'<extension xsi:type="mdclassExtension:ConfigurationExtension">(.*?)</extension>', re.S)
KEEP = "keepMappingToExtendedConfigurationObjectsByIDs"


def _restoring(ctx, body):
    """Run body, then put the extension fixture back; a timed-out call is never cleaned up under."""
    try:
        body()
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture(ctx)
        raise
    else:
        restore_extension_fixture(ctx)


def _states(project=TESTS_PROJECT):
    r = call("get_metadata_details", {"projectName": project, "objectFqns": ["Configuration"],
                                      "controlledMismatches": True})
    assert_ok(r, "the controlled states of the extension root")
    return r.text or ""


def _message(r):
    s = r.structured if isinstance(r.structured, dict) else {}
    return str(s.get("message") or "")


def _applied(r, expected, ctx):
    assert_ok(r, ctx)
    s = r.structured if isinstance(r.structured, dict) else {}
    if s.get("applied") != expected:
        _fail("applied must be %r [%s]: %r" % (expected, ctx, s))
    if s.get("persisted") is not True:
        _fail("the export must be accepted [%s]: %r" % (ctx, s))
    return s


# ──────────────────────────────────────────────────────────────────────────────
# get_metadata_details: the root's states
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="read")
def test_extension_states_root_lists_each_controlled_property():
    text = _states()
    assert_not_contains(text, "Cannot check controlled properties", "the root is no longer refused")
    assert_contains(text, "**Adopted objects scanned:** 1", "only the root is scanned, never its objects")
    # Checked ones are compared with the base: the fixture holds the base's own values, so they match.
    for prop in ("compatibilityMode", "defaultLanguage"):
        if not re.search(r"\| Configuration \| %s \| Checked: [^|]+ \| [^|]+ \| MATCH \|" % prop, text):
            _fail("%s is Checked and equal to the base's, so its row is a MATCH:\n%s" % (prop, text[:1500]))
    assert_contains(text, "**Mismatches:** 0", "a fresh extension has no mismatch on its root")
    # Extended ones are listed and not compared.
    # A many-valued property shows its names, never "-" (the extension's defaultRoles holds one role).
    if not re.search(r"\| Configuration \| defaultRoles \| Extended: tests_DefaultRole \| [^|]* \| UNCHECKED \|", text):
        _fail("defaultRoles is Extended with the role tests_DefaultRole, listed as UNCHECKED:\n%s" % text[:1500])
    # A many-valued attribute is compared as a list: equal to the base's, so MATCH, with both sides shown.
    if not re.search(r"\| Configuration \| usePurposes \| Checked: PersonalComputer \| PersonalComputer \| MATCH \|",
                     text):
        _fail("usePurposes is Checked and equal to the base's, so its row is a MATCH:\n%s" % text[:1500])
    # Content the extension keeps in a file of its own is named, never read: its command interface is no
    # "unresolved" reference and no "-".
    for prop in ("commandInterface", "mainSectionCommandInterface"):
        assert_contains(text, "| Configuration | %s | Extended: %s | %s | UNCHECKED |" % (prop, CONTENT, CONTENT),
                        "%s is content of its own file" % prop)
    # A property without a state is not listed (anti-cheat: the list is not 'every property').
    assert_not_contains(text, "| Configuration | version |", "a property with no state is not a row")
    assert_not_contains(text, "| Configuration | synonym |", "the root's synonym is the extension's own text")
    assert_no_diff("a read must not change the project")


@e2e_test(tool="get_metadata_details", kind="read")
def test_extension_states_configuration_project_is_still_refused():
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": ["Configuration"],
                                      "controlledMismatches": True})
    err = assert_error(r, "controlledMismatches on a configuration project")
    assert_error_quality(err, names=[PROJECT], suggests=["extension"], ctx="only an extension has states")
    assert_no_diff("a refused read must not change the project")


# ──────────────────────────────────────────────────────────────────────────────
# modify_metadata: states
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_extension_states_none_removes_value_and_state_then_checked_restores_them():
    def body():
        before = poll_disk_contains_all(
            ROOT_MDO, ["<compatibilityMode>Checked</compatibilityMode>", "<compatibilityMode>8.5.1"
                       "</compatibilityMode>"], ctx="the fixture root holds the state and the value",
            fixture_rel=TESTS_PROJECT_REL)
        block_before = _BLOCK.search(before).group(1)

        r = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                     "properties": [{"name": "compatibilityMode", "state": "None"}]})
        _applied(r, ["compatibilityMode"], "compatibilityMode -> None")
        assert_contains(_message(r), "None", "the answer says what the state became")

        after = poll_disk_contains_all(
            ROOT_MDO, ["<defaultLanguage>Checked</defaultLanguage>"], fixture_rel=TESTS_PROJECT_REL,
            ctx="None must drop the value and the state line of compatibilityMode only",
            check=lambda t: "<compatibilityMode>" not in t)
        block_after = _BLOCK.search(after).group(1)
        lines_before = [l.strip() for l in block_before.splitlines() if l.strip()]
        lines_after = [l.strip() for l in block_after.splitlines() if l.strip()]
        if [l for l in lines_before if l != "<compatibilityMode>Checked</compatibilityMode>"] != lines_after:
            _fail("only the compatibilityMode state line may leave the extension block: before %r, after %r"
                  % (lines_before, lines_after))

        text = _states()
        assert_not_contains(text, "| compatibilityMode |", "a None state is not listed any more")
        assert_contains(text, "| defaultLanguage |", "the other states are untouched")

        # Regression guard only: the fixture never had a matching marker on the root (its Checked values equal
        # the base's), so this proves no marker APPEARS after None, not that None clears one.
        wait_for_project_ready()
        rows = [row for row in project_error_rows("Configuration", project=TESTS_PROJECT, loose=True)
                if row[0] == MATCHING_CHECK and "compatibilityMode" in row[1]]
        if rows:
            _fail("a None state must not leave a matching marker for the root's compatibilityMode: %r" % rows)

        back = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                        "properties": [{"name": "compatibilityMode", "state": "Checked"}]})
        _applied(back, ["compatibilityMode"], "compatibilityMode -> Checked")
        assert_contains(_message(back), "base", "the answer says the base value was taken")
        poll_disk_contains_all(
            ROOT_MDO, ["<compatibilityMode>Checked</compatibilityMode>", "<compatibilityMode>8.5.1</compatibilityMode>"],
            fixture_rel=TESTS_PROJECT_REL, ctx="Checked brings the state and the base's value back")
        assert_contains(_states(), "| compatibilityMode | Checked:", "the state is listed again")
        assert_no_diff("the base configuration is never touched by a state write on the extension")

        again = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                         "properties": [{"name": "compatibilityMode", "state": "Checked"}]})
        assert_ok(again, "a state the property already has")
        s = again.structured if isinstance(again.structured, dict) else {}
        if s.get("applied") not in ([], None):
            _fail("a call that changes nothing applies nothing: %r" % (s,))
        assert_contains(_message(again), "already", "the answer says it was already so")

    _restoring("a state write on the extension root", body)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_extension_states_many_valued_usepurposes_none_then_checked():
    """A many-valued property EDT offers Checked for (usePurposes) goes None -> Checked like a single one."""
    def body():
        r = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                     "properties": [{"name": "usePurposes", "state": "None"}]})
        _applied(r, ["usePurposes"], "usePurposes -> None")
        poll_disk_contains_all(ROOT_MDO, ["<compatibilityMode>Checked</compatibilityMode>"],
                               fixture_rel=TESTS_PROJECT_REL, ctx="None drops the usePurposes state line",
                               check=lambda t: "<usePurposes>Checked</usePurposes>" not in t)
        back = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                        "properties": [{"name": "usePurposes", "state": "Checked"}]})
        _applied(back, ["usePurposes"], "usePurposes None -> Checked")
        poll_disk_contains_all(ROOT_MDO, ["<usePurposes>Checked</usePurposes>"],
                               fixture_rel=TESTS_PROJECT_REL, ctx="Checked is written back for a list")
        if not re.search(r"\| Configuration \| usePurposes \| Checked: PersonalComputer \| PersonalComputer \| MATCH \|",
                         _states()):
            _fail("usePurposes is Checked and equals the base's again")

    _restoring("a many-valued state write on the extension root", body)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_extension_states_extended_is_set_where_edt_offers_it():
    def body():
        r = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                     "properties": [{"name": "defaultRoles", "state": "None"}]})
        _applied(r, ["defaultRoles"], "defaultRoles Extended -> None")
        poll_disk_contains_all(ROOT_MDO, ["<compatibilityMode>Checked</compatibilityMode>"],
                               fixture_rel=TESTS_PROJECT_REL, ctx="only defaultRoles changes",
                               check=lambda t: "<defaultRoles>Extended</defaultRoles>" not in t)
        back = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                        "properties": [{"name": "defaultRoles", "state": "Extended"}]})
        _applied(back, ["defaultRoles"], "defaultRoles None -> Extended")
        poll_disk_contains_all(ROOT_MDO, ["<defaultRoles>Extended</defaultRoles>"],
                               fixture_rel=TESTS_PROJECT_REL, ctx="Extended is written back")

    _restoring("an Extended state write on the extension root", body)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_extension_states_extended_configuration_object_of_an_adopted_object():
    """#1062 item 3: Designer's "disable check" of an adopted object's mapping to the base is the same state
    mechanism on the object (its extendedConfigurationObject state), with the same refusals."""
    def body():
        before = poll_disk_contains_all(
            ROOT_MDO, ['extendedConfigurationObject="38ecdf43-3c5f-49b7-b0aa-26d365a57ee6"'],
            fixture_rel=TESTS_PROJECT_REL, ctx="the adopted language is mapped to the base's")
        if "<extendedConfigurationObject>Checked</extendedConfigurationObject>" not in before:
            _fail("the fixture's adopted language has its mapping Checked: %r" % before[:800])
        # The UUID the mapping must carry is the base object's own, read from the base project's file.
        base_mdo = read_fixture_file(PROJECT_REL, ROOT_MDO)
        found = re.search(r'<languages uuid="([0-9a-f-]{36})"', base_mdo)
        if not found:
            _fail("the base configuration's language must have a uuid: %r" % base_mdo[:800])
        base_uuid = found.group(1)
        mapped = 'extendedConfigurationObject="%s"' % base_uuid
        if mapped not in before:
            _fail("the fixture maps the adopted language to the base's uuid %s: %r" % (base_uuid, before[:800]))
        r = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Language.English",
                                     "properties": [{"name": "extendedConfigurationObject", "state": "None"}]})
        _applied(r, ["extendedConfigurationObject"], "the language's mapping -> None")
        poll_disk_contains_all(
            ROOT_MDO, ["<name>English</name>"], fixture_rel=TESTS_PROJECT_REL,
            ctx="None drops the mapping value and its state line",
            check=lambda t: base_uuid not in t)
        # Back to Checked: the mapping must come back as the base object's UUID, not be unset.
        back = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Language.English",
                                        "properties": [{"name": "extendedConfigurationObject", "state": "Checked"}]})
        _applied(back, ["extendedConfigurationObject"], "the language's mapping -> Checked")
        poll_disk_contains_all(
            ROOT_MDO, [mapped, "<extendedConfigurationObject>Checked</extendedConfigurationObject>"],
            fixture_rel=TESTS_PROJECT_REL, ctx="Checked restores the link to the base object's UUID")

    _restoring("a mapping state write on an adopted language", body)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_extension_states_adopted_owned_form_is_addressed_like_any_adopted_object():
    """An owned form's FQN has a form step the generic grammar lacks; a state call has to resolve it the way
    the value write does (it answered "Node not found" before) and write the form's block in the owner's .mdo."""
    def body():
        base_mdo = read_fixture_file(PROJECT_REL, CATALOG_MDO)
        found = re.search(r'<forms uuid="([0-9a-f-]{36})">\s*<name>ItemForm</name>', base_mdo)
        if not found:
            _fail("the base catalog's ItemForm must have a uuid: %r" % base_mdo[:800])
        base_uuid = found.group(1)
        mapped = 'extendedConfigurationObject="%s"' % base_uuid
        before = poll_disk_contains_all(CATALOG_MDO, [mapped, "<form>Extended</form>"],
                                        fixture_rel=TESTS_PROJECT_REL,
                                        ctx="the adopted form is mapped to the base's and holds its content")
        catalog_mapping = re.search(r'<mdclass:Catalog [^>]*extendedConfigurationObject="([0-9a-f-]{36})"', before)
        if not catalog_mapping:
            _fail("the adopted catalog itself is mapped to the base's: %r" % before[:600])
        r = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": ADOPTED_FORM,
                                     "properties": [{"name": "extendedConfigurationObject", "state": "None"}]})
        _applied(r, ["extendedConfigurationObject"], "the form's mapping -> None")
        assert_contains(_message(r), ADOPTED_FORM, "the answer names the form, not its owner")
        poll_disk_contains_all(
            CATALOG_MDO, ["<name>ItemForm</name>", "<form>Extended</form>", catalog_mapping.group(1)],
            fixture_rel=TESTS_PROJECT_REL, ctx="None drops the form's mapping only: not its content state, "
            "not the catalog's mapping", check=lambda t: base_uuid not in t)
        back = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": ADOPTED_FORM,
                                        "properties": [{"name": "extendedConfigurationObject", "state": "Checked"}]})
        _applied(back, ["extendedConfigurationObject"], "the form's mapping -> Checked")
        poll_disk_contains_all(CATALOG_MDO, [mapped, "<form>Extended</form>"], fixture_rel=TESTS_PROJECT_REL,
                               ctx="Checked restores the link to the base form's UUID")

    _restoring("a mapping state write on an adopted owned form", body)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_extension_states_of_a_type_controlled_per_type_take_no_state_none_included():
    """From platform 8.3.18 EDT controls an adopted attribute's type per type: it keeps no state of the whole
    property, so none of the four states is set on it. None used to be accepted before EDT was asked and wrote
    that aggregate state, while the three others were refused."""
    attribute = "Catalog.Catalog.Attribute.Attribute"

    def body():
        adopted = call("adopt_metadata_object", {"projectName": PROJECT, "fqn": attribute,
                                                 "extensionProjectName": TESTS_PROJECT})
        assert_ok(adopted, "adopt the catalog's attribute into the extension")
        before = poll_disk_contains_all(CATALOG_MDO, ["<name>Attribute</name>", "<name>ItemForm</name>"],
                                        fixture_rel=TESTS_PROJECT_REL,
                                        ctx="the adopted attribute is in the extension's catalog")
        for state in ("None", "Checked", "Extended", "Notify"):
            err = assert_error(call("modify_metadata", {
                "projectName": TESTS_PROJECT, "fqn": attribute,
                "properties": [{"name": "type", "state": state}]}), "the adopted attribute's type -> %s" % state)
            assert_error_quality(err, names=["type"],
                                 suggests=["state per type", "None included", "Nothing was changed"],
                                 ctx="a type controlled per type has no state of its own (%s)" % state)
        after = read_fixture_file(TESTS_PROJECT_REL, CATALOG_MDO)
        if after != before:
            _fail("a refused state call must leave the extension's catalog as the adoption wrote it")

    _restoring("state calls on an adopted attribute", body)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_extension_states_that_are_not_the_state_of_a_value_are_refused():
    """EDT's writer always keeps an extension root's synonym, and content of its own file was never in the
    .mdo: an answer "None drops the value" would describe nothing EDT does, so none of the states is set."""
    root = {"projectName": TESTS_PROJECT, "fqn": "Configuration"}
    form = {"projectName": TESTS_PROJECT, "fqn": ADOPTED_FORM}

    for state in ("None", "Checked"):
        err = assert_error(call("modify_metadata", dict(root, properties=[{"name": "synonym", "state": state}])),
                           "the root's synonym -> %s" % state)
        assert_error_quality(err, names=["synonym"], suggests=["no control state", "always writes", "value"],
                             ctx="the root's synonym is the extension's own text")
        assert_not_contains(err, "drops", "no value is dropped for the root's synonym")

    err = assert_error(call("modify_metadata", dict(root, properties=[{"name": "commandInterface", "state": "None"}])),
                       "the root's command interface -> None")
    assert_error_quality(err, names=["commandInterface"], suggests=["file of its own", "Nothing was changed"],
                         ctx="a command interface is content, not a value")

    err = assert_error(call("modify_metadata", dict(form, properties=[{"name": "form", "state": "None"}])),
                       "an adopted form's content -> None")
    assert_error_quality(err, names=["form", ADOPTED_FORM], suggests=["file of its own", "Nothing was changed"],
                         ctx="a form's content is Form.form, not a value")

    # An address that names no metadata object says so, instead of "Node not found".
    err = assert_error(call("modify_metadata", {
        "projectName": TESTS_PROJECT, "fqn": ADOPTED_FORM + ".Attribute.Object",
        "properties": [{"name": "title", "state": "None"}]}), "a state on a form member")
    assert_error_quality(err, names=["Attribute.Object"], suggests=["member of a form", "no control state"],
                         ctx="a form member has no extension block")
    assert_not_contains(err, "Node not found", "the form member is refused for what it is")

    err = assert_error(call("modify_metadata", {
        "projectName": TESTS_PROJECT, "fqn": "Catalog.Catalog.Predefined.Main",
        "properties": [{"name": "description", "state": "None"}]}), "a state on a predefined item")
    assert_error_quality(err, names=["Predefined.Main"], suggests=["predefined item", "'predefined'"],
                         ctx="the state of predefined items is the owner's")

    err = assert_error(call("modify_metadata", {
        "projectName": TESTS_PROJECT, "fqn": "Catalog.Catalog.Form.NoSuchForm",
        "properties": [{"name": "extendedConfigurationObject", "state": "None"}]}), "a state on a missing form")
    assert_error_quality(err, names=["NoSuchForm"], suggests=["Catalog"], ctx="the missing form is named with its owner")

    assert_no_diff("every refusal comes before anything is written")
    assert_no_diff_rel(TESTS_PROJECT_REL, "the refused extension writes changed nothing")


# ──────────────────────────────────────────────────────────────────────────────
# modify_metadata: the extension's own settings (#1062 item 2)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_extension_states_keep_mapping_by_ids_is_settable_on_the_extension_root():
    def body():
        tag = "<%s>%s</%s>"
        poll_disk_contains_all(ROOT_MDO, [tag % (KEEP, "true", KEEP)], fixture_rel=TESTS_PROJECT_REL,
                               ctx="the fixture keeps the mapping by ids")
        off = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                       "properties": [{"name": KEEP, "value": False}]})
        _applied(off, [KEEP], "keep mapping true -> false")
        # false is the feature's default and EDT's writer does not serialize a default value, so false
        # shows as the ABSENCE of the element (the fixture holds it only because true is not the default).
        text = poll_disk_contains_all(ROOT_MDO, ["<namePrefix>tests_</namePrefix>"],
                                      fixture_rel=TESTS_PROJECT_REL, ctx="false must leave the root's .mdo",
                                      check=lambda t: tag % (KEEP, "true", KEEP) not in t)
        assert_not_contains(text, "<%s>" % KEEP, "the default value false is not written")
        view = call("get_metadata_details", {"projectName": TESTS_PROJECT, "objectFqns": ["Configuration"],
                                             "assignable": True})
        assert_ok(view, "the extension root's assignable view after false")
        rows = [l for l in (view.text or "").splitlines() if l.startswith("| %s |" % KEEP)]
        if len(rows) != 1 or "false" not in rows[0].lower() or "true" in rows[0].lower():
            _fail("the read must report false for %s, rows: %r" % (KEEP, rows))
        if "<compatibilityMode>Checked</compatibilityMode>" not in text:
            _fail("the property states of the root must be left as they were:\n%s" % text[:900])
        on = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                      "properties": [{"name": KEEP, "value": True}]})
        _applied(on, [KEEP], "keep mapping false -> true")
        poll_disk_contains_all(ROOT_MDO, [tag % (KEEP, "true", KEEP)], fixture_rel=TESTS_PROJECT_REL,
                               ctx="true is back")

        prefix = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                          "properties": [{"name": "namePrefix", "value": "e2e1062_"}]})
        _applied(prefix, ["namePrefix"], "name prefix")
        poll_disk_contains_all(ROOT_MDO, ["<namePrefix>e2e1062_</namePrefix>"], fixture_rel=TESTS_PROJECT_REL,
                               ctx="the prefix must reach the root's .mdo")

    _restoring("a write of the extension's own settings", body)


@e2e_test(tool="get_metadata_details", kind="read")
def test_extension_states_assignable_root_offers_the_extension_settings_only_in_an_extension():
    ext = call("get_metadata_details", {"projectName": TESTS_PROJECT, "objectFqns": ["Configuration"],
                                        "assignable": True})
    assert_ok(ext, "the extension root's assignable view")
    for row in ("| %s |" % KEEP, "| namePrefix |", "| configurationExtensionCompatibilityMode |"):
        assert_contains(ext.text, row, "an extension root offers %s" % row)
    assert_not_contains(ext.text, "| configurationExtensionPurpose |", "the purpose stays with EDT")
    base = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": ["Configuration"],
                                         "assignable": True})
    assert_ok(base, "the configuration root's assignable view")
    assert_not_contains(base.text, "| namePrefix |", "a configuration root has no extension settings")
    assert_no_diff("a read must not change the project")


# ──────────────────────────────────────────────────────────────────────────────
# modify_metadata: refusals (nothing may change)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_extension_states_refusals_change_nothing():
    root = {"projectName": TESTS_PROJECT, "fqn": "Configuration"}

    err = assert_error(call("modify_metadata", dict(root, properties=[
        {"name": "compatibilityMode", "state": "Extended"}])), "a state EDT does not offer")
    assert_error_quality(err, names=["compatibilityMode", "Extended"], suggests=["None", "Nothing was changed"],
                         ctx="the refusal names what EDT offers")

    err = assert_error(call("modify_metadata", dict(root, properties=[
        {"name": "compatibilityMode", "state": "Controlled"}])), "an unknown state")
    assert_error_quality(err, names=["Controlled"], suggests=["'None'", "'Checked'", "'Extended'", "'Notify'"],
                         ctx="the four states are named")

    err = assert_error(call("modify_metadata", dict(root, properties=[
        {"name": "compatibilityMode", "state": "None", "value": "8.3.27"}])), "a state with a value")
    assert_error_quality(err, names=["compatibilityMode", "'value'"], suggests=["Nothing was changed"],
                         ctx="an entry is a state or a value")

    err = assert_error(call("modify_metadata", dict(root, properties=[
        {"name": "compatibilityMode", "state": "None"}, {"name": "version", "value": "9.9.9"}])),
        "a state and a value entry in one call")
    assert_error_quality(err, names=["version"], suggests=["no 'state'"], ctx="the batch is not mixed")

    err = assert_error(call("modify_metadata", dict(root, properties=[{"name": "version", "state": "None"}])),
                       "a property with no state")
    assert_error_quality(err, names=["version"], suggests=["no control state", "compatibilityMode"],
                         ctx="the refusal lists the properties that have one")

    err = assert_error(call("modify_metadata", dict(root, properties=[{"name": "noSuchProperty", "state": "None"}])),
                       "an unknown property")
    assert_error_quality(err, names=["noSuchProperty"], suggests=["compatibilityMode"], ctx="the list is offered")

    err = assert_error(call("modify_metadata", dict(root, properties=[
        {"name": "configurationExtensionPurpose", "value": "Patch"}])), "the purpose")
    assert_error_quality(err, names=["configurationExtensionPurpose"], suggests=["namePrefix"],
                         ctx="the purpose stays with EDT")

    err = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration",
                                                "properties": [{"name": "compatibilityMode", "state": "None"}]}),
                       "a state in a configuration project")
    assert_error_quality(err, names=[PROJECT], suggests=["extension"], ctx="only an extension has states")

    err = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration",
                                                "properties": [{"name": "namePrefix", "value": "x_"}]}),
                       "an extension setting on a configuration root")
    assert_error_quality(err, names=["namePrefix"], suggests=["not an extension"],
                         ctx="the setting belongs to an extension")

    assert_no_diff("every refusal comes before anything is written")
    assert_no_diff_rel(TESTS_PROJECT_REL, "the refused extension writes changed nothing")
