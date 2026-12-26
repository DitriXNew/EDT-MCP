"""
e2e tests for the configuration ROOT address - issue #741 (kinds: read, write-metadata).

The root of a configuration or an extension is addressed as 'Configuration' (EDT's own top-object
FQN of it), the Russian token, or 'Configuration.<its Name>'. get_metadata_details(assignable:true)
lists the nine shared text properties, default roles and settings specific to each root kind.
The default view routes to get_configuration_properties. Changes use the generic property path
(one BM transaction and export of the 'Configuration' top object). An external-objects project
has no root of its own, so it must never write the linked base.

Before #741 every one of these was refused, and no refusal carries a positive token asserted here:
get_metadata_details answered "Invalid FQN. Expected format: Type.Name" for 'Configuration' and the
Russian token, and "Object not found - use get_metadata_objects" for 'Configuration.<Name>' (a valid
two-part shape with no such type); modify_metadata answered "Node not found: <the address>".

The extension test is the live proof that EDT's extension formatter keeps all nine on an ADOPTED root
(none has a property state there; the synonym's is exempt on a ConfigurationExtension), and that the
write leaves the root's <extension> block - its property states - exactly as it was.

Every test name contains "configuration_root", so `--filter configuration_root` selects the set.
Cyrillic is written as escapes so a non-UTF-8 checkout cannot corrupt it.
"""

import re

from harness import (
    E2ECallTimeout,
    E2ESkip,
    EXT_OBJECTS_PROJECT,
    EXT_OBJECTS_REL,
    PROJECT,
    PROJECT_REL,
    TESTS_PROJECT,
    TESTS_PROJECT_REL,
    _fail,
    assert_contains,
    assert_error,
    assert_error_quality,
    assert_marker_contract,
    assert_no_diff,
    assert_no_diff_rel,
    assert_not_contains,
    assert_ok,
    call,
    e2e_test,
    poll_disk_contains_all,
    read_fixture_file,
    restore_extension_fixture,
)

# "Rol'" - the Russian type token of a Role.
RU_ROLE = "\u0420\u043e\u043b\u044c"

# "Konfiguraciya" - the Russian token of the root.
RU_CONFIGURATION = "\u041a\u043e\u043d\u0444\u0438\u0433\u0443\u0440\u0430\u0446\u0438\u044f"

ROOT_MDO = "src/Configuration/Configuration.mdo"
ROOT_HEADING = "## Assignable properties: Configuration\n"

# The nine, in the order the requests below send them (applied echoes request order).
NINE = ["synonym", "comment", "version", "vendor", "copyright", "briefInformation",
        "detailedInformation", "vendorInformationAddress", "configurationInformationAddress"]
LOCALIZED = {"synonym", "copyright", "briefInformation", "detailedInformation",
             "vendorInformationAddress", "configurationInformationAddress"}

# Properties of the root that must never be offered or written through MCP.
CLOSED_ROWS = ["| catalogs |", "| scriptVariant |", "| name |", "| uuid |",
               "| defaultLanguage |", "| standaloneConfigurationRestrictionRoles |"]
EXTENSION_ONLY_ROWS = ["| keepMappingToExtendedConfigurationObjectsByIDs |", "| namePrefix |",
                       "| configurationExtensionPurpose |", "| configurationExtensionCompatibilityMode |"]

_EXTENSION_BLOCK = re.compile(
    r'<extension xsi:type="mdclassExtension:ConfigurationExtension">(.*?)</extension>', re.S)


def _values(tag):
    """One unique ASCII value per property; the information addresses are URLs."""
    values = {}
    for name in NINE:
        if name.endswith("InformationAddress"):
            values[name] = "https://example.com/e2e741/%s/%s" % (tag, name)
        elif name == "version":
            values[name] = "7.4.1.%s" % (741 if tag == "base" else 742)
        else:
            values[name] = "E2E %s %s 741" % (tag, name)
    return values


def _properties(values):
    return [dict({"name": name, "value": values[name]}, **({"language": "en"} if name in LOCALIZED else {}))
            for name in NINE]


def _configuration_name(project):
    """The root's programmatic Name, read where the root is read (so the fixture can be renamed)."""
    r = call("get_configuration_properties", {"projectName": project})
    assert_ok(r, "read the root of %s" % project)
    m = re.search(r"^name: (.+)$", r.text or "", re.M)
    if not m:
        _fail("get_configuration_properties of %s names no root: %r" % (project, (r.text or "")[:300]))
    return m.group(1).strip().strip('"')


def _disk_needles(values):
    """What one read of the root's .mdo must hold after the nine were written."""
    needles = ["<version>%s</version>" % values["version"], "<vendor>%s</vendor>" % values["vendor"],
               "<comment>%s</comment>" % values["comment"]]
    needles += [values[name] for name in NINE if name in LOCALIZED]
    return needles


def _assert_localized_on_disk(text, values, ctx):
    """Each localized property is stored under its own element, keyed by the code it was written under."""
    for name in sorted(LOCALIZED):
        pattern = r"<%s>\s*<key>en</key>\s*<value>%s</value>" % (name, re.escape(values[name]))
        if not re.search(pattern, text):
            _fail("%s must be stored as <%s><key>en</key><value>%s</value> [%s]; the file holds:\n%s"
                  % (name, name, values[name], ctx, text[:900]))


def _assert_written(r, ctx):
    """The success of a write of the nine: the canonical address, what was applied, persisted."""
    assert_ok(r, ctx)
    s = r.structured if isinstance(r.structured, dict) else {}
    if s.get("fqn") != "Configuration":
        _fail("the root is echoed as 'Configuration' whatever address named it [%s]: %r" % (ctx, s))
    if s.get("applied") != NINE:
        _fail("applied must be the nine, in request order [%s]: %r" % (ctx, s.get("applied")))
    if s.get("persisted") is not True:
        _fail("the root's export must be accepted [%s]: %r" % (ctx, s))
    if s.get("language") != "en":
        _fail("every localized property was written under 'en' [%s]: %r" % (ctx, s.get("language")))
    assert_marker_contract(s, ctx)
    if s.get("markersIncompleteReason") == "objectUnresolved":
        _fail("the exported 'Configuration' top object must resolve [%s]: %r" % (ctx, s))


# ──────────────────────────────────────────────────────────────────────────────
# get_metadata_details
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="read")
def test_configuration_root_assignable_lists_only_the_settable_properties_for_each_project_kind():
    name = _configuration_name(PROJECT)
    r = call("get_metadata_details", {"projectName": PROJECT,
                                      "objectFqns": ["Configuration", RU_CONFIGURATION,
                                                     "Configuration." + name],
                                      "assignable": True})
    assert_ok(r, "the root's assignable view")
    assert_not_contains(r.text, "## Errors", "every form of the root address resolves")
    if r.text.count(ROOT_HEADING) != 3:
        _fail("each of the three addresses renders the canonical root heading: %r" % r.text[:900])
    for prop in NINE:
        assert_contains(r.text, "| %s |" % prop, "the root offers %s" % prop)
    for closed in CLOSED_ROWS:
        assert_not_contains(r.text, closed, "the root never offers %s" % closed)
    assert_contains(r.text, "get_configuration_properties also reads its name, behaviour settings and "
                    "languages.", "the view says what else reads the root, claiming no more than it reads")

    ext = call("get_metadata_details", {"projectName": TESTS_PROJECT, "objectFqns": ["Configuration"],
                                        "assignable": True})
    assert_ok(ext, "the extension root's assignable view")
    assert_contains(ext.text, ROOT_HEADING, "an extension's own root is addressable")
    assert_contains(ext.text, "| version |", "an extension root offers its version")
    # Issue #1062: three of the extension's own settings are offered on an extension root (and only there).
    for own in EXTENSION_ONLY_ROWS[:2] + EXTENSION_ONLY_ROWS[3:]:
        assert_contains(ext.text, own, "an extension root offers %s" % own)
    for closed in [EXTENSION_ONLY_ROWS[2], "| compatibilityMode |"] + CLOSED_ROWS:
        assert_not_contains(ext.text, closed, "an extension root never offers %s" % closed)
    for own in EXTENSION_ONLY_ROWS:
        assert_not_contains(r.text, own, "a configuration root never offers %s" % own)
    assert_no_diff("a read must not change the project")


@e2e_test(tool="get_metadata_details", kind="read")
def test_configuration_root_default_view_routes_to_the_root_readers():
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": ["Configuration"]})
    assert_ok(r, "the root in the default view is a per-object row, not a whole-call error")
    assert_contains(r.text, "## Errors", "the default view does not render the root")
    assert_contains(r.text, "get_configuration_properties", "the row names the tool that reads the root")
    assert_contains(r.text, "assignable", "the row names the view that lists what is settable")
    assert_not_contains(r.text, "Invalid FQN", "the root is a valid address, not a malformed one")
    assert_no_diff("a read must not change the project")


# ──────────────────────────────────────────────────────────────────────────────
# modify_metadata: writes
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_takes_all_nine_properties():
    name = _configuration_name(PROJECT)
    values = _values("base")
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration." + name,
                                 "properties": _properties(values)})
    _assert_written(r, "write the nine through 'Configuration.<Name>'")

    text = poll_disk_contains_all(ROOT_MDO, _disk_needles(values),
                                  ctx="the nine must land in the root's .mdo")
    _assert_localized_on_disk(text, values, "the base root")

    props = call("get_configuration_properties", {"projectName": PROJECT})
    assert_ok(props, "read the root back")
    assert_contains(props.text, "version: %s" % values["version"], "the model holds the new version")
    assert_contains(props.text, "vendor: %s" % values["vendor"], "the model holds the new vendor")
    assert_contains(props.text, "en: %s" % values["copyright"], "the model holds the new copyright")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_russian_token_sets_the_version():
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": RU_CONFIGURATION,
                                 "properties": [{"name": "version", "value": "7.4.1.743"}]})
    assert_ok(r, "write the version through the Russian token")
    s = r.structured if isinstance(r.structured, dict) else {}
    if s.get("fqn") != "Configuration" or s.get("applied") != ["version"]:
        _fail("the Russian token is echoed as 'Configuration' and applies the version: %r" % (s,))
    poll_disk_contains_all(ROOT_MDO, ["<version>7.4.1.743</version>"],
                           ctx="the version must land in the root's .mdo")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_of_an_extension_keeps_all_nine_and_its_states():
    """The issue's own scenario: an extension's version (and the rest) set through MCP. EDT's extension
    formatter writes a native property of an ADOPTED root only while no same-named property state says
    otherwise - none of the nine has one (the synonym's is exempt on a ConfigurationExtension) - so all
    nine must land; and the write must leave the root's <extension> block, its property states, as it
    was (EDT's own editor writes no state for these)."""
    before = read_fixture_file(TESTS_PROJECT_REL, ROOT_MDO)
    block_before = _EXTENSION_BLOCK.search(before)
    if not block_before:
        _fail("the extension fixture's root must carry its ConfigurationExtension block: %r" % before[:600])
    values = _values("ext")
    try:
        r = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                     "properties": _properties(values)})
        _assert_written(r, "write the nine on the extension root")

        text = poll_disk_contains_all(
            ROOT_MDO, _disk_needles(values) + [
                'xsi:type="mdclassExtension:ConfigurationExtension"',
                "<keepMappingToExtendedConfigurationObjectsByIDs>true"
                "</keepMappingToExtendedConfigurationObjectsByIDs>",
                "<namePrefix>tests_</namePrefix>",
                "<objectBelonging>Adopted</objectBelonging>"],
            ctx="all nine must land in the extension root's .mdo, its extension settings intact",
            fixture_rel=TESTS_PROJECT_REL)
        _assert_localized_on_disk(text, values, "the extension root")
        block_after = _EXTENSION_BLOCK.search(text)
        if not block_after:
            _fail("the extension root lost its ConfigurationExtension block:\n%s" % text[:900])
        states_before = [line.strip() for line in block_before.group(1).splitlines() if line.strip()]
        states_after = [line.strip() for line in block_after.group(1).splitlines() if line.strip()]
        if states_before != states_after:
            _fail("the write must leave the root's property states as they were: before %r, after %r"
                  % (states_before, states_after))

        props = call("get_configuration_properties", {"projectName": TESTS_PROJECT})
        assert_ok(props, "read the extension root back")
        assert_contains(props.text, "version: %s" % values["version"], "the extension's model holds it")
        assert_no_diff("the base configuration is never touched by a write to the extension's root")
    except E2ECallTimeout:
        # NO cleanup here: the timed-out call may still be writing these very files, and a git reset
        # would race it. The orchestrator aborts the run on this.
        raise
    except BaseException:
        restore_extension_fixture("a write to the extension's configuration root")
        raise
    else:
        restore_extension_fixture("a write to the extension's configuration root")


def _set_compatibility_mode(address, mode):
    result = call("modify_metadata", {"projectName": PROJECT, "fqn": address,
                                     "properties": [{"name": "compatibilityMode", "value": mode}]})
    assert_ok(result, "set compatibilityMode through " + address)
    data = result.structured
    if (data.get("fqn") != "Configuration" or data.get("applied") != ["compatibilityMode"]
            or data.get("persisted") is not True):
        _fail("expected a persisted compatibilityMode on the canonical root: %r" % data)
    assert_marker_contract(data, "setting compatibilityMode")
    poll_disk_contains_all(ROOT_MDO, ["<compatibilityMode>%s</compatibilityMode>" % mode],
                           ctx="export the changed compatibility mode before reading the model")
    props = call("get_configuration_properties", {"projectName": PROJECT})
    assert_ok(props, "read compatibilityMode back")
    assert_contains(props.text, "compatibilityMode: " + mode, "the model holds the requested mode")
    return data.get("message", "")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_compatibility_mode_warns_about_the_checked_extension():
    """#1242. The fixture and the extension both start at 8.5.1. Only the base may change."""
    prefix = "Extension '%s': " % TESTS_PROJECT
    for address in ("Configuration", RU_CONFIGURATION):
        warning = _set_compatibility_mode(address, "8.3.10")
        for token in ("Checked compatibilityMode", "configurationExtensionCompatibilityMode"):
            assert_contains(warning, prefix + token, "the result warns about both effects on the extension")
        assert_no_diff_rel(TESTS_PROJECT_REL, "a change to the base must leave the extension untouched")
        restored = _set_compatibility_mode(address, "8.5.1")
        assert_not_contains(restored, prefix, "the extension matches the restored base")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_compatibility_mode_lists_runtime_values_and_refuses_invalid_writes():
    view = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": ["Configuration"], "assignable": True})
    assert_ok(view, "list modes for the fixture runtime")
    rows = [line for line in view.text.splitlines() if line.startswith("| compatibilityMode |")]
    if len(rows) != 1:
        _fail("expected one compatibilityMode row: %r" % rows)
    cells = [cell.strip() for cell in rows[0].strip("|").split("|")]
    if len(cells) != 4 or cells[1] != "ENUM":
        _fail("compatibilityMode must be an enum: %r" % cells)
    allowed = {v.strip() for v in cells[3].split(",")}
    if not {"8.3.6", "8.3.10", "8.5.1"} <= allowed or "8.3.5" in allowed:
        _fail("expected the EDT mode list for 8.5.1: %r" % allowed)
    err = assert_error(call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Configuration",
        "properties": [{"name": "version", "value": "1.2.4.2"}, {"name": "compatibilityMode", "value": "8.3.5"}]}),
        "a mode outside the runtime list")
    assert_error_quality(err, names=["compatibilityMode", "8.3.5"], suggests=["Runtime-Version", "Allowed", "8.3.10"])
    assert_no_diff("a bad compatibility mode refuses the whole batch")
    err = assert_error(call("modify_metadata", {
        "projectName": TESTS_PROJECT, "fqn": "Configuration",
        "properties": [{"name": "compatibilityMode", "value": "8.3.10"}]}), "an adopted mode is controlled by state")
    assert_error_quality(err, names=["compatibilityMode"], suggests=["state", "Checked"])
    assert_no_diff_rel(TESTS_PROJECT_REL, "a refused mode leaves the extension untouched")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_data_lock_control_mode_is_listed_and_settable():
    """Issue #1152: the root's data lock control mode is a plain enum setting of a native root - listed with
    its allowed values by the assignable view, set through the shared enum validation (the fixture holds
    Managed), exported with the 'Configuration' top object."""
    view = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": ["Configuration"],
                                         "assignable": True})
    assert_ok(view, "the root's assignable view")
    row = [line for line in (view.text or "").splitlines() if line.startswith("| dataLockControlMode |")]
    if len(row) != 1:
        _fail("the assignable view lists dataLockControlMode exactly once: %r" % (view.text or "")[:900])
    cells = [c.strip() for c in row[0].strip().strip("|").split("|")]
    if len(cells) != 4 or cells[1] != "ENUM" or cells[2] != "Managed":
        _fail("the row is an ENUM holding the fixture's Managed: %r" % (row[0],))
    allowed = {v.strip() for v in cells[3].split(",")}
    if allowed != {"Automatic", "Managed", "AutomaticAndManaged"}:
        _fail("the row lists exactly the three allowed values: %r" % (row[0],))

    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration",
                                 "properties": [{"name": "dataLockControlMode", "value": "AutomaticAndManaged"}]})
    assert_ok(r, "set the root's data lock control mode")
    s = r.structured if isinstance(r.structured, dict) else {}
    if s.get("fqn") != "Configuration" or s.get("applied") != ["dataLockControlMode"]:
        _fail("the root is echoed as 'Configuration' and applies the data lock mode: %r" % (s,))
    if s.get("persisted") is not True:
        _fail("the root's export must be accepted: %r" % (s,))
    poll_disk_contains_all(ROOT_MDO, ["<dataLockControlMode>AutomaticAndManaged</dataLockControlMode>"],
                           ctx="the new mode must land in the root's .mdo")

    props = call("get_configuration_properties", {"projectName": PROJECT})
    assert_ok(props, "read the root back")
    assert_contains(props.text, "dataLockControlMode: AutomaticAndManaged", "the model holds the new data lock mode")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_data_lock_control_mode_refuses_a_bad_value_and_an_extension_root():
    err = assert_error(call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Configuration",
        "properties": [{"name": "dataLockControlMode", "value": "Sometimes"}]}), "a bad data lock mode")
    assert_error_quality(err, names=["Sometimes", "dataLockControlMode"],
                         suggests=["Allowed", "AutomaticAndManaged", "Managed"],
                         ctx="a bad enum value is refused with the allowed values")
    assert_no_diff("a refused value changes nothing")

    err = assert_error(call("modify_metadata", {
        "projectName": TESTS_PROJECT, "fqn": "Configuration",
        "properties": [{"name": "dataLockControlMode", "value": "Managed"}]}),
        "the data lock mode on an extension root")
    assert_error_quality(err, names=["dataLockControlMode"], suggests=["is a setting of a configuration", "extension"],
                         ctx="an extension's root does not take the data lock mode")
    assert_no_diff_rel(TESTS_PROJECT_REL, "the refused extension write changed nothing")


def _default_roles_row(text):
    """The one `| defaultRoles | ... |` row of an assignable view, as its cells."""
    rows = [line for line in (text or "").splitlines() if line.startswith("| defaultRoles |")]
    if len(rows) != 1:
        _fail("the assignable view lists defaultRoles exactly once: %r" % (text or "")[:900])
    return [c.strip() for c in rows[0].strip().strip("|").split("|")]


def _default_roles_on_disk():
    """The role references of the root's own <defaultRoles> elements (not the extension block's state)."""
    text = read_fixture_file(PROJECT_REL, ROOT_MDO)
    return re.findall(r"<defaultRoles>(Role\.[^<]+)</defaultRoles>", text)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_default_roles_are_listed_and_settable():
    """Issue #1169: the root's defaultRoles is a list of Role references of a native root - listed by the
    assignable view with the current roles, replaced as a whole (a name twice counts once, the Russian type
    token works, [] clears), exported with the 'Configuration' top object."""
    for role in ("E2EDefRole1", "E2EDefRole2"):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Role." + role}), "seed " + role)

    view = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": ["Configuration"],
                                         "assignable": True})
    assert_ok(view, "the root's assignable view")
    cells = _default_roles_row(view.text)
    if cells[1] != "MANY_REFERENCE" or cells[2] != "[]":
        _fail("defaultRoles is a MANY_REFERENCE row, empty in the fixture: %r" % (cells,))

    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration", "properties": [
        {"name": "defaultRoles", "value": ["Role.E2EDefRole1", "Role.E2EDefRole2", "Role.E2EDefRole1"]}]})
    assert_ok(r, "set the root's default roles")
    s = r.structured if isinstance(r.structured, dict) else {}
    if s.get("fqn") != "Configuration" or s.get("applied") != ["defaultRoles"] or s.get("persisted") is not True:
        _fail("the root is echoed as 'Configuration', applies defaultRoles and is persisted: %r" % (s,))
    poll_disk_contains_all(ROOT_MDO, ["<defaultRoles>Role.E2EDefRole1</defaultRoles>",
                                      "<defaultRoles>Role.E2EDefRole2</defaultRoles>"],
                           ctx="both roles must land in the root's .mdo")
    if sorted(_default_roles_on_disk()) != ["Role.E2EDefRole1", "Role.E2EDefRole2"]:
        _fail("a role named twice is written once: %r" % (_default_roles_on_disk(),))
    back = _default_roles_row(call("get_metadata_details", {"projectName": PROJECT,
                                                            "objectFqns": ["Configuration"],
                                                            "assignable": True}).text)
    if back[2] != '["Role.E2EDefRole1","Role.E2EDefRole2"]':
        _fail("the assignable view reads the new roles back: %r" % (back,))

    # a full replace, addressed by the Russian type token
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration", "properties": [
        {"name": "defaultRoles", "value": [RU_ROLE + ".E2EDefRole2"]}]})
    assert_ok(r, "replace the default roles by a Russian-token reference")
    poll_disk_contains_all(ROOT_MDO, ["<defaultRoles>Role.E2EDefRole2</defaultRoles>"],
                           ctx="the replaced list must land in the root's .mdo")
    if _default_roles_on_disk() != ["Role.E2EDefRole2"]:
        _fail("the write replaces the whole list: %r" % (_default_roles_on_disk(),))

    # an empty array clears the list
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration",
                                       "properties": [{"name": "defaultRoles", "value": []}]}),
              "clear the default roles")
    poll_disk_contains_all(ROOT_MDO, ["<name>"], ctx="the root's .mdo is written",
                           check=lambda text: "<defaultRoles>" not in text)
    props = call("get_configuration_properties", {"projectName": PROJECT})
    assert_ok(props, "read the root back")
    assert_not_contains(props.text, "E2EDefRole", "the model holds no default role after the clear")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_default_roles_refuses_an_unknown_role_and_a_non_role():
    before = _default_roles_on_disk()
    err = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration", "properties": [
        {"name": "defaultRoles", "value": ["Role.NoSuchRole1169"]}]}), "an unknown role")
    assert_error_quality(err, names=["Role.NoSuchRole1169", "defaultRoles"], suggests=["not found"],
                         ctx="an unknown role is refused by name")
    err = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration", "properties": [
        {"name": "defaultRoles", "value": "Role.NoSuchRole1169"}]}), "a list property given a scalar")
    assert_error_quality(err, names=["defaultRoles"], suggests=["array"],
                         ctx="the list property wants an array")
    err = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration", "properties": [
        {"name": "standaloneConfigurationRestrictionRoles", "value": []}]}), "the sibling role list")
    assert_error_quality(err, names=["standaloneConfigurationRestrictionRoles"], suggests=["defaultRoles"],
                         ctx="the sibling role list stays closed and the refusal lists defaultRoles")
    assert_no_diff("every refusal comes before anything is written")
    if _default_roles_on_disk() != before:
        _fail("a refused call must leave the root's default roles as they were")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_default_roles_of_an_extension_replace_its_own_list():
    """Issue #1169, the extension: the fixture marks the root's defaultRoles Extended (so EDT's writer keeps
    the list) and holds its own role. The assignable view lists the role; clearing and setting it again lands
    in the extension's .mdo and leaves the root's property states exactly as they were."""
    before = read_fixture_file(TESTS_PROJECT_REL, ROOT_MDO)
    block_before = _EXTENSION_BLOCK.search(before)
    if not block_before or "<defaultRoles>Extended</defaultRoles>" not in block_before.group(1):
        _fail("the extension fixture's root must hold defaultRoles in the Extended state: %r" % before[:600])
    try:
        view = call("get_metadata_details", {"projectName": TESTS_PROJECT, "objectFqns": ["Configuration"],
                                             "assignable": True})
        assert_ok(view, "the extension root's assignable view")
        cells = _default_roles_row(view.text)
        if cells[1] != "MANY_REFERENCE" or cells[2] != '["Role.tests_DefaultRole"]':
            _fail("the extension root lists its own default role: %r" % (cells,))

        assert_ok(call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                           "properties": [{"name": "defaultRoles", "value": []}]}),
                  "clear the extension's default roles")
        poll_disk_contains_all(ROOT_MDO, ["<defaultRoles>Extended</defaultRoles>"],
                               ctx="the cleared list must reach the extension root's .mdo",
                               fixture_rel=TESTS_PROJECT_REL,
                               check=lambda text: "<defaultRoles>Role." not in text)

        r = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration", "properties": [
            {"name": "defaultRoles", "value": ["Role.tests_DefaultRole"]}]})
        assert_ok(r, "set the extension's own role as its default role")
        s = r.structured if isinstance(r.structured, dict) else {}
        if s.get("applied") != ["defaultRoles"] or s.get("persisted") is not True:
            _fail("defaultRoles is applied and persisted on the extension root: %r" % (s,))
        text = poll_disk_contains_all(ROOT_MDO, ["<defaultRoles>Role.tests_DefaultRole</defaultRoles>"],
                                      ctx="the role must land in the extension root's .mdo",
                                      fixture_rel=TESTS_PROJECT_REL)
        block_after = _EXTENSION_BLOCK.search(text)
        if not block_after or [l.strip() for l in block_after.group(1).splitlines() if l.strip()] != [
                l.strip() for l in block_before.group(1).splitlines() if l.strip()]:
            _fail("the write must leave the root's property states as they were:\n%s" % text[:900])

        err = assert_error(call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                                    "properties": [{"name": "defaultRoles",
                                                                    "value": ["Role.NoSuchRole1169"]}]}),
                           "an unknown role on an extension root")
        assert_error_quality(err, names=["Role.NoSuchRole1169"], suggests=["not found"],
                             ctx="an unknown role is refused on an extension root as well")
        assert_no_diff("the base configuration is never touched by a write to the extension's root")
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture("a write to the extension root's default roles")
        raise
    else:
        restore_extension_fixture("a write to the extension root's default roles")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_default_roles_of_an_extension_refuses_an_adopted_role():
    """Issue #1169: an extension's defaultRoles takes only the extension's own roles - EDT's editor offers just
    those and its check configuration-extension-default-roles reports an adopted role. A base role adopted into
    the extension resolves there, but the write is refused, naming the role, and the extension's .mdo is as it was."""
    try:
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Role.E2EAdopted1169"}),
                  "seed a base role")
        assert_ok(call("adopt_metadata_object", {"projectName": PROJECT, "fqn": "Role.E2EAdopted1169"}),
                  "adopt the base role into the extension")
        poll_disk_contains_all(ROOT_MDO, ["E2EAdopted1169"], fixture_rel=TESTS_PROJECT_REL,
                               ctx="the adopted role reaches the extension root's .mdo")
        # Adopting registers the role in the extension root's .mdo: compare against the state after that.
        before = read_fixture_file(TESTS_PROJECT_REL, ROOT_MDO)
        err = assert_error(call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                                    "properties": [{"name": "defaultRoles",
                                                                    "value": ["Role.tests_DefaultRole",
                                                                              "Role.E2EAdopted1169"]}]}),
                           "an adopted role as a default role of the extension")
        assert_error_quality(err, names=["Role.E2EAdopted1169", "defaultRoles"], suggests=["adopted", "own roles"],
                             ctx="the adopted role is named and the refusal says only own roles are taken")
        if read_fixture_file(TESTS_PROJECT_REL, ROOT_MDO) != before:
            _fail("a refused call must leave the extension root's .mdo as it was")
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture("an adopted role refused as a default role")
        raise
    else:
        restore_extension_fixture("an adopted role refused as a default role")


# ──────────────────────────────────────────────────────────────────────────────
# modify_metadata: refusals (nothing may change)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_refuses_what_it_does_not_take():
    name = _configuration_name(PROJECT)

    err = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration",
                                                "properties": [{"name": "scriptVariant",
                                                                "value": "English"}]}),
                       "a behaviour setting")
    assert_error_quality(err, names=["scriptVariant"], suggests=["configuration root", "version", "compatibilityMode"],
                         ctx="a behaviour setting is refused with the settable list")

    err = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration",
                                                "properties": [{"name": "name", "value": "Renamed"}]}),
                       "the root's name")
    assert_error_quality(err, names=["'name'"], suggests=["configuration root", "version"],
                         ctx="the name is refused on the root")
    assert_not_contains(err, "rename_metadata_object", "the root has no cascading rename to point at")

    err = assert_error(call("modify_metadata", {
        "projectName": TESTS_PROJECT, "fqn": "Configuration",
        "properties": [{"name": "configurationExtensionPurpose", "value": "Patch"}]}),
        "an extension's own setting that stays with EDT")
    assert_error_quality(err, names=["configurationExtensionPurpose"],
                         suggests=["configuration root", "version"],
                         ctx="the extension purpose stays with EDT")

    err = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration",
                                                "content": [{"metadata": "Catalog.Catalog"}]}),
                       "a content payload")
    assert_error_quality(err, names=["'content'"], suggests=["configuration root", "'properties'"],
                         ctx="the root takes only 'properties'")

    err = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": "Configuration.NotThisOne",
                                                "properties": [{"name": "version", "value": "1.0"}]}),
                       "another configuration's Name")
    assert_error_quality(err, names=["NotThisOne", name], suggests=["'Configuration'"],
                         ctx="another Name is refused with the real one")

    assert_no_diff("every refusal comes before anything is written")
    assert_no_diff_rel(TESTS_PROJECT_REL, "the refused extension write changed nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_configuration_root_is_refused_in_an_external_objects_project():
    r = call("modify_metadata", {"projectName": EXT_OBJECTS_PROJECT, "fqn": "Configuration",
                                 "properties": [{"name": "version", "value": "7.4.1.744"}]})
    err = assert_error(r, "a root write in an external-objects project")
    if err.startswith("Project not found"):
        raise E2ESkip("the %s fixture is not loaded on this stand" % EXT_OBJECTS_PROJECT)
    assert_error_quality(err, names=[EXT_OBJECTS_PROJECT], suggests=["external-objects", "'Configuration'"],
                         ctx="an external-objects project has no root of its own")

    details = call("get_metadata_details", {"projectName": EXT_OBJECTS_PROJECT,
                                            "objectFqns": ["Configuration"], "assignable": True})
    assert_ok(details, "the root of an external-objects project is a per-object row")
    assert_contains(details.text, "## Errors", "it is not rendered")
    assert_contains(details.text, "external-objects", "the row says why")
    assert_not_contains(details.text, ROOT_HEADING, "the LINKED base is never shown as this project's root")

    assert_no_diff("the linked base configuration is never written")
    assert_no_diff_rel(EXT_OBJECTS_REL, "the external-objects project is never written")
