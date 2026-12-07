"""get_metadata_details must not report a form's AutoCommandBar as hidden (issue #1136).

The source file never writes <visible>/<enabled> for <autoCommandBar>; the EMF default (false) is not what
the platform applies, so the bar is shown. The outline must not say "visible: false" and the assignable view
must not list visible/enabled as false at the model default.
"""

from harness import (
    call, assert_ok, assert_contains, assert_not_contains, assert_no_diff, e2e_test, PROJECT,
)

FORM = "Catalog.Catalog.Form.ItemForm"
BAR = FORM + ".Group.FormCommandBar"


@e2e_test(tool="get_metadata_details", kind="read")
def test_form_outline_does_not_report_autocommandbar_as_hidden():
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [FORM]})
    assert_ok(r, "form structure with an auto command bar")
    bar_lines = [l for l in r.text.splitlines() if "type: AutoCommandBar" in l]
    assert bar_lines, "the fixture form must render its auto command bar: %s" % r.text[:1500]
    for line in bar_lines:
        assert_not_contains(line, "visible: false", "the platform shows the auto command bar")
    assert_no_diff("reading a form must not touch Form.form")


@e2e_test(tool="get_metadata_details", kind="read")
def test_assignable_autocommandbar_does_not_list_visibility_as_false_default():
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [BAR], "assignable": True})
    assert_ok(r, "assignable schema of the auto command bar")
    assert_not_contains(r.text, "## Errors", "the auto command bar must resolve")
    assert_contains(r.text, "| visible | BOOLEAN | true |", "the effective visibility is true")
    assert_contains(r.text, "| enabled | BOOLEAN | true |", "the effective enabled flag is true")
    assert_not_contains(r.text, "| visible | BOOLEAN | false |", "the model default is not the effective value")
    assert_not_contains(r.text, "| enabled | BOOLEAN | false |", "the model default is not the effective value")
    for line in r.text.splitlines():
        if line.startswith("At the model default"):
            names = [n.strip() for n in line.split(":", 1)[1].rstrip(".").split(",")]
            assert "visible" not in names and "enabled" not in names, line
    assert_no_diff("reading an assignable schema must not touch Form.form")
