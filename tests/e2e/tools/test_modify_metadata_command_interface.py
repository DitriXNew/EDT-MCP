"""
e2e tests for a section's COMMAND INTERFACE (#666): get_metadata_details renders it, and
modify_metadata's commands[] payload changes command visibility (common and per role), placement
into a panel group and order within a group.

    get_metadata_details(objectFqns=["Subsystem.X.CommandInterface"])
    modify_metadata(fqn="Subsystem.X.CommandInterface",
                    commands=[{command, visible?, roles?, group?, after? | before?}])

The section is EDT's COMPUTED command interface: it lists the commands of the subsystem's content
objects and is recomputed asynchronously after a change, so a read that follows a write polls until
the expected state shows. A write runs EDT's own customization tasks in one BM write transaction and
exports the section's CommandInterface.cmi - asserted structurally on disk below, fragment by
fragment, in the platform's own serialization.

FIXTURE: Subsystem.Subsystem (included in the command interface, empty content, an empty
CommandInterface.cmi) and Catalog.Catalog. A write test first adds Catalog.Catalog to the subsystem's
content, which puts the catalog's OpenList (NavigationPanelOrdinary, visible) and Create
(ActionsPanelCreate, hidden by default) standard commands into the section.

reset: kind="write-metadata" -> reset_fixture()+reset_model() after each test.
"""

import re
import time
import xml.etree.ElementTree as ET

from harness import (
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_tree_unchanged,
    tree_snapshot,
    poll_disk_contains_all,
    read_fixture_file,
    split_markdown_row,
    wait_for_project_ready,
    e2e_test,
    restore_extension_fixture,
    E2ECallTimeout,
    PROJECT,
    PROJECT_REL,
    TESTS_PROJECT,
    TESTS_PROJECT_REL,
)


SECTION = "Subsystem.Subsystem.CommandInterface"
CMI = "src/Subsystems/Subsystem/CommandInterface.cmi"
OPEN_LIST = "Catalog.Catalog.StandardCommand.OpenList"
CREATE = "Catalog.Catalog.StandardCommand.Create"
ROLE = "E2ECiRole"


def _read(fqns, **extra):
    args = {"projectName": PROJECT, "objectFqns": fqns}
    args.update(extra)
    r = call("get_metadata_details", args)
    assert_ok(r, "read %s" % fqns)
    return r.text or ""


def _groups(text):
    """{group id: (heading line, [(command, visible, roles, customized), ...])} of a rendered section."""
    groups = {}
    current = None
    for line in text.splitlines():
        if line.startswith("### "):
            current = line[4:].split(" ", 1)[0]
            groups[current] = (line, [])
            continue
        if current is None:
            continue
        cells = split_markdown_row(line)
        if len(cells) == 6 and cells[0].isdigit():
            # An extension's read adds an Origin column after the command: not part of the row compared here.
            cells = cells[:2] + cells[3:]
        if len(cells) == 5 and cells[0].isdigit():
            groups[current][1].append(tuple(cells[1:]))
    return groups


def _origins(text):
    """{command: 'extension' | 'base'} of an extension's rendered section (the Origin column)."""
    origins = {}
    for line in text.splitlines():
        cells = split_markdown_row(line)
        if len(cells) == 6 and cells[0].isdigit():
            origins[cells[1]] = cells[2]
    return origins


def _poll_section(predicate, what, timeout=60):
    """Re-read the computed section until predicate(groups) holds: EDT recomputes it asynchronously."""
    deadline = time.time() + timeout
    text = ""
    while time.time() < deadline:
        text = _read([SECTION])
        if predicate(_groups(text)):
            return text
        time.sleep(1.0)
    raise AssertionError("%s did not show within %ss:\n%s" % (what, timeout, text[:2000]))


def _commands_of(groups, group_id):
    return [row[0] for row in groups.get(group_id, ("", []))[1]]


def _row(groups, command):
    for _, rows in groups.values():
        for row in rows:
            if row[0] == command:
                return row
    return None


def _seed_catalog_in_section():
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "Subsystem.Subsystem",
                                 "content": [{"op": "add", "metadata": "Catalog.Catalog"}]})
    assert_ok(r, "add Catalog.Catalog to the subsystem content")
    wait_for_project_ready()
    return _poll_section(lambda g: OPEN_LIST in _commands_of(g, "NavigationPanelOrdinary")
                         and CREATE in _commands_of(g, "ActionsPanelCreate"),
                         "the catalog's commands in the section")


def _modify(commands, fqn=SECTION):
    return call("modify_metadata", {"projectName": PROJECT, "fqn": fqn, "commands": commands})


def _structured(r, ctx):
    assert r.structured is not None, "%s: JSON tool must return structuredContent: %r" % (ctx, r.raw)
    return r.structured


# ══════════════════════════════════════════════════════════════════════════════
# Read — the computed section, by panel group, in both languages
# ══════════════════════════════════════════════════════════════════════════════

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_command_interface_read_lists_panel_groups_and_content_commands():
    text = _seed_catalog_in_section()
    assert_contains(text, "## Command interface: Subsystem.Subsystem", "the section heading")
    groups = _groups(text)
    for group in ("NavigationPanelImportant", "NavigationPanelOrdinary", "NavigationPanelSeeAlso",
                  "ActionsPanelCreate", "ActionsPanelReports", "ActionsPanelTools"):
        assert group in groups, "every standard panel group must render, missing %s:\n%s" % (group, text[:1500])
    assert "(ПанельНавигацииОбычное) - navigation panel, order: automatic" in groups["NavigationPanelOrdinary"][0], \
        "the heading names the Russian id, the panel and the order mode: %r" % (groups["NavigationPanelOrdinary"][0],)
    assert _row(groups, OPEN_LIST) == (OPEN_LIST, "yes", "-", "-"), \
        "OpenList is visible and not customized by default: %r" % (_row(groups, OPEN_LIST),)
    assert _row(groups, CREATE) == (CREATE, "no", "-", "-"), \
        "Create is hidden by default in the actions panel: %r" % (_row(groups, CREATE),)

    # The Russian address reads the SAME section.
    ru = _read(["Подсистема.Subsystem.КомандныйИнтерфейс"])
    assert_contains(ru, "## Command interface: Subsystem.Subsystem", "the Russian tokens address the same section")
    assert _commands_of(_groups(ru), "NavigationPanelOrdinary") == [OPEN_LIST], ru[:1500]


@e2e_test(tool="get_metadata_details", kind="read")
def test_command_interface_read_main_section_and_refusals():
    text = _read(["Configuration.MainSectionCommandInterface", "Конфигурация.КомандныйИнтерфейсОсновногоРаздела",
                  "Configuration.CommandInterface", "Catalog.Catalog.CommandInterface",
                  "Subsystem.NoSuch.CommandInterface"])
    assert text.count("## Command interface: Configuration") == 2, \
        "the main section renders under both spellings:\n%s" % text[:1500]
    errors = text[text.find("## Errors"):]
    assert "## Errors" in text, text[:1500]
    assert_contains(errors, "is the sections panel", "Configuration.CommandInterface is refused with the reason")
    assert_contains(errors, "only a subsystem and the configuration have a section command interface",
                    "a catalog has no section - refused instead of rendering Catalog.Catalog")
    assert "Catalog: Catalog" not in text, \
        "a misaddressed command interface must not render its owner:\n%s" % text[:1500]
    assert_contains(errors, "Subsystem not found: Subsystem.NoSuch", "an unknown subsystem names itself")

    assignable = _read([SECTION], assignable=True)
    assert_contains(assignable, "a command interface has no assignable properties",
                    "assignable mode points at the commands payload instead")


# ══════════════════════════════════════════════════════════════════════════════
# Write — visibility (common + per role), Russian tokens, disk + model read-back
# ══════════════════════════════════════════════════════════════════════════════

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_visibility_and_role_override():
    r = call("create_metadata", {"projectName": PROJECT, "fqn": "Role." + ROLE})
    assert_ok(r, "seed a role")
    wait_for_project_ready()
    _seed_catalog_in_section()

    w = _modify([{"command": "Справочник.Catalog.СтандартнаяКоманда.ОткрытьСписок", "visible": False,
                  "roles": [{"role": "Роль." + ROLE, "visible": True}]}],
                fqn="Подсистема.Subsystem.КомандныйИнтерфейс")
    assert_ok(w, "hide OpenList for everyone but one role, addressed in Russian")
    s = _structured(w, "visibility write")
    assert s.get("action") == "modified" and s.get("fqn") == SECTION, s
    assert s.get("commands") == {"visibility": 1, "placement": 0, "order": 0}, s
    assert s.get("persisted") is True, "the change must be exported, not only committed: %r" % (s,)
    assert s["stored"]["commands"][OPEN_LIST] == {
        "visible": {"common": False, "roles": {"Role." + ROLE: True}}, "group": "default"}, s["stored"]

    # ON DISK: the platform's own fragment shape - common false is the omitted default, the role
    # override is a <for> element.
    disk = poll_disk_contains_all(CMI, ["<command>%s</command>" % OPEN_LIST, "<role>Role.%s</role>" % ROLE],
                                  ctx="the visibility fragment lands in the section's CommandInterface.cmi")
    fragment = re.search(r"<visibilityFragments>\s*<command>%s</command>(.*?)</visibilityFragments>"
                         % re.escape(OPEN_LIST), disk, re.S)
    assert fragment, disk
    assert "<common>true</common>" not in fragment.group(1), "common must be false: %s" % fragment.group(1)
    assert re.search(r"<for>\s*<value>true</value>\s*<role>Role\.%s</role>\s*</for>" % ROLE, fragment.group(1)), \
        fragment.group(1)

    # MODEL: the recomputed section shows it.
    _poll_section(lambda g: _row(g, OPEN_LIST) == (OPEN_LIST, "no", "Role.%s: yes" % ROLE, "visibility"),
                  "the hidden OpenList with its role override")

    # Dropping the override and restoring the default visibility removes the whole fragment.
    back = _modify([{"command": OPEN_LIST, "visible": True, "roles": [{"role": "Role." + ROLE, "visible": "default"}]}])
    assert_ok(back, "restore the default visibility")
    assert _structured(back, "restore")["stored"]["commands"][OPEN_LIST]["visible"] == "default", back.structured
    _poll_section(lambda g: _row(g, OPEN_LIST) == (OPEN_LIST, "yes", "-", "-"), "OpenList back to its defaults")


# ══════════════════════════════════════════════════════════════════════════════
# Write — placement into another panel group + order by anchor
# ══════════════════════════════════════════════════════════════════════════════

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_move_and_order():
    _seed_catalog_in_section()
    w = _modify([{"command": CREATE, "visible": True, "group": "NavigationPanelOrdinary", "before": OPEN_LIST}])
    assert_ok(w, "move Create into the navigation panel, before OpenList")
    s = _structured(w, "move write")
    assert s.get("commands") == {"visibility": 1, "placement": 1, "order": 1}, s
    assert s["stored"]["commands"][CREATE]["group"] == "NavigationPanelOrdinary", s["stored"]
    assert s["stored"]["order"] == {"NavigationPanelOrdinary": [CREATE, OPEN_LIST]}, s["stored"]

    disk = poll_disk_contains_all(CMI, ["<placementFragments>", "<orderFragments>"],
                                  ctx="placement and order land in CommandInterface.cmi")
    assert re.search(r"<placementFragments>\s*<group>NavigationPanelOrdinary</group>\s*<commands>%s</commands>"
                     % re.escape(CREATE), disk), disk
    assert re.search(r"<orderFragments>\s*<group>NavigationPanelOrdinary</group>\s*<commands>%s</commands>"
                     r"\s*<commands>%s</commands>\s*</orderFragments>" % (re.escape(CREATE), re.escape(OPEN_LIST)),
                     disk), disk

    text = _poll_section(lambda g: _commands_of(g, "NavigationPanelOrdinary") == [CREATE, OPEN_LIST]
                         and CREATE not in _commands_of(g, "ActionsPanelCreate"),
                         "Create first in NavigationPanelOrdinary")
    groups = _groups(text)
    assert "order: custom" in groups["NavigationPanelOrdinary"][0], groups["NavigationPanelOrdinary"][0]
    assert _row(groups, CREATE) == (CREATE, "yes", "-", "placement, visibility"), _row(groups, CREATE)

    # An entry that only reorders, and one asking for what the command already has, are read back too.
    reorder = _modify([{"command": OPEN_LIST, "before": CREATE}, {"command": CREATE, "visible": True}])
    assert_ok(reorder, "reorder OpenList before Create")
    s = _structured(reorder, "reorder write")
    assert s.get("commands") == {"visibility": 0, "placement": 0, "order": 1}, s
    assert s["stored"]["commands"] == {
        OPEN_LIST: {"visible": "default", "group": "default"},
        CREATE: {"visible": {"common": True, "roles": {}}, "group": "NavigationPanelOrdinary"}}, s["stored"]
    assert s["stored"]["order"] == {"NavigationPanelOrdinary": [OPEN_LIST, CREATE]}, s["stored"]
    assert "unchanged" not in s, s
    _poll_section(lambda g: _commands_of(g, "NavigationPanelOrdinary") == [OPEN_LIST, CREATE],
                  "OpenList first in NavigationPanelOrdinary")

    # Moving it back to its default group (named in Russian) removes the stored placement.
    back = _modify([{"command": CREATE, "group": "ПанельДействийСоздать"}])
    assert_ok(back, "move Create back to its default group")
    assert _structured(back, "move back")["stored"]["commands"][CREATE]["group"] == "default", back.structured
    _poll_section(lambda g: CREATE in _commands_of(g, "ActionsPanelCreate"), "Create back in ActionsPanelCreate")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_of_a_new_subsystem():
    # A subsystem created a moment ago has never had its section customized: the first write must
    # create the command interface object under the platform's own FQN and export it.
    name = "E2ECiFresh"
    r = call("create_metadata", {"projectName": PROJECT, "fqn": "Subsystem." + name})
    assert_ok(r, "seed a subsystem")
    wait_for_project_ready()
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "Subsystem." + name,
                                 "content": [{"op": "add", "metadata": "Catalog.Catalog"}]})
    assert_ok(r, "add Catalog.Catalog to the new subsystem")
    wait_for_project_ready()
    section = "Subsystem.%s.CommandInterface" % name
    deadline = time.time() + 60
    while OPEN_LIST not in _read([section]) and time.time() < deadline:
        time.sleep(1.0)

    w = _modify([{"command": OPEN_LIST, "group": "NavigationPanelImportant"}], fqn=section)
    assert_ok(w, "the first customization of a new section")
    s = _structured(w, "new section write")
    assert s.get("fqn") == section and s.get("persisted") is True, s
    assert s["stored"]["commands"][OPEN_LIST]["group"] == "NavigationPanelImportant", s["stored"]
    poll_disk_contains_all("src/Subsystems/%s/CommandInterface.cmi" % name,
                           ["<group>NavigationPanelImportant</group>", "<commands>%s</commands>" % OPEN_LIST],
                           ctx="the new section's CommandInterface.cmi carries the placement")


# ══════════════════════════════════════════════════════════════════════════════
# Batch — judged by its END state; a refusal anywhere writes nothing
# ══════════════════════════════════════════════════════════════════════════════

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_end_state_no_op_writes_nothing():
    _seed_catalog_in_section()
    before = tree_snapshot()
    r = _modify([{"command": OPEN_LIST, "visible": False}, {"command": OPEN_LIST, "visible": True}])
    assert_ok(r, "hide then show in one batch")
    s = _structured(r, "no-op batch")
    assert s.get("action") == "unchanged", "a batch whose END state is the current one changes nothing: %r" % (s,)
    assert s.get("unchanged") == [OPEN_LIST] and s.get("persisted") is False, s
    assert_tree_unchanged(before, "a no-op batch must not touch the disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_refusals_write_nothing():
    _seed_catalog_in_section()
    before = tree_snapshot()

    err = assert_error(_modify([{"command": "CommonCommand.NoSuch", "visible": False}]), "unknown command")
    assert_error_quality(err, names=["CommonCommand.NoSuch"], suggests=["content", OPEN_LIST], ctx="unknown command")

    err = assert_error(_modify([{"command": CREATE, "group": "NoSuchGroup"}]), "unknown group")
    assert_error_quality(err, names=["NoSuchGroup"], suggests=["NavigationPanelImportant", "ПанельНавигацииВажное"],
                         ctx="unknown group")

    err = assert_error(_modify([{"command": CREATE, "after": OPEN_LIST}]), "anchor in another group")
    assert_error_quality(err, names=[OPEN_LIST, "ActionsPanelCreate"], suggests=["group:'NavigationPanelOrdinary'"],
                         ctx="anchor in another group")

    err = assert_error(_modify([{"command": OPEN_LIST, "roles": [{"role": "Role.NoSuch", "visible": False}]}]),
                       "unknown role")
    assert_error_quality(err, names=["Role.NoSuch"], ctx="unknown role")

    # A valid entry followed by a bad one: the whole batch is refused before anything is written.
    err = assert_error(_modify([{"command": OPEN_LIST, "visible": False},
                                {"command": CREATE, "group": "NoSuchGroup"}]), "half-valid batch")
    assert_contains(err, "commands[1].group", "the refusal names the failing entry")

    err = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog",
                                                "commands": [{"command": OPEN_LIST, "visible": False}]}),
                       "commands on a catalog")
    assert_error_quality(err, names=["Catalog.Catalog"], suggests=["Subsystem.<Name>.CommandInterface"],
                         ctx="commands on a catalog")

    err = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": SECTION,
                                                "properties": [{"name": "comment", "value": "x"}]}),
                       "properties on a command interface")
    assert_contains(err, "'commands'", "properties on a command interface point at the commands payload")

    err = assert_error(_modify([{"command": OPEN_LIST, "visible": False}], fqn="Configuration.CommandInterface"),
                       "the sections panel")
    assert_contains(err, "sections panel", "the sections panel is out of scope, said so")

    assert_tree_unchanged(before, "no refusal may write anything")


# ══════════════════════════════════════════════════════════════════════════════
# Extension (#1049): the extension's OWN section works like a configuration's; an adopted one takes only
# the extension's own commands (visibility, roles, group), and writing it marks the owner's state Extended
# ══════════════════════════════════════════════════════════════════════════════

EXT_SUBSYSTEM = "tests_E2ECiSection"
EXT_COMMAND = "tests_E2ECiCmd"
EXT_SECTION = "Subsystem.%s.CommandInterface" % EXT_SUBSYSTEM
ADOPTED_SUBSYSTEM = "Subsystem.Subsystem"
ADOPTED_SECTION = ADOPTED_SUBSYSTEM + ".CommandInterface"
ADOPTED_CMI = "src/Subsystems/Subsystem/CommandInterface.cmi"
ADOPTED_MDO = "src/Subsystems/Subsystem/Subsystem.mdo"
MAIN_SECTION = "Configuration.MainSectionCommandInterface"


def _ext_read(fqn, project=TESTS_PROJECT):
    r = call("get_metadata_details", {"projectName": project, "objectFqns": [fqn]})
    assert_ok(r, "read %s in %s" % (fqn, project))
    return r.text or ""


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_of_an_extension_own_subsystem():
    # The extension owns the subsystem (objectBelonging Native): its section is stored like a
    # configuration's, so the same read and 'commands' write work and land in the extension's own .cmi.
    command = "CommonCommand." + EXT_COMMAND
    try:
        assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT, "fqn": "Subsystem." + EXT_SUBSYSTEM}),
                  "seed a subsystem the extension owns")
        assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT, "fqn": command}),
                  "seed a common command the extension owns")
        wait_for_project_ready()
        r = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Subsystem." + EXT_SUBSYSTEM,
                                     "content": [{"op": "add", "metadata": command}]})
        assert_ok(r, "add the command to the extension's own subsystem")
        wait_for_project_ready()

        deadline = time.time() + 60
        text = ""
        while time.time() < deadline:
            text = _ext_read(EXT_SECTION)
            if command in text:
                break
            time.sleep(1.0)
        assert_contains(text, "## Command interface: Subsystem.%s" % EXT_SUBSYSTEM,
                        "an extension's own section reads like a configuration's")
        assert command in text, "the content command shows in the own section:\n%s" % text[:1500]

        w = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": EXT_SECTION,
                                     "commands": [{"command": command, "visible": False}]})
        assert_ok(w, "hide the command in the extension's own section")
        s = _structured(w, "extension own section write")
        assert s.get("persisted") is True and s.get("fqn") == EXT_SECTION, s
        poll_disk_contains_all("src/Subsystems/%s/CommandInterface.cmi" % EXT_SUBSYSTEM,
                               ["<command>%s</command>" % command],
                               ctx="the visibility fragment lands in the extension's own CommandInterface.cmi",
                               fixture_rel=TESTS_PROJECT_REL)
        deadline = time.time() + 60
        row = None
        while time.time() < deadline:
            row = _row(_groups(_ext_read(EXT_SECTION)), command)
            if row is not None and row[1] == "no":
                break
            time.sleep(1.0)
        assert row is not None and row[1] == "no", "the read-back shows the command hidden: %r" % (row,)
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture("command interface of an extension's own subsystem")
        raise
    else:
        restore_extension_fixture("command interface of an extension's own subsystem")


def _ext_poll(fqn, predicate, what, timeout=60, project=TESTS_PROJECT):
    """Re-read a project section until predicate(text) holds: EDT recomputes it asynchronously."""
    deadline = time.time() + timeout
    text = ""
    while time.time() < deadline:
        text = _ext_read(fqn, project)
        if predicate(text):
            return text
        time.sleep(1.0)
    raise AssertionError("%s did not show within %ss:\n%s" % (what, timeout, text[:2000]))


def _ext_seed_adopted_section(command_name):
    """Adopt the base subsystem and give it a common command the extension owns; returns the command FQN."""
    command = "CommonCommand." + command_name
    assert_ok(call("adopt_metadata_object", {"projectName": PROJECT, "fqn": ADOPTED_SUBSYSTEM}),
              "adopt the base subsystem into the extension")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT, "fqn": command}),
              "seed a common command the extension owns")
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": ADOPTED_SUBSYSTEM,
                                       "content": [{"op": "add", "metadata": command}]}),
              "add the command to the adopted subsystem's content")
    wait_for_project_ready()
    return command


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_of_an_adopted_subsystem_own_command():
    command = "CommonCommand.tests_E2ECiAdoptedCmd"
    ctx = "command interface of an adopted subsystem"
    try:
        _ext_seed_adopted_section("tests_E2ECiAdoptedCmd")
        text = _ext_poll(ADOPTED_SECTION, lambda t: command in t, "the own command in the adopted section")
        assert_contains(text, "Adopted section of a configuration extension",
                        "the read of an adopted section says what it shows")
        assert _origins(text).get(command) == "extension", "the own command is marked as the extension's"

        w = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": ADOPTED_SECTION, "commands": [
            {"command": command, "visible": False, "group": "NavigationPanelOrdinary"}]})
        assert_ok(w, "hide and regroup the extension's own command in the adopted section")
        s = _structured(w, "adopted section write")
        assert s.get("persisted") is True, s
        assert s.get("extensionState") == "Extended", s
        assert isinstance(s.get("stateSwitched"), bool), s
        poll_disk_contains_all(ADOPTED_CMI, ["<command>%s</command>" % command, "NavigationPanelOrdinary"],
                               ctx="the settings land in the adopted subsystem's CommandInterface.cmi",
                               fixture_rel=TESTS_PROJECT_REL)
        poll_disk_contains_all(ADOPTED_MDO, ["<commandInterface>Extended</commandInterface>"],
                               ctx="the owner's command interface stays Extended in the .mdo",
                               fixture_rel=TESTS_PROJECT_REL)
        text = _ext_poll(ADOPTED_SECTION,
                         lambda t: (_row(_groups(t), command) or ("", ""))[1] == "no",
                         "the command hidden in the read-back")
        assert command in _commands_of(_groups(text), "NavigationPanelOrdinary"), text[:1500]

        # The same batch again changes nothing, so nothing is written - and the answer still says the
        # section is an adopted one whose owner is Extended, as the answer to the write did.
        before = tree_snapshot(fixture_rel=TESTS_PROJECT_REL)
        again = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": ADOPTED_SECTION, "commands": [
            {"command": command, "visible": False, "group": "NavigationPanelOrdinary"}]})
        assert_ok(again, "repeat the batch the adopted section already has")
        s = _structured(again, "adopted section no-op")
        assert s.get("action") == "unchanged" and s.get("unchanged") == [command], s
        assert s.get("persisted") is False, s
        assert s.get("extensionState") == "Extended" and s.get("stateSwitched") is False, \
            "a no-op in an adopted section reports its owner's state like a write does: %r" % (s,)
        assert_tree_unchanged(before, "a no-op batch in an adopted section must not touch the disk",
                              fixture_rel=TESTS_PROJECT_REL)
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture(ctx)
        raise
    else:
        restore_extension_fixture(ctx)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_of_the_extension_main_section_own_command():
    # The extension has no subsystem included in the command interface, so its main section lists the
    # commands of all its objects, the extension's own among them.
    command = "CommonCommand.tests_E2ECiMainCmd"
    ctx = "command interface of the extension's main section"
    try:
        assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT, "fqn": command}),
                  "seed a common command the extension owns")
        wait_for_project_ready()
        text = _ext_poll(MAIN_SECTION, lambda t: command in t, "the own command in the main section")
        assert_contains(text, "Adopted section of a configuration extension",
                        "the main section of an extension is an adopted one")
        w = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": MAIN_SECTION,
                                     "commands": [{"command": command, "visible": False}]})
        assert_ok(w, "hide the extension's own command in the main section")
        s = _structured(w, "main section write")
        assert s.get("persisted") is True and s.get("extensionState") == "Extended", s
        poll_disk_contains_all("src/Configuration/MainSectionCommandInterface.cmi",
                               ["<command>%s</command>" % command],
                               ctx="the settings land in the main section's .cmi", fixture_rel=TESTS_PROJECT_REL)
        poll_disk_contains_all("src/Configuration/Configuration.mdo",
                               ["<mainSectionCommandInterface>Extended</mainSectionCommandInterface>"],
                               ctx="the root's main-section state is Extended", fixture_rel=TESTS_PROJECT_REL)
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture(ctx)
        raise
    else:
        restore_extension_fixture(ctx)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_main_section_add_refusals_write_nothing():
    command = "CommonCommand.tests_E2ECiMainRefuse"
    ctx = "main section membership refusals"
    try:
        _ext_seed_adopted_section("tests_E2ECiMainRefuse")
        _ext_poll(ADOPTED_SECTION, lambda t: _row(_groups(t), command) is not None,
                  "the command in the included adopted section")
        _ext_poll(MAIN_SECTION, lambda t: _row(_groups(t), command) is None,
                  "the command absent from the managed main section")
        cases = [
            (MAIN_SECTION, [{"command": "CommonCommand.tests_NoSuchMain1049", "mainSection": "add"}],
             ["CommonCommand.tests_NoSuchMain1049"], ["resolved", "mainSection"]),
            (MAIN_SECTION, [{"command": command, "visible": False}], [command], ["mainSection:'add'"]),
            (MAIN_SECTION, [{"command": OPEN_LIST, "mainSection": "add"}],
             ["Catalog.Catalog", "adopted from the base"], ["own commands"]),
            (ADOPTED_SECTION, [{"command": command, "mainSection": "add"}],
             ["mainSection", ADOPTED_SECTION], [MAIN_SECTION]),
            (MAIN_SECTION, [{"command": command, "mainSection": "remove"}],
             [command, "no stored main-section placement"], ["visible:false"]),
            (MAIN_SECTION, [{"command": command, "mainSection": "replace"}],
             ["mainSection", "replace"], ["'add', 'remove'"]),
            (MAIN_SECTION, [{"command": command, "mainSection": "remove", "visible": False}],
             ["mainSection", "remove"], ["pass only command"]),
            (MAIN_SECTION, [{"command": command, "mainSection": "add", "before": OPEN_LIST}],
             ["before", MAIN_SECTION], ["'visible', 'roles' or 'group'"]),
            (MAIN_SECTION, [{"command": command, "mainSection": "add"},
                            {"command": command, "group": "NoSuch1049Group"}],
             ["NoSuch1049Group"], ["group"]),
        ]
        for fqn, commands, names, suggestions in cases:
            before = tree_snapshot(fixture_rel=TESTS_PROJECT_REL)
            err = assert_error(_ext_modify(commands, fqn), ctx)
            assert_error_quality(err, names=names, suggests=suggestions, ctx=ctx)
            assert_tree_unchanged(before, ctx, fixture_rel=TESTS_PROJECT_REL)
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture(ctx)
        raise
    else:
        restore_extension_fixture(ctx)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_adopted_section_refusals_write_nothing():
    command = "CommonCommand.tests_E2ECiRefuseCmd"
    ctx = "refusals of an adopted section"
    try:
        _ext_seed_adopted_section("tests_E2ECiRefuseCmd")
        assert_ok(call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": ADOPTED_SUBSYSTEM,
                                           "content": [{"op": "add", "metadata": "Catalog.Catalog"}]}),
                  "add the adopted catalog to the adopted subsystem")
        wait_for_project_ready()
        text = _ext_poll(ADOPTED_SECTION, lambda t: OPEN_LIST in t and command in t,
                         "the catalog's and the own command in the adopted section")
        assert _origins(text).get(OPEN_LIST) == "base", "a command of an adopted object is marked as the base's"
        before = tree_snapshot(fixture_rel=TESTS_PROJECT_REL)

        err = assert_error(call("modify_metadata", {
            "projectName": TESTS_PROJECT, "fqn": ADOPTED_SECTION,
            "commands": [{"command": OPEN_LIST, "visible": False}]}), "a base command in an adopted section")
        assert_error_quality(err, names=["Catalog.Catalog", "adopted from the base"],
                             suggests=["own commands in this section"], ctx="base command refused")

        err = assert_error(call("modify_metadata", {
            "projectName": TESTS_PROJECT, "fqn": ADOPTED_SECTION,
            "commands": [{"command": command, "after": OPEN_LIST}]}), "an order in an adopted section")
        assert_error_quality(err, names=["after", ADOPTED_SECTION], suggests=["'visible', 'roles' or 'group'"],
                             ctx="order refused")
        assert_tree_unchanged(before, "a refused extension write must not touch the disk",
                              fixture_rel=TESTS_PROJECT_REL)
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture(ctx)
        raise
    else:
        restore_extension_fixture(ctx)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_own_subsystem_under_an_adopted_parent():
    command = "CommonCommand.tests_E2ECiChildCmd"
    child = "tests_E2ECiChild"
    section = "Subsystem.Subsystem.Subsystem.%s.CommandInterface" % child
    ctx = "own subsystem under an adopted parent"
    try:
        assert_ok(call("adopt_metadata_object", {"projectName": PROJECT, "fqn": ADOPTED_SUBSYSTEM}),
                  "adopt the base subsystem into the extension")
        wait_for_project_ready()
        assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT,
                                           "fqn": "Subsystem.Subsystem.Subsystem." + child}),
                  "create the extension's own subsystem under the adopted one")
        assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT, "fqn": command}),
                  "seed a common command the extension owns")
        wait_for_project_ready()
        assert_ok(call("modify_metadata", {"projectName": TESTS_PROJECT,
                                           "fqn": "Subsystem.Subsystem.Subsystem." + child,
                                           "content": [{"op": "add", "metadata": command}]}),
                  "add the command to the own child subsystem")
        wait_for_project_ready()
        _ext_poll(section, lambda t: command in t, "the command in the child's section")
        w = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": section,
                                     "commands": [{"command": command, "visible": False}]})
        assert_ok(w, "hide the command in the child's section")
        s = _structured(w, "own child write")
        assert s.get("persisted") is True and s.get("extensionState") is None, s
        poll_disk_contains_all("src/Subsystems/Subsystem/Subsystems/%s/CommandInterface.cmi" % child,
                               ["<command>%s</command>" % command],
                               ctx="the settings land in the child's own .cmi", fixture_rel=TESTS_PROJECT_REL)
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture(ctx)
        raise
    else:
        restore_extension_fixture(ctx)


# Closing #1049: real membership and order, independently verified in stored XML and derived reads.
MAIN_CMI = "src/Configuration/MainSectionCommandInterface.cmi"
TOOLS = "ActionsPanelTools"


def _ext_modify(commands, fqn=MAIN_SECTION):
    return call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": fqn, "commands": commands})


def _cmi_commands(text, kind, group):
    """Exact command sequence from one stored placement/order fragment of the named group."""
    root = ET.fromstring(text)
    fragments = root.findall("./commands%s/%sFragments" % (kind, kind.lower()))
    matches = [f for f in fragments if f.findtext("group") == group]
    assert len(matches) <= 1, "duplicate %s fragments for %s: %s" % (kind, group, text)
    return [] if not matches else [c.text for c in matches[0].findall("commands")]


def _cmi_visibility(text, command):
    """Read the command's stored override; EMF omits false boolean defaults, never the visible child."""
    fragments = ET.fromstring(text).findall("./commandsVisibility/visibilityFragments")
    matches = [f for f in fragments if f.findtext("command") == command]
    assert len(matches) <= 1, "duplicate visibility fragments for %s: %s" % (command, text)
    if not matches or matches[0].find("visible") is None:
        return None
    visible = matches[0].find("visible")
    common = visible.findtext("common", "false")
    assert common in ("true", "false"), text
    roles = {}
    for override in visible.findall("for"):
        role, value = override.findtext("role"), override.findtext("value", "false")
        assert role and role not in roles and value in ("true", "false"), text
        roles[role] = value == "true"
    return common == "true", roles


def _ext_seed_own_section(name, command_names):
    subsystem = "Subsystem." + name
    assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT, "fqn": subsystem}), "seed own subsystem")
    mdo = "src/Subsystems/%s/%s.mdo" % (name, name)
    poll_disk_contains_all(mdo, ["<name>%s</name>" % name], fixture_rel=TESTS_PROJECT_REL,
                           ctx="the new subsystem is exported")
    # EDT omits the default (true) from the .mdo; the subsystem is included unless it says false.
    stored = read_fixture_file(TESTS_PROJECT_REL, mdo)
    assert "<includeInCommandInterface>false</includeInCommandInterface>" not in stored, stored
    commands = ["CommonCommand." + name for name in command_names]
    for command in commands:
        assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT, "fqn": command}), "seed own command")
    assert_ok(call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": subsystem,
                                      "content": [{"op": "add", "metadata": c} for c in commands]}),
              "put own commands in the own section")
    section = subsystem + ".CommandInterface"
    text = _ext_poll(section, lambda t: all(_row(_groups(t), c) is not None for c in commands),
                     "both own content commands in the included section")
    return section, commands, text


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_orders_own_commands_of_an_extension_own_subsystem():
    ctx = "own extension command order"
    name = "tests_E2ECiOrder"
    try:
        section, commands, text = _ext_seed_own_section(name, [name + "A", name + "B"])
        if any(c not in _commands_of(_groups(text), TOOLS) for c in commands):
            assert_ok(_ext_modify([{"command": c, "group": TOOLS} for c in commands], section),
                      "put both commands in ActionsPanelTools")
            text = _ext_poll(section, lambda t: all(c in _commands_of(_groups(t), TOOLS) for c in commands),
                             "both commands in ActionsPanelTools")
        initial = [c for c in _commands_of(_groups(text), TOOLS) if c in commands]
        assert len(initial) == 2 and len(set(initial)) == 2, initial
        a, b = initial  # Before/after each changes the independently observed initial order.
        path = "src/Subsystems/%s/CommandInterface.cmi" % name
        for key, expected in [("before", [b, a]), ("after", [a, b])]:
            result = _ext_modify([{"command": b, key: a}], section)
            assert_ok(result, "order own commands with " + key)
            body = _structured(result, key)
            assert body.get("persisted") is True and body["commands"]["order"] == 1, body
            disk = poll_disk_contains_all(path, ["<commandsOrder>", "<orderFragments>",
                                                "<group>ActionsPanelTools</group>"],
                                          fixture_rel=TESTS_PROJECT_REL, ctx=key,
                                          check=lambda t: _cmi_commands(t, "Order", TOOLS) == expected)
            assert _cmi_commands(disk, "Order", TOOLS) == expected, disk
            assert body["stored"]["order"][TOOLS] == expected, body
            text = _ext_poll(section, lambda t: _commands_of(_groups(t), TOOLS) == expected,
                             "read-back ordered " + key)
            assert _commands_of(_groups(text), TOOLS) == expected, text
        before = tree_snapshot(fixture_rel=TESTS_PROJECT_REL)
        again = _ext_modify([{"command": b, "after": a}], section)
        assert_ok(again, "repeat own order")
        body = _structured(again, "repeat own order")
        assert body.get("action") == "unchanged" and body.get("persisted") is False, body
        assert_tree_unchanged(before, "repeated own order", fixture_rel=TESTS_PROJECT_REL)
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture(ctx)
        raise
    else:
        restore_extension_fixture(ctx)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_adds_an_own_command_to_the_extension_main_section():
    ctx = "own command added to extension main section"
    try:
        _, commands, _ = _ext_seed_own_section("tests_E2ECiAddSection", ["tests_E2ECiAddMain"])
        command = commands[0]
        before_text = _ext_poll(MAIN_SECTION, lambda t: _row(_groups(t), command) is None,
                                "own command absent from the main section before add")
        assert _row(_groups(before_text), command) is None, before_text
        added = _ext_modify([{"command": command, "mainSection": "add"}])
        assert_ok(added, "add own command to extension main section")
        body = _structured(added, "main add")
        assert body.get("persisted") is True and body.get("extensionState") == "Extended", body
        assert body["commands"]["mainSection"] == 1, body
        disk = poll_disk_contains_all(MAIN_CMI, ["<commandsPlacement>", "<placementFragments>"],
                                      fixture_rel=TESTS_PROJECT_REL, ctx="main add placement",
                                      check=lambda t: command in _cmi_commands(t, "Placement", TOOLS))
        assert _cmi_commands(disk, "Placement", TOOLS) == [command], disk
        poll_disk_contains_all("src/Configuration/Configuration.mdo",
                               ["<mainSectionCommandInterface>Extended</mainSectionCommandInterface>"],
                               fixture_rel=TESTS_PROJECT_REL, ctx="root main section Extended")
        assert body["stored"]["commands"][command]["group"] == TOOLS, body
        text = _ext_poll(MAIN_SECTION, lambda t: command in _commands_of(_groups(t), TOOLS), "added main command")
        assert _origins(text).get(command) == "extension", text
        assert "main-section placement" in _row(_groups(text), command)[3], text
        before = tree_snapshot(fixture_rel=TESTS_PROJECT_REL)
        again = _ext_modify([{"command": command, "mainSection": "add"}])
        assert_ok(again, "repeat main add")
        same = _structured(again, "repeat main add")
        assert same.get("action") == "unchanged" and same.get("persisted") is False, same
        assert same["commands"]["mainSection"] == 0 and same.get("unchanged") == [command], same
        assert_tree_unchanged(before, "repeated main add", fixture_rel=TESTS_PROJECT_REL)
        removed = _ext_modify([{"command": command, "mainSection": "remove"}])
        assert_ok(removed, "remove own command from main section")
        body = _structured(removed, "main remove")
        assert body.get("persisted") is True and body["commands"]["mainSection"] == 1, body
        poll_disk_contains_all(MAIN_CMI, [], fixture_rel=TESTS_PROJECT_REL, ctx="removed from main cmi",
                               check=lambda t: command not in t)
        _ext_poll(MAIN_SECTION, lambda t: _row(_groups(t), command) is None, "main command removed")

        # Combined add+group+visibility, then moving BACK to default must retain membership.
        combined = _ext_modify([{"command": command, "mainSection": "add", "group": "NavigationPanelOrdinary",
                                "visible": False}])
        assert_ok(combined, "combined main add")
        body = _structured(combined, "combined main add")
        assert body.get("persisted") is True and body["stored"]["commands"][command]["visible"]["common"] is False, body
        # AdjustableBoolean.common defaults to false: <visible/> stores the same value as explicit false.
        disk = read_fixture_file(TESTS_PROJECT_REL, MAIN_CMI)
        assert _cmi_commands(disk, "Placement", "NavigationPanelOrdinary") == [command], disk
        assert _cmi_visibility(disk, command) == (False, {}), disk
        _ext_poll(MAIN_SECTION, lambda t: command in _commands_of(_groups(t), "NavigationPanelOrdinary")
                  and (_row(_groups(t), command) or ("", ""))[1] == "no", "combined add read-back")
        assert_ok(_ext_modify([{"command": command, "group": TOOLS}]), "return added command to its default group")
        poll_disk_contains_all(MAIN_CMI, ["<placementFragments>"], fixture_rel=TESTS_PROJECT_REL,
                               ctx="default group retains explicit membership",
                               check=lambda t: command in _cmi_commands(t, "Placement", TOOLS))
        _ext_poll(MAIN_SECTION, lambda t: command in _commands_of(_groups(t), TOOLS)
                  and (_row(_groups(t), command) or ("", ""))[1] == "no", "default group read-back")
        # Remove must clear the visibility override as well as placement, after the combined add.
        assert_ok(_ext_modify([{"command": command, "mainSection": "remove"}]), "remove hidden main command")
        disk = read_fixture_file(TESTS_PROJECT_REL, MAIN_CMI)
        assert command not in disk, disk
        _ext_poll(MAIN_SECTION, lambda t: _row(_groups(t), command) is None, "hidden main command removed")
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture(ctx)
        raise
    else:
        restore_extension_fixture(ctx)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_regroups_an_own_command_in_the_extension_main_section():
    command = "CommonCommand.tests_E2ECiRegroupMain"
    ctx = "regroup automatically listed extension command"
    try:
        assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT, "fqn": command}), "seed own command")
        before = _ext_poll(MAIN_SECTION, lambda t: command in _commands_of(_groups(t), TOOLS),
                           "own command initially in default tools group")
        assert command not in _commands_of(_groups(before), "NavigationPanelOrdinary"), before
        result = _ext_modify([{"command": command, "group": "NavigationPanelOrdinary"}])
        assert_ok(result, ctx)
        body = _structured(result, ctx)
        assert body.get("persisted") is True and body["commands"]["placement"] == 1, body
        poll_disk_contains_all(MAIN_CMI, ["<placementFragments>"], fixture_rel=TESTS_PROJECT_REL, ctx=ctx,
                               check=lambda t: command in _cmi_commands(t, "Placement", "NavigationPanelOrdinary"))
        _ext_poll(MAIN_SECTION, lambda t: command in _commands_of(_groups(t), "NavigationPanelOrdinary"), ctx)
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture(ctx)
        raise
    else:
        restore_extension_fixture(ctx)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_default_group_clears_an_unmanaged_default_placement():
    a, b = "CommonCommand.E2ECiDefaultA", "CommonCommand.E2ECiDefaultB"
    for command in (a, b):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": command}), "seed default-group command")
    added = _modify([{"command": a, "mainSection": "add", "visible": False}], MAIN_SECTION)
    assert_ok(added, "store a default-group placement in the managed main section")
    disk = read_fixture_file(PROJECT_REL, MAIN_CMI)
    assert a in _cmi_commands(disk, "Placement", TOOLS), disk
    assert _cmi_visibility(disk, a) == (False, {}), disk
    _ext_poll(MAIN_SECTION, lambda t: a in _commands_of(_groups(t), TOOLS),
              "managed default placement read-back", project=PROJECT)
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "Subsystem.Subsystem",
                                      "properties": [{"name": "includeInCommandInterface", "value": False}]}),
              "switch to automatic main-section membership while retaining the placement")
    text = _ext_poll(MAIN_SECTION, lambda t: all(c in _commands_of(_groups(t), TOOLS) for c in (a, b)),
                     "unmanaged default placement before restoration", project=PROJECT)
    assert "main-section placement" in _row(_groups(text), a)[3], text
    assert _row(_groups(text), a)[1] == "no", text
    assert a in _cmi_commands(read_fixture_file(PROJECT_REL, MAIN_CMI), "Placement", TOOLS)

    before = tree_snapshot()
    error = assert_error(_modify([{"command": a, "group": TOOLS}, {"command": b, "before": a}], MAIN_SECTION),
                         "default restoration and dependent order refuse atomically")
    assert_error_quality(error, names=[a], suggests=["separate call", "get_metadata_details"])
    assert_tree_unchanged(before, "refused default restoration writes nothing")

    result = _modify([{"command": a, "group": TOOLS}], MAIN_SECTION)
    assert_ok(result, "clear stored placement even though the displayed default group is unchanged")
    body = _structured(result, "return to automatic placement")
    assert body.get("persisted") is True and body["commands"]["placement"] == 1, body
    stored = body["stored"]["commands"][a]
    assert stored["group"] == "default" and stored["visible"]["common"] is False, body
    disk = read_fixture_file(PROJECT_REL, MAIN_CMI)
    placements = ET.fromstring(disk).findall("./commandsPlacement/placementFragments/commands")
    assert a not in [node.text for node in placements], disk
    assert _cmi_visibility(disk, a) == (False, {}), disk
    text = _ext_poll(MAIN_SECTION, lambda t: (_row(_groups(t), a) is not None
                     and "main-section placement" not in _row(_groups(t), a)[3]),
                     "default placement marker removed", project=PROJECT)
    assert a in _commands_of(_groups(text), TOOLS) and _row(_groups(text), a)[1] == "no", text
    before = tree_snapshot()
    again = _modify([{"command": a, "group": TOOLS}], MAIN_SECTION)
    assert_ok(again, "repeat automatic default placement")
    same = _structured(again, "repeat default placement")
    assert same.get("action") == "unchanged" and same.get("persisted") is False, same
    assert_tree_unchanged(before, "repeating automatic placement writes nothing")

    natural = _commands_of(_groups(text), TOOLS)
    key = "after" if natural.index(b) < natural.index(a) else "before"
    expected = [c for c in natural if c != b]
    expected.insert(expected.index(a) + (key == "after"), b)
    ordered = _modify([{"command": b, key: a}], MAIN_SECTION)
    assert_ok(ordered, "order after default restoration and recomputation")
    assert _structured(ordered, "order after default restoration")["stored"]["order"][TOOLS] == expected, ordered
    disk = read_fixture_file(PROJECT_REL, MAIN_CMI)
    assert _cmi_commands(disk, "Order", TOOLS) == expected, disk
    text = _ext_poll(MAIN_SECTION, lambda t: _commands_of(_groups(t), TOOLS) == expected,
                     "order after default restoration read-back", project=PROJECT)
    assert _commands_of(_groups(text), TOOLS) == expected, text


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_adds_a_command_to_the_configuration_main_section():
    command = "CommonCommand.E2ECiAddMain"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": command}), "seed configuration command")
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "Subsystem.Subsystem",
                                      "content": [{"op": "add", "metadata": command}]}), "include command in subsystem")
    _poll_section(lambda g: _row(g, command) is not None, "command in included configuration subsystem")
    before = _read([MAIN_SECTION])
    assert _row(_groups(before), command) is None, before
    added = _modify([{"command": command, "mainSection": "add"}], MAIN_SECTION)
    assert_ok(added, "configuration main add")
    body = _structured(added, "configuration main add")
    assert body.get("persisted") is True and body["commands"]["mainSection"] == 1, body
    poll_disk_contains_all(MAIN_CMI, ["<commandsPlacement>", "<placementFragments>"], ctx="configuration main add",
                           check=lambda t: command in _cmi_commands(t, "Placement", TOOLS))
    text = _ext_poll(MAIN_SECTION, lambda t: command in _commands_of(_groups(t), TOOLS),
                     "configuration main add read-back", project=PROJECT)
    assert command in _commands_of(_groups(text), TOOLS), text
    removed = _modify([{"command": command, "mainSection": "remove"}], MAIN_SECTION)
    assert_ok(removed, "configuration main remove")
    body = _structured(removed, "configuration main remove")
    assert body.get("persisted") is True and body["commands"]["mainSection"] == 1, body
    poll_disk_contains_all(MAIN_CMI, [], ctx="configuration removed from main cmi", check=lambda t: command not in t)
    text = _ext_poll(MAIN_SECTION, lambda t: _row(_groups(t), command) is None,
                     "configuration main remove read-back", project=PROJECT)
    assert _row(_groups(text), command) is None, text


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_interface_removal_defers_dependent_edits_until_a_separate_call():
    a, b = "CommonCommand.E2ECiRemovalA", "CommonCommand.E2ECiRemovalB"
    for command in (a, b):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": command}), "seed automatic command")
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "Subsystem.Subsystem",
                                      "properties": [{"name": "includeInCommandInterface", "value": False}]}),
              "use automatic main-section membership")
    _ext_poll(MAIN_SECTION, lambda t: all(c in _commands_of(_groups(t), TOOLS) for c in (a, b)),
              "automatic commands in the main section", project=PROJECT)
    assert_ok(_modify([{"command": a, "group": "NavigationPanelOrdinary"}], MAIN_SECTION), "store placement")
    disk = read_fixture_file(PROJECT_REL, MAIN_CMI)
    assert a in _cmi_commands(disk, "Placement", "NavigationPanelOrdinary"), disk
    before_text = _ext_poll(MAIN_SECTION, lambda t: a in _commands_of(_groups(t), "NavigationPanelOrdinary"),
                            "placed command before refusal", project=PROJECT)
    for dependent in ({"command": b, "before": a}, {"command": a, "visible": False}):
        before = tree_snapshot()
        error = assert_error(_modify([{"command": a, "mainSection": "remove"}, dependent], MAIN_SECTION),
                             "removal and dependent edit refuse atomically")
        assert_error_quality(error, names=[a], suggests=["separate call", "get_metadata_details"])
        assert_tree_unchanged(before, "dependent batch writes nothing")
        assert _groups(_read([MAIN_SECTION])) == _groups(before_text), "refusal changed the computed section"

    removed = _modify([{"command": a, "mainSection": "remove"}], MAIN_SECTION)
    assert_ok(removed, "remove placement separately")
    assert _structured(removed, "separate removal").get("persisted") is True, removed
    assert a not in read_fixture_file(PROJECT_REL, MAIN_CMI), "removal left a stored override"
    text = _ext_poll(MAIN_SECTION, lambda t: a in _commands_of(_groups(t), TOOLS),
                     "automatic membership recomputed after removal", project=PROJECT)
    natural = _commands_of(_groups(text), TOOLS)
    key = "after" if natural.index(b) < natural.index(a) else "before"
    expected = [c for c in natural if c != b]
    expected.insert(expected.index(a) + (key == "after"), b)
    result = _modify([{"command": b, key: a}], MAIN_SECTION)
    assert_ok(result, "apply ordering in a separate call after recomputation")
    body = _structured(result, "separate ordering")
    assert body.get("persisted") is True and body["stored"]["order"][TOOLS] == expected, body
    disk = read_fixture_file(PROJECT_REL, MAIN_CMI)
    assert _cmi_commands(disk, "Order", TOOLS) == expected, disk
    text = _ext_poll(MAIN_SECTION, lambda t: _commands_of(_groups(t), TOOLS) == expected,
                     "separate ordering read-back", project=PROJECT)
    assert _commands_of(_groups(text), TOOLS) == expected, text
