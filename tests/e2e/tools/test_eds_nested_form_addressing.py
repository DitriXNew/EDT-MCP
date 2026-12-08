"""
e2e tests for the forms of an external data source Table / Cube / DimensionTable addressed by the
existing form tools (issue #1149, a follow-up of #1130): get_metadata_details, create_metadata,
modify_metadata and delete_metadata on the form and on its members, and write_module_source /
read_module_source / list_modules on the form module.

Addresses: ExternalDataSource.E.Table.T.Form.F, ExternalDataSource.E.Cube.C.Form.F and
ExternalDataSource.E.Cube.C.DimensionTable.DT.Form.F. The layout on disk is pinned by the tests:
<owner dir>/Forms/<F>/Form.form (Module.bsl beside it), where the owner dir is
src/ExternalDataSources/E/Tables/T, .../Cubes/C or .../Cubes/C/DimensionTables/DT. A wrong layout fails
with the Form.form files EDT really wrote.

The data source and its owners are created here through create_metadata; no file is added to a
fixture directory. reset: kind="write-metadata". Every test name carries "eds_nested_form".
"""

import os
import time

from harness import (
    PROJECT,
    PROJECT_DIR,
    _fail,
    assert_contains,
    assert_error,
    assert_error_quality,
    assert_not_contains,
    assert_ok,
    assert_tree_unchanged,
    call,
    e2e_test,
    poll_disk_contains_all,
    poll_disk_lacks,
    poll_disk_path_gone,
    read_disk,
    tree_snapshot,
    wait_for_project_ready,
)

SOURCE = "E2E1149Src"
EDS = "ExternalDataSource." + SOURCE
TABLE = EDS + ".Table.T"
CUBE = EDS + ".Cube.C"
DIM = CUBE + ".DimensionTable.DT"
ROOT = "src/ExternalDataSources/" + SOURCE
TABLE_DIR = ROOT + "/Tables/T"
CUBE_DIR = ROOT + "/Cubes/C"
DIM_DIR = CUBE_DIR + "/DimensionTables/DT"

TF = TABLE + ".Form.TF"
CF = CUBE + ".Form.CF"
DF = DIM + ".Form.DF"
TF_FILE = TABLE_DIR + "/Forms/TF/Form.form"
CF_FILE = CUBE_DIR + "/Forms/CF/Form.form"
DF_FILE = DIM_DIR + "/Forms/DF/Form.form"

# (form fqn, expected Form.form path) of the three owner kinds
FORMS = ((TF, TF_FILE), (CF, CF_FILE), (DF, DF_FILE))

RU_EDS = ("\u0412\u043d\u0435\u0448\u043d\u0438\u0439"
          "\u0418\u0441\u0442\u043e\u0447\u043d\u0438\u043a"
          "\u0414\u0430\u043d\u043d\u044b\u0445")
RU_TABLE = "\u0422\u0430\u0431\u043b\u0438\u0446\u0430"
RU_FORM = "\u0424\u043e\u0440\u043c\u0430"


def _create(fqn, properties=None, **options):
    assert wait_for_project_ready(), "EDT must finish indexing before create"
    args = {"projectName": PROJECT, "fqn": fqn}
    if properties:
        args["properties"] = properties
    args.update(options)
    return call("create_metadata", args)


def _modify(fqn, properties):
    assert wait_for_project_ready(), "EDT must finish indexing before modify"
    return call("modify_metadata", {"projectName": PROJECT, "fqn": fqn, "properties": properties})


def _delete(fqn, confirm):
    assert wait_for_project_ready(), "EDT must finish indexing before delete"
    return call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": confirm})


def _details(fqn, assignable=False):
    args = {"projectName": PROJECT, "objectFqns": [fqn]}
    if assignable:
        args["assignable"] = True
    return call("get_metadata_details", args)


def _seed(*forms):
    """The data source, its Table T, Cube C and DimensionTable DT, then the requested forms of
    TF (LIST), CF (LIST) and DF (OBJECT with generated content)."""
    assert_ok(_create(EDS), "create the data source")
    for owner in (TABLE, CUBE, DIM):
        assert_ok(_create(owner), "create " + owner)
    for fqn in forms:
        if fqn == DF:
            r = _create(fqn, formType="OBJECT", generateContent=True)
        else:
            r = _create(fqn, formType="LIST")
        assert_ok(r, "create the form " + fqn)


def _form_files(name):
    """Every Form.form of a form called `name` below the data source's directory."""
    found = []
    for folder, _dirs, files in os.walk(os.path.join(PROJECT_DIR, *ROOT.split("/"))):
        if "Form.form" in files and os.path.basename(folder) == name:
            rel = os.path.relpath(os.path.join(folder, "Form.form"), PROJECT_DIR)
            found.append(rel.replace(os.sep, "/"))
    return found


def _pin_layout(name, expected, timeout=30):
    """The form's Form.form is at exactly `expected`; on a different layout, report what EDT wrote."""
    deadline = time.time() + timeout
    while True:
        found = _form_files(name)
        if found:
            if found != [expected]:
                _fail("form %s: expected exactly %s on disk, EDT wrote %s" % (name, expected, found))
            return read_disk(expected)
        if time.time() >= deadline:
            _fail("no Form.form of form %s below %s" % (name, ROOT))
        time.sleep(0.5)


def _tree_hash():
    return tree_snapshot()


# ------------------------------------------------------------
# Read
# ------------------------------------------------------------

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_eds_nested_form_details_structure():
    _seed(TF, CF, DF)
    for fqn, expected in FORMS:
        _pin_layout(fqn.rsplit(".", 1)[1], expected)
        r = _details(fqn)
        assert_ok(r, "details of " + fqn)
        assert_contains(r.text, fqn, "the heading carries the canonical form address")
        assert_not_contains(r.text, "not found", "the form must resolve: " + fqn)
    # The generated OBJECT form of the dimension table has content: items and attributes sections.
    text = _details(DF).text
    assert "Attribute" in text or "attribute" in text, "the generated form lists its attributes: " + text[:800]
    # Russian tokens read the same form.
    ru = RU_EDS + "." + SOURCE + "." + RU_TABLE + ".T." + RU_FORM + ".TF"
    r = _details(ru)
    assert_ok(r, "details through Russian tokens")
    assert_contains(r.text, TF, "the Russian address echoes the canonical heading")


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_eds_nested_form_details_assignable():
    _seed(TF, DF)
    for fqn in (TF, DF):
        r = _details(fqn, assignable=True)
        assert_ok(r, "assignable view of the form root " + fqn)
        assert_contains(r.text, "title", "the form root lists its assignable properties")
    assert_ok(_create(TF + ".Attribute.AsgAttr"), "create an attribute to read as assignable")
    poll_disk_contains_all(TF_FILE, ["AsgAttr"], ctx="the attribute reaches Form.form")
    r = _details(TF + ".Attribute.AsgAttr", assignable=True)
    assert_ok(r, "assignable view of a nested form attribute")
    # A form attribute's type is the `valueType` feature (modify_metadata also takes the alias `type`).
    assert_contains(r.text, "valueType", "the attribute lists its assignable value type")


# ------------------------------------------------------------
# Members: attribute, element, command
# ------------------------------------------------------------

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_eds_nested_form_attribute_lifecycle():
    _seed(TF, DF)
    for form, form_file in ((TF, TF_FILE), (DF, DF_FILE)):
        attr = form + ".Attribute.E2EAttr"
        # The tool's protocol: a form attribute is created without a type, and modify_metadata selects
        # one (a typed create is refused by design, as on a top-level form).
        assert_ok(_create(attr), "create the attribute on " + form)
        _pin_layout(form.rsplit(".", 1)[1], form_file)
        poll_disk_contains_all(form_file, ["<name>E2EAttr</name>"], ctx="the attribute is in Form.form")
        assert_contains(_details(form).text, "E2EAttr", "the attribute is read back from the form")

        r = _modify(attr, [{"name": "type", "value": {"types": [{"kind": "String", "length": 10}]}}])
        assert_ok(r, "set the attribute's value type")
        poll_disk_contains_all(form_file, ["<types>String</types>"], ctx="the value type reaches Form.form")

        r = _modify(attr, [{"name": "title", "value": "E2E attribute title", "language": "en"}])
        assert_ok(r, "modify the attribute title")
        poll_disk_contains_all(form_file, ["E2E attribute title"], ctx="the title reaches Form.form")

        preview = _delete(attr, False)
        assert_ok(preview, "delete preview")
        assert "E2EAttr" in read_disk(form_file), "a preview deletes nothing"
        assert_ok(_delete(attr, True), "confirm the attribute delete")
        poll_disk_lacks(form_file, "<name>E2EAttr</name>", ctx="the attribute is gone from Form.form")
        assert_not_contains(_details(form).text, "E2EAttr", "the attribute is gone from the details")


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_eds_nested_form_element_and_command():
    _seed(TF)
    deco = TF + ".Decoration.E2EDeco"
    assert_ok(_create(deco), "create a decoration on the nested form")
    poll_disk_contains_all(TF_FILE, ["<name>E2EDeco</name>"], ctx="the decoration is in Form.form")
    assert_ok(_modify(deco, [{"name": "type", "value": "Picture"}]), "modify the decoration type")
    poll_disk_contains_all(TF_FILE, ['xsi:type="form:PictureDecorationExtInfo"'], ctx="the type change reaches disk")

    cmd = TF + ".Command.E2ECmd"
    assert_ok(_create(cmd), "create a form command")
    button = TF + ".Button.E2EBtn"
    assert_ok(_create(button, [{"name": "command", "value": "Form.Command.E2ECmd"}]),
              "create a button bound to the command")
    xml = poll_disk_contains_all(TF_FILE, ["<name>E2EBtn</name>", "<name>E2ECmd</name>"],
                                 ctx="the command and its button are in Form.form")
    assert "<commandName>Form.Command.E2ECmd</commandName>" in xml, "the button stores the form command"
    assert_ok(_modify(button, [{"name": "title", "value": "E2E button", "language": "en"}]),
              "modify the button title")
    poll_disk_contains_all(TF_FILE, ["E2E button"], ctx="the button title reaches Form.form")

    for fqn, name in ((button, "E2EBtn"), (cmd, "E2ECmd"), (deco, "E2EDeco")):
        assert_ok(_delete(fqn, True), "delete " + fqn)
        poll_disk_lacks(TF_FILE, "<name>%s</name>" % name, ctx=name + " is gone from Form.form")


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_eds_nested_form_button_command_full_fqn():
    """#1161: a Button's `command` given as the full FQN of the nested form's OWN command binds like
    Form.Command.C; the full FQN of another form is refused and writes nothing."""
    _seed(TF)
    cmd = TF + ".Command.E2ECmd"
    assert_ok(_create(cmd), "create a form command")
    own = _create(TF + ".Button.E2EOwn", [{"name": "command", "value": cmd}])
    assert_ok(own, "a button bound by the full FQN of the form's own command")
    xml = poll_disk_contains_all(TF_FILE, ["<name>E2EOwn</name>"], ctx="the button is in Form.form")
    assert "<commandName>Form.Command.E2ECmd</commandName>" in xml, \
        "the full FQN is stored exactly like Form.Command.E2ECmd"
    ru = RU_EDS + "." + SOURCE + "." + RU_TABLE + ".T." + RU_FORM + ".TF.Command.E2ECmd"
    assert_ok(_create(TF + ".Button.E2ERu", [{"name": "command", "value": ru}]),
              "a button bound by the Russian-token FQN of the form's own command")
    xml = poll_disk_contains_all(TF_FILE, ["<name>E2ERu</name>"], ctx="the Russian-token button is in Form.form")
    ru_btn = xml.split("<name>E2ERu</name>", 1)[1].split("</items>", 1)[0]
    assert "<commandName>Form.Command.E2ECmd</commandName>" in ru_btn, \
        "the Russian-token FQN is stored as Form.Command.E2ECmd: %r" % ru_btn[:400]
    before = _tree_hash()
    for foreign in (TABLE + ".Form.Other.Command.E2ECmd",
                    EDS + ".Table.T2.Form.TF.Command.E2ECmd",
                    CUBE + ".Form.TF.Command.E2ECmd"):
        e = assert_error(_create(TF + ".Button.E2EForeign", [{"name": "command", "value": foreign}]),
                         "the command FQN of another form %s must be refused" % foreign)
        assert_error_quality(e, names=[foreign[:-len(".Command.E2ECmd")], "not the form being edited"],
                             ctx="foreign command FQN " + foreign)
        assert_tree_unchanged(before, ctx="the refused %s must write nothing" % foreign)


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_eds_nested_form_handler_writes_module():
    """As on a top-level form, a handler binds the procedure name in Form.form and writes no BSL; the
    procedure is then written into the nested form's module, which the module tools read back."""
    _seed(TF, CF, DF)
    for form, form_dir, owner in ((TF, TABLE_DIR, TABLE), (CF, CUBE_DIR, CUBE), (DF, DIM_DIR, DIM)):
        name = form.rsplit(".", 1)[1]
        r = _create(form + ".Handler.OnOpen", [{"name": "procedure", "value": "E2EOnOpen"}])
        assert_ok(r, "bind OnOpen on " + form)
        assert r.structured.get("action") == "created", "must report created: %r" % (r.structured,)
        poll_disk_contains_all("%s/Forms/%s/Form.form" % (form_dir, name), ["E2EOnOpen"],
                               ctx="the handler binding is in Form.form")
        module = "%s/Forms/%s/Module.bsl" % (form_dir, name)
        w = call("write_module_source", {"projectName": PROJECT, "objectName": owner,
                                         "moduleType": "FormModule", "formName": name, "mode": "replace",
                                         "source": "&AtClient\nProcedure E2EOnOpen(Cancel)\nEndProcedure\n",
                                         "awaitMarkers": False, "rejectOnNewMarkers": "none"})
        assert_ok(w, "write the handler procedure into the form module of " + owner)
        poll_disk_contains_all(module, ["E2EOnOpen"], ctx="the handler procedure is in the form module")
        rel = module[len("src/"):]
        read = call("read_module_source", {"projectName": PROJECT, "modulePath": rel})
        assert_ok(read, "read_module_source of the nested form module")
        assert_contains(read.text, "E2EOnOpen", "read_module_source returns the handler")
        structure = call("get_module_structure", {"projectName": PROJECT, "modulePath": rel})
        assert_ok(structure, "get_module_structure of the nested form module")
        assert_contains(structure.text, "E2EOnOpen", "get_module_structure lists the handler")


# ------------------------------------------------------------
# Form module: write_module_source and list_modules
# ------------------------------------------------------------

@e2e_test(tool="write_module_source", kind="write-metadata")
def test_eds_nested_form_module_write():
    _seed(TF, CF, DF)
    for form, form_dir, owner in ((TF, TABLE_DIR, TABLE), (CF, CUBE_DIR, CUBE), (DF, DIM_DIR, DIM)):
        name = form.rsplit(".", 1)[1]
        module = "%s/Forms/%s/Module.bsl" % (form_dir, name)
        source = "Procedure E2EWrite_%s()\nEndProcedure\n" % name
        r = call("write_module_source", {"projectName": PROJECT, "objectName": owner,
                                         "moduleType": "FormModule", "formName": name,
                                         "mode": "replace", "source": source,
                                         "awaitMarkers": False, "rejectOnNewMarkers": "none"})
        assert_ok(r, "write the form module by objectName+formName of " + owner)
        poll_disk_contains_all(module, ["E2EWrite_" + name], ctx="the module is written at " + module)
        # the same module by its path
        source2 = "Procedure E2EPath_%s()\nEndProcedure\n" % name
        # The module exists now, so a full replace follows the lost-update protocol: expectedSource is
        # the content last written.
        r = call("write_module_source", {"projectName": PROJECT, "modulePath": module[len("src/"):],
                                         "mode": "replace", "source": source2, "expectedSource": source,
                                         "awaitMarkers": False, "rejectOnNewMarkers": "none"})
        assert_ok(r, "write the form module by modulePath")
        poll_disk_contains_all(module, ["E2EPath_" + name], ctx="the path write reached the same file")

    listing = call("list_modules", {"projectName": PROJECT, "nameFilter": "ExternalDataSources"})
    assert_ok(listing, "list_modules over the data source")
    for form, form_dir in ((TF, TABLE_DIR), (CF, CUBE_DIR), (DF, DIM_DIR)):
        name = form.rsplit(".", 1)[1]
        row = [line for line in listing.text.splitlines() if "Forms/%s/Module.bsl" % name in line]
        if len(row) != 1:
            _fail("expected one list_modules row for form %s: %r" % (name, listing.text[:1500]))
        assert_contains(row[0], "FormModule", "a nested form module is a FormModule")
        assert_contains(row[0], form, "the row carries the full form address")
        assert "| Module |" not in row[0], "a nested form module must not be the Module of the source: " + row[0]


# ------------------------------------------------------------
# Delete the form
# ------------------------------------------------------------

@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_eds_nested_form_delete_form():
    _seed(TF, CF, DF)
    for form, form_dir, owner_mdo, name in ((CF, CUBE_DIR, CUBE_DIR + "/C.mdo", "CF"),
                                            (TF, TABLE_DIR, TABLE_DIR + "/T.mdo", "TF"),
                                            (DF, DIM_DIR, DIM_DIR + "/DT.mdo", "DF")):
        poll_disk_contains_all(owner_mdo, ["<name>%s</name>" % name], ctx="the owner registers " + name)
        assert_ok(_delete(form, False), "delete preview of " + form)
        assert os.path.exists(os.path.join(PROJECT_DIR, form_dir, "Forms", name, "Form.form")), \
            "a preview deletes nothing"
        assert_ok(_delete(form, True), "confirm the delete of " + form)
        poll_disk_lacks(owner_mdo, "<name>%s</name>" % name, ctx="the owner no longer registers " + name)
        poll_disk_path_gone("%s/Forms/%s" % (form_dir, name), ctx="the form folder of " + name)
        gone = _details(form)
        assert_ok(gone, "details of the deleted form answer in-band")
        assert_contains(gone.text, "## Errors", "the deleted form is a failure row")
        assert_contains(gone.text, "Form '%s' not found" % name, "the deleted form must not resolve")
        assert_not_contains(gone.text, "Form Structure", "the deleted form renders no structure")


# ------------------------------------------------------------
# Refusals leave the tree unchanged
# ------------------------------------------------------------

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_eds_nested_form_refusals_leave_tree_unchanged():
    _seed(TF)
    assert_ok(_create(TF + ".Attribute.Real"), "an attribute for the member cases")
    poll_disk_contains_all(TF_FILE, ["<name>Real</name>"], ctx="the attribute is on disk")
    before = _tree_hash()

    # get_metadata_details is a batch read: an address that resolves to nothing is a row of its
    # `## Errors` table in a successful result, for top-level and nested forms alike.
    details_cases = (
        (TABLE + ".Form.Nope", "Form 'Nope' not found"),
        (EDS + ".Table.Missing.Form.F", "Missing"),
        (EDS + ".Cube.Missing.DimensionTable.X.Form.F", "Missing"),
    )
    for fqn, reason in details_cases:
        r = _details(fqn)
        assert_ok(r, "details of the unknown %s answer in-band" % fqn)
        assert_contains(r.text, "## Errors", "the unknown %s is a failure row" % fqn)
        assert_contains(r.text, reason, "the failure row of %s names what is missing" % fqn)
        assert_contains(r.text.lower(), "not found", "the failure row of %s says not found" % fqn)
        assert_tree_unchanged(before, ctx="a read of %s must write nothing" % fqn)

    cases = (
        ("modify_metadata", {"fqn": TF + ".Attribute.Nope",
                             "properties": [{"name": "title", "value": "x", "language": "en"}]}, ["Nope"]),
        ("modify_metadata", {"fqn": TABLE + ".Form.Nope.Attribute.A",
                             "properties": [{"name": "title", "value": "x", "language": "en"}]}, ["Nope"]),
        ("delete_metadata", {"fqn": TF + ".Attribute.Nope", "confirm": True}, ["Nope"]),
        ("delete_metadata", {"fqn": TABLE + ".Form.Nope", "confirm": True}, ["Nope"]),
        ("create_metadata", {"fqn": TF + ".Fielld.X"}, ["Fielld"]),
        ("write_module_source", {"objectName": TABLE, "moduleType": "FormModule", "formName": "Nope",
                                 "mode": "replace", "source": "Procedure P()\nEndProcedure\n"}, ["Nope"]),
        ("write_module_source", {"objectName": TABLE, "moduleType": "ObjectModule",
                                 "mode": "replace", "source": "Procedure P()\nEndProcedure\n"},
         ["FormModule"]),
    )
    for tool, args, names in cases:
        full = dict(args, projectName=PROJECT)
        e = assert_error(call(tool, full), "%s %r must be refused" % (tool, args))
        assert_error_quality(e, names=names, ctx="%s %r" % (tool, args))
        assert_tree_unchanged(before, ctx="refused %s %r must write nothing" % (tool, args))


@e2e_test(tool="get_form_layout_snapshot", kind="write-metadata")
def test_eds_nested_form_unsupported_tools_are_refused_unchanged():
    _seed(TF)
    assert_ok(_create(TF + ".Attribute.Real"), "an attribute for the template case")
    poll_disk_contains_all(TF_FILE, ["<name>Real</name>"], ctx="the attribute is on disk")
    before = _tree_hash()
    # get_form_layout_snapshot cannot set isError: every refusal of it is a `success: false` YAML
    # body (see test_get_form_layout_snapshot.py), and the nested-form refusal uses that same shape.
    snap = call("get_form_layout_snapshot", {"projectName": PROJECT, "formPath": TF})
    assert "success: false" in (snap.text or "") and "success: true" not in (snap.text or ""), \
        "get_form_layout_snapshot on a nested form must fail: %r" % (snap.text or "")[:400]
    assert "not supported" in " ".join((snap.text or "").split()), \
        "the refusal names the unsupported nested form: %r" % (snap.text or "")[:400]
    assert_tree_unchanged(before, ctx="get_form_layout_snapshot refusal must write nothing")
    cases = (
        ("get_form_screenshot", {"formPath": TF}),
        ("template_content", {"method": "read", "fqn": TF + ".Attribute.Real"}),
    )
    for tool, args in cases:
        e = assert_error(call(tool, dict(args, projectName=PROJECT)), "%s on a nested form" % tool)
        assert_error_quality(e, suggests=["not supported"], ctx=tool + " names the unsupported nested form")
        assert_tree_unchanged(before, ctx="%s refusal must write nothing" % tool)


# ------------------------------------------------------------
# Top-level forms behave as before
# ------------------------------------------------------------

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_eds_nested_form_top_level_unchanged():
    form = "Catalog.Catalog.Form.ItemForm"
    form_file = "src/Catalogs/Catalog/Forms/ItemForm/Form.form"
    r = _details(form)
    assert_ok(r, "details of a top-level form")
    assert_contains(r.text, form, "the heading is the form address")
    attr = form + ".Attribute.E2ETopAttr"
    assert_ok(_create(attr), "create an attribute on a top-level form")
    poll_disk_contains_all(form_file, ["<name>E2ETopAttr</name>"], ctx="the attribute is on disk")
    assert_contains(_details(form).text, "E2ETopAttr", "the attribute is read back")
    assert_ok(_delete(attr, True), "delete the attribute")
    poll_disk_lacks(form_file, "<name>E2ETopAttr</name>", ctx="the attribute is gone")
    # an unknown top-level form keeps its pre-#1149 refusal
    e = assert_error(call("modify_metadata", {"projectName": PROJECT,
                                              "fqn": "Catalog.Catalog.Form.NoSuchForm.Attribute.A",
                                              "properties": [{"name": "title", "value": "x", "language": "en"}]}),
                     "a missing top-level form")
    assert_error_quality(e, names=["NoSuchForm"], ctx="top-level missing form")
