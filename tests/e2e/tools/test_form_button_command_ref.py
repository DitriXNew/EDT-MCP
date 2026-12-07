"""Issue #1139: a Button's 'command' accepts the forms EDT itself writes.

'Form.Command.<Name>' (what lands in <commandName>) and the full form-command FQN of the SAME form
must bind exactly like the bare name; the FQN of another form is refused and changes nothing.
The Form.-prefixed standard-command spellings need a form with a table, which no fixture form has,
so they are covered by the FormElementWriterTest unit tests instead.
"""

from harness import (
    PROJECT,
    assert_contains,
    assert_error,
    assert_error_quality,
    assert_ok,
    assert_tree_unchanged,
    call,
    e2e_test,
    poll_disk_contains_all,
    read_disk,
    tree_snapshot,
    wait_for_project_ready,
)

_FORM_FQN = "Catalog.Catalog.Form.ItemForm"
_FORM_FILE = "src/Catalogs/Catalog/Forms/ItemForm/Form.form"


def _create(fqn, properties=None):
    args = {"projectName": PROJECT, "fqn": fqn}
    if properties:
        args["properties"] = properties
    result = call("create_metadata", args)
    wait_for_project_ready()
    return result


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_button_command_form_prefix_and_same_form_fqn_bind_like_bare_name():
    cmd = "RefRunCmd"
    assert_ok(_create(_FORM_FQN + ".Command." + cmd), "create the form command")
    for button, value in (("RefBtnBare", cmd),
                          ("RefBtnPrefix", "Form.Command." + cmd),
                          ("RefBtnFqn", "%s.Command.%s" % (_FORM_FQN, cmd))):
        result = _create("%s.Button.%s" % (_FORM_FQN, button), [{"name": "command", "value": value}])
        assert_ok(result, "create a button with command=%r" % value)

    xml = poll_disk_contains_all(
        _FORM_FILE, ["RefBtnBare", "RefBtnPrefix", "RefBtnFqn"],
        ctx="all three buttons must reach Form.form")
    # Every spelling must store the very same reference EDT writes for a designer-made button.
    assert xml.count("<commandName>Form.Command.%s</commandName>" % cmd) == 3, \
        "the bare, prefixed and FQN spellings must all store Form.Command.%s" % cmd


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_button_command_fqn_of_another_form_is_refused_and_changes_nothing():
    cmd = "RefOwnCmd"
    assert_ok(_create(_FORM_FQN + ".Command." + cmd), "create the form command")
    before = tree_snapshot()
    foreign = "Catalog.Catalog.Form.OtherForm.Command." + cmd
    result = _create(_FORM_FQN + ".Button.RefForeignBtn", [{"name": "command", "value": foreign}])
    err = assert_error(result, "a button bound to another form's command FQN")
    assert_error_quality(err, names=[foreign], suggests=["Form.Command."],
                         ctx="the refusal names the foreign address and the accepted format")
    assert_contains(err, cmd, "the refusal lists the form's own commands")
    assert_tree_unchanged(before, "a refused foreign-form command must not touch the tree")
    assert "RefForeignBtn" not in read_disk(_FORM_FILE), "no button may be created"


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_button_command_unknown_name_lists_form_commands_and_formats():
    cmd = "RefListedCmd"
    assert_ok(_create(_FORM_FQN + ".Command." + cmd), "create the form command")
    before = tree_snapshot()
    result = _create(_FORM_FQN + ".Button.RefMissingBtn",
                     [{"name": "command", "value": "Form.Command.NoSuchCmd_zz"}])
    err = assert_error(result, "a button bound to a missing command")
    assert_error_quality(err, names=["NoSuchCmd_zz", cmd],
                         suggests=["Accepted formats", "create it first"],
                         ctx="the refusal lists the form's commands and the accepted formats")
    assert_tree_unchanged(before, "a refused unknown command must not touch the tree")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_button_command_rebind_accepts_form_command_prefix():
    first, second = "RefRebindA", "RefRebindB"
    assert_ok(_create(_FORM_FQN + ".Command." + first), "create the first form command")
    assert_ok(_create(_FORM_FQN + ".Command." + second), "create the second form command")
    button = "RefRebindBtn"
    assert_ok(_create("%s.Button.%s" % (_FORM_FQN, button), [{"name": "command", "value": first}]),
              "create the button on the first command")
    poll_disk_contains_all(_FORM_FILE, [button], ctx="the button must reach Form.form")

    result = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "%s.Button.%s" % (_FORM_FQN, button),
        "properties": [{"name": "command", "value": "Form.Command." + second}]})
    assert_ok(result, "rebind the button with Form.Command.<Name>")
    wait_for_project_ready()
    assert_contains(str(result.structured), "Form.Command." + second,
                    "the success message echoes the stored command")
    xml = poll_disk_contains_all(
        _FORM_FILE, ["<commandName>Form.Command.%s</commandName>" % second],
        ctx="the rebound command must reach Form.form")
    assert xml.count("<commandName>Form.Command.%s</commandName>" % second) == 1


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_button_command_common_form_accepts_its_own_fqn():
    # A live CommonForm proves the own-address lookup on the real model (review of #1151).
    form_fqn = "CommonForm.Form"
    cmd = "RefCommonCmd"
    assert_ok(_create(form_fqn + ".Command." + cmd), "create the common form command")
    result = _create(form_fqn + ".Button.RefCommonBtn",
                     [{"name": "command", "value": "%s.Command.%s" % (form_fqn, cmd)}])
    assert_ok(result, "a common form's own command FQN must bind")
    xml = poll_disk_contains_all("src/CommonForms/Form/Form.form", ["RefCommonBtn"],
                                 ctx="the button must reach the common form's Form.form")
    assert "<commandName>Form.Command.%s</commandName>" % cmd in xml, \
        "the common form FQN must store Form.Command.%s" % cmd
