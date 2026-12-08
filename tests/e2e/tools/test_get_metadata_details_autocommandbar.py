"""get_metadata_details and the form AutoCommandBar visibility (issue #1136).

The platform never uses the bar's own visible/enabled (the file does not write them); the bar's OWNER (the
form, or a table) decides, as in EDT's form editor: commandBarLocation None hides it on the Taxi interface,
showCommandBar false on the 8.5 interface. The outline must call the bar hidden only then, and the assignable
view must derive visible from the owner and say the bar's own flags have no effect.
"""

from harness import (
    call, assert_ok, assert_contains, assert_not_contains, assert_no_diff, e2e_test,
    wait_for_project_ready, PROJECT,
)

FORM = "Catalog.Catalog.Form.ItemForm"
BAR = FORM + ".Group.FormCommandBar"


def _bar_lines(text):
    return [l for l in text.splitlines() if "type: AutoCommandBar" in l]


@e2e_test(tool="get_metadata_details", kind="read")
def test_form_outline_autocommandbar_is_shown_by_default():
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [FORM]})
    assert_ok(r, "form structure with an auto command bar")
    bar_lines = _bar_lines(r.text)
    assert bar_lines, "the fixture form must render its auto command bar: %s" % r.text[:1500]
    for line in bar_lines:
        assert_not_contains(line, "visible: false", "the fixture form does not hide its command bar")
    assert_no_diff("reading a form must not touch Form.form")


@e2e_test(tool="get_metadata_details", kind="read")
def test_assignable_autocommandbar_visible_follows_owner_and_note_says_flags_unused():
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [BAR], "assignable": True})
    assert_ok(r, "assignable schema of the auto command bar")
    assert_not_contains(r.text, "## Errors", "the auto command bar must resolve")
    assert_contains(r.text, "| visible | BOOLEAN | true |", "the owner does not hide the bar")
    assert_contains(r.text, "does not use the command bar's own visible/enabled", "the note")
    assert_contains(r.text, "commandBarLocation", "the note points at the owner's property")
    assert_no_diff("reading an assignable schema must not touch Form.form")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_autocommandbar_hidden_when_form_command_bar_location_is_none():
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": FORM,
        "properties": [{"name": "commandBarLocation", "value": "None"}]})
    assert_ok(r, "modify_metadata dispatches commandBarLocation to the form content root")
    wait_for_project_ready()

    d = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [FORM]})
    assert_ok(d, "form structure after commandBarLocation=None")
    bar_lines = _bar_lines(d.text)
    assert bar_lines, "the form must still render its auto command bar: %s" % d.text[:1500]
    assert any("visible: false" in line for line in bar_lines), (
        "the owner hides the bar, the outline must say so: %s" % bar_lines)

    a = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [BAR], "assignable": True})
    assert_ok(a, "assignable schema of the hidden auto command bar")
    assert_contains(a.text, "| visible | BOOLEAN | false |", "visible is derived from the owner")
