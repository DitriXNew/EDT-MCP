"""
e2e tests for get_platform_documentation (kind: read).

The tool renders platform documentation for 1C:Enterprise types / built-in
functions as MARKDOWN, so the payload is in r.text (NOT r.structured). It is a
pure read tool: it never touches the project tree, so every test ends with
assert_no_diff().

REAL params (GetPlatformDocumentationTool.getInputSchema / execute):
  typeName    (string, REQUIRED) - type or symbol name, e.g. 'Array', 'ValueTable'
  category    (enum: type|builtin, default 'type')
  memberName  (string, partial match filter on member name)
  memberType  (enum: method|property|constructor|event|all, default 'all')
  projectName (string, optional - only picks the platform version)
  limit       (int, default 50, clamped to 200)
  language    (enum: en|ru, default 'en')
  responseFormat (enum: concise|detailed, default 'concise') - concise keeps the
                  header + Type Info block + every section/member heading but omits the
                  verbose per-member body (parameters, overloads, return/property types,
                  access flags); detailed returns the full rendering. An unrecognized
                  value falls back to concise.

Happy paths assert on real rendered content that MUST be present:
  - type lookup -> "# Array" header + "**Type Info:**" block + a member section
  - builtin lookup -> "Built-in function" header line
  - memberName filter narrows the rendered members (mutation guard).

Negative matrix targets the tool's REAL execute() / service paths. Every failure
is a machine-detectable is_error via ToolResult.error(...).toJson():
        - missing required typeName  -> "typeName is required"
        - invalid memberType enum    -> "Invalid memberType: '<bad>'. Must be one of: ..."
        - unknown category           -> "Unknown category '<cat>'. Supported: 'type', 'builtin'"
        - type not found             -> "Type not found: <name>\n\nAvailable types (...)"
        - builtin not found          -> "Built-in function not found: <name>\n\nAvailable global methods (...)"

The not-found cases are NOT-FOUND banners that PlatformDocumentationService builds
as plain markdown ("Error: Type not found: <name>\n\n<available list>"); execute()
detects that soft banner and surfaces it through ToolResult.error(...) so the miss
is is_error=TRUE on the wire (a machine MCP client can detect it), while the
actionable available-types/functions list is preserved as the error body.

'Array' / 'Message' are universal platform symbols present for every platform
version, so the happy paths do not depend on the (minimal) fixture content.
"""

import tempfile
import uuid

from harness import (
    E2ESkip, call, import_xml_call, rooted,
    assert_ok, assert_error, assert_error_quality, assert_unknown_project_refusal,
    assert_contains, assert_not_contains, assert_no_diff, e2e_test, wait_for_named_projects_ready, PROJECT,
)


# ──────────────────────────────────────────────────────────────────────────────
# Happy paths
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_platform_documentation", kind="read")
def test_type_array_renders_doc_and_does_not_mutate():
    # Default category 'type'. 'Array' is a universal platform type -> the service
    # must resolve it and render the type header + the "Type Info" block. If lookup
    # were broken it would fall through to the "Error: Type not found" branch and
    # neither marker below would be present.
    r = call("get_platform_documentation", {"projectName": PROJECT, "typeName": "Array"})
    assert_ok(r, "get_platform_documentation Array")
    # The H1 header is built only from a RESOLVED Type (buildTypeDocumentation).
    assert_contains(r.text, "# Array", "rendered doc must carry the resolved type header")
    # This block is emitted for every resolved type -> proves the type body rendered.
    assert_contains(r.text, "**Type Info:**",
                    "resolved type doc must include the Type Info block")
    # A resolved Array exposes members; with memberType=all at least one section
    # heading must appear (Methods / Properties / Constructors).
    assert ("## Methods" in r.text or "## Properties" in r.text
            or "## Constructors" in r.text), \
        "resolved Array doc must render at least one member section"
    # A 'not found' soft-error would start with this literal -> must be absent.
    assert_not_contains(r.text, "Error: Type not found",
                        "a successful type lookup must not emit the not-found banner")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_membername_filter_narrows_members():
    # memberName is a case-insensitive partial filter. On 'Array', "Add" matches the
    # Add method but must NOT pull in the unrelated "Count" property. If the filter
    # were ignored (broken), the full member set (incl. Count) would render.
    # responseFormat=detailed so the full member body (parameters / return type) is
    # rendered alongside the H3 heading; the filter logic itself is format-independent.
    r = call("get_platform_documentation",
             {"projectName": PROJECT, "typeName": "Array",
              "memberName": "Add", "memberType": "method",
              "responseFormat": "detailed"})
    assert_ok(r, "get_platform_documentation Array memberName=Add")
    assert_contains(r.text, "# Array", "filtered doc still carries the type header")
    # The matching member must be rendered as its own H3 entry.
    assert_contains(r.text, "### Add", "memberName 'Add' must keep the Add method")
    # Mutation guard: 'Count' is a property of Array; with memberType=method +
    # memberName=Add it must be filtered out. Its presence would mean the filter
    # (or the memberType narrowing) did nothing.
    assert_not_contains(r.text, "### Count",
                        "memberName=Add / memberType=method must EXCLUDE the Count member")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_builtin_function_message_renders_doc():
    # category=builtin routes to getBuiltinFunctionDocumentation. 'Message' /
    # 'Сообщить' is a universal global procedure -> must resolve and render the
    # built-in header line. A broken lookup falls to "Built-in function not found".
    r = call("get_platform_documentation",
             {"projectName": PROJECT, "typeName": "Message", "category": "builtin"})
    assert_ok(r, "get_platform_documentation builtin Message")
    # This line is emitted only by buildBuiltinMethodDocumentation for a RESOLVED
    # global method -> proves the builtin branch resolved the function.
    assert_contains(r.text, "Built-in function",
                    "resolved builtin doc must carry the 'Built-in function' category line")
    assert_not_contains(r.text, "Built-in function not found",
                        "a successful builtin lookup must not emit the not-found banner")
    assert_no_diff("a read tool must not touch the project on disk")


# Issue #1009: the platform model's out flag does not establish parameter direction.


@e2e_test(tool="get_platform_documentation", kind="read")
def test_builtin_strfind_input_parameters_have_no_out_annotation():
    for language, name, string_type, direction_type, number_type in (
        ("en", "StrFind", "String", "SearchDirection", "Number"),
        (
            "ru",
            "\u0421\u0442\u0440\u041d\u0430\u0439\u0442\u0438",
            "\u0421\u0442\u0440\u043e\u043a\u0430",
            "\u041d\u0430\u043f\u0440\u0430\u0432\u043b\u0435\u043d\u0438\u0435\u041f\u043e\u0438\u0441\u043a\u0430",
            "\u0427\u0438\u0441\u043b\u043e",
        ),
    ):
        r = call("get_platform_documentation",
                 {"projectName": PROJECT, "typeName": name, "category": "builtin",
                  "language": language, "responseFormat": "detailed"})
        assert_ok(r, "StrFind input parameters " + language)
        assert_contains(r.text, "# " + name, "resolved builtin heading")
        assert_contains(r.text, "Built-in function", "builtin category")
        parameters = [line for line in r.text.splitlines() if line.startswith("- `")]
        assert len(parameters) == 5, "StrFind must document all five parameters: " + r.text
        assert sum(line.endswith(" (" + string_type + ")") for line in parameters) == 2, r.text
        assert sum(line.endswith(" (" + number_type + ") - *optional*")
                   for line in parameters) == 2, r.text
        assert_contains(r.text, " (" + direction_type + ") - *optional*\n",
                        "search direction remains typed and optional")
        assert_contains(r.text, "**Returns:** " + number_type, "the result is returned separately")
        assert_not_contains(r.text, "*out", "parameter direction must be omitted")
        assert_no_diff("platform documentation must not change the fixture")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_value_table_input_parameters_have_no_out_annotation():
    for language, type_name, methods in (
        ("en", "ValueTable", (
            ("Find", "Value", "Columns", "String"),
            ("FindRows", "FilterParameters", None, None),
            ("UnloadColumn", "Column", None, None),
        )),
        ("ru", "\u0422\u0430\u0431\u043b\u0438\u0446\u0430\u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0439", (
            (
                "\u041d\u0430\u0439\u0442\u0438",
                "\u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435",
                "\u041a\u043e\u043b\u043e\u043d\u043a\u0438",
                "\u0421\u0442\u0440\u043e\u043a\u0430",
            ),
            (
                "\u041d\u0430\u0439\u0442\u0438\u0421\u0442\u0440\u043e\u043a\u0438",
                "\u041f\u0430\u0440\u0430\u043c\u0435\u0442\u0440\u044b\u041e\u0442\u0431\u043e\u0440\u0430",
                None,
                None,
            ),
            (
                "\u0412\u044b\u0433\u0440\u0443\u0437\u0438\u0442\u044c\u041a\u043e\u043b\u043e\u043d\u043a\u0443",
                "\u041a\u043e\u043b\u043e\u043d\u043a\u0430",
                None,
                None,
            ),
        )),
    ):
        for method, required_param, optional_param, string_type in methods:
            r = call("get_platform_documentation",
                     {"projectName": PROJECT, "typeName": type_name, "memberName": method,
                      "memberType": "method", "language": language, "responseFormat": "detailed"})
            assert_ok(r, type_name + "." + method)
            assert_contains(r.text, "### " + method, "resolved method heading")
            assert_contains(r.text, "**Parameters:**", "detailed parameter list is present")
            assert_contains(r.text, "- `" + required_param + "`", "required input remains documented")
            if optional_param is not None:
                assert_contains(r.text, "- `" + optional_param + "` (" + string_type + ") - *optional*\n",
                                "optional Columns input keeps its type and optionality")
            parameters = [line for line in r.text.splitlines() if line.startswith("- `")]
            assert parameters, "method must document its parameters: " + r.text
            assert_contains(r.text, "**Returns", "return value documentation is preserved")
            assert_not_contains(r.text, "*out", "parameter direction must be omitted")
            assert_no_diff("platform documentation must not change the fixture")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_builtin_input_string_omits_direction_even_for_genuine_output_in_both_languages():
    for language, name, parameter, string_type, boolean_type, method_prose, output_prose in (
        ("en", "InputString", "String", "String", "Boolean",
         "Opens a dialog box for entering a line.",
         "This variable will be assigned the line entered in the dialog."),
        (
            "ru",
            "\u0412\u0432\u0435\u0441\u0442\u0438\u0421\u0442\u0440\u043e\u043a\u0443",
            "\u0421\u0442\u0440\u043e\u043a\u0430",
            "\u0421\u0442\u0440\u043e\u043a\u0430",
            "\u0411\u0443\u043b\u0435\u0432\u043e",
            "\u0412\u044b\u0437\u044b\u0432\u0430\u0435\u0442 \u0434\u0438\u0430\u043b\u043e\u0433"
            " \u0434\u043b\u044f \u0432\u0432\u043e\u0434\u0430 \u0441\u0442\u0440\u043e"
            "\u043a\u0438.",
            "\u0412 \u044d\u0442\u0443 \u043f\u0435\u0440\u0435\u043c\u0435\u043d\u043d\u0443"
            "\u044e \u0431\u0443\u0434\u0435\u0442 \u043f\u043e\u043c\u0435\u0449\u0435\u043d"
            "\u0430 \u0432\u0432\u0435\u0434\u0435\u043d\u043d\u0430\u044f \u0432 \u0434"
            "\u0438\u0430\u043b\u043e\u0433\u0435 \u0441\u0442\u0440\u043e\u043a\u0430.",
        ),
    ):
        r = call("get_platform_documentation",
                 {"projectName": PROJECT, "typeName": name, "category": "builtin",
                  "language": language, "responseFormat": "detailed"})
        assert_ok(r, "InputString genuine output " + language)
        assert len(r.text) < 100_000, "InputString must fit below the shared output cap without truncation"
        assert_contains(r.text, "# " + name, "resolved builtin heading")
        parameters = [line for line in r.text.splitlines() if line.startswith("- `")]
        assert len(parameters) == 4, "InputString must document all four parameters: " + r.text
        assert_contains(r.text, "- `" + parameter + "` (" + string_type + ")\n",
                        "the genuine output argument keeps its name and type without a direction claim")
        assert sum(" - *optional*" in line for line in parameters) == 3, r.text
        assert_contains(r.text, "**Returns:** " + boolean_type,
                        "Boolean success is distinct from the output string parameter")
        assert_contains(r.text, method_prose, "the builtin method description comes from the syntax helper")
        assert_contains(r.text, output_prose, "parameter prose explains assignment of the entered string")
        for markup in ("<div", "<a ", "&nbsp;", "{\u0441\u0441\u044b\u043b\u043a\u0430:"):
            assert_not_contains(r.text, markup, "syntax-helper markup must not leak")
        assert_not_contains(r.text, "*out", "parameter direction must be omitted even for genuine outputs")
        assert_no_diff("platform documentation must not change the fixture")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_builtin_concise_omits_syntax_helper_prose_and_parameter_details():
    for language in ("en", "ru"):
        r = call("get_platform_documentation",
                 {"projectName": PROJECT, "typeName": "InputString", "category": "builtin",
                  "language": language})
        assert_ok(r, "concise builtin " + language)
        assert len(r.text) < 100_000, "concise builtin must fit below the shared output cap"
        assert_contains(r.text, "InputString", "concise output retains function identity")
        assert_contains(r.text, "**Category:** Built-in function", "concise output retains category")
        assert_not_contains(r.text, "- `", "concise output omits all parameter details")
        assert_not_contains(r.text, "**Returns:", "concise output omits return details")
        assert_not_contains(r.text, "dialog", "concise output omits English description")
        assert_not_contains(r.text, "\u0434\u0438\u0430\u043b\u043e\u0433",
                            "concise output omits Russian description")
        assert_no_diff("platform documentation must not change the fixture")


# ──────────────────────────────────────────────────────────────────────────────
# responseFormat contract — concise (default) is leaner than detailed
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_platform_documentation", kind="read")
def test_concise_default_is_leaner_than_detailed():
    # The DEFAULT (no responseFormat) must be the concise rendering: it keeps the
    # structural skeleton — type header, Type Info block and every member H3 heading
    # (the inventory the caller drills into) — but omits the verbose per-member body.
    # detailed must return strictly MORE text (the full signatures/parameters/types).
    args = {"projectName": PROJECT, "typeName": "Array"}
    concise = call("get_platform_documentation", args)
    detailed = call("get_platform_documentation",
                    {**args, "responseFormat": "detailed"})
    assert_ok(concise, "default (concise) Array")
    assert_ok(detailed, "detailed Array")

    # Essential structure survives the default concise rendering.
    assert_contains(concise.text, "# Array", "concise keeps the type header")
    assert_contains(concise.text, "**Type Info:**", "concise keeps the Type Info block")
    assert_contains(concise.text, "### Add",
                    "concise keeps every member heading (the inventory)")

    # detailed renders the verbose Add-method body (a Parameters block); concise drops
    # it. This marker is the litmus test that concise actually shed the per-member detail.
    assert_contains(detailed.text, "**Parameters:**",
                    "detailed renders the verbose per-member Parameters body")
    assert_not_contains(concise.text, "**Parameters:**",
                        "concise must omit the verbose per-member Parameters body")

    # The whole point: fewer tokens. concise must be strictly shorter than detailed.
    assert len(concise.text) < len(detailed.text), (
        "concise must be leaner than detailed (got concise=%d, detailed=%d chars)"
        % (len(concise.text), len(detailed.text)))

    # An unrecognized responseFormat value falls back to concise (no error), so it
    # matches the default rendering rather than erroring or returning detailed.
    bogus = call("get_platform_documentation",
                 {**args, "responseFormat": "bogus_fmt_e2e"})
    assert_ok(bogus, "unrecognized responseFormat falls back to concise")
    assert_not_contains(bogus.text, "**Parameters:**",
                        "an unrecognized responseFormat must default to concise, not detailed")

    assert_no_diff("a read tool must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Negative matrix — CLASS (A): real, machine-detectable is_error
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_platform_documentation", kind="read")
def test_missing_typename_errors_clearly():
    # Required param omitted -> JsonUtils.requireArgument -> ToolResult.error(
    # "typeName is required").toJson() -> is_error=true.
    r = call("get_platform_documentation", {"projectName": PROJECT})
    err = assert_error(r, "missing required typeName")
    # AUDIT: the message names the missing param but offers NO next step (it does
    # not hint at the 'category'/'typeName' usage or an example). Keep suggests=[]
    # and flag it as a fix-card to add an actionable hint.
    assert_error_quality(err, names=["typeName"], suggests=[],
                         ctx="missing typeName names the param")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_invalid_membertype_enum_errors_actionably():
    # memberType is validated in execute(): an out-of-set value ->
    # ToolResult.error("memberType must be one of: method, property, constructor,
    # event, all") -> is_error=true. This error is actionable (it lists the valid
    # values), so suggests= one of them.
    bad = "bogusMember_e2e"
    r = call("get_platform_documentation",
             {"projectName": PROJECT, "typeName": "Array", "memberType": bad})
    err = assert_error(r, "invalid memberType enum")
    # The message echoes the rejected value AND lists the valid set, so a caller sees
    # both WHAT it sent that was wrong and the actionable alternatives.
    assert_error_quality(err, names=[bad], suggests=["property"],
                         ctx="invalid memberType names the bad value and lists valid values")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_unknown_category_errors_actionably():
    # category default branch in execute() -> ToolResult.error("Unknown category
    # '<cat>'. Supported: 'type', 'builtin'") -> is_error=true. Names the bad value
    # AND lists the valid alternatives -> genuinely actionable.
    bad = "bogusCategory_e2e"
    r = call("get_platform_documentation",
             {"projectName": PROJECT, "typeName": "Array", "category": bad})
    err = assert_error(r, "unknown category")
    assert_error_quality(err, names=[bad], suggests=["builtin"],
                         ctx="unknown category names the bad value and lists valid ones")
    assert_no_diff("an invalid call must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Negative matrix — CLASS (B): SOFT errors (is_error=FALSE on the wire)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_platform_documentation", kind="read")
def test_nonexistent_type_reports_not_found_with_suggestions():
    # PlatformDocumentationService builds a "Type not found: <name>\n\nAvailable
    # types (...)" banner. execute() now detects the soft banner and surfaces it via
    # ToolResult.error(...) -> is_error=TRUE, so a machine MCP client can detect the
    # miss. The actionable available-types list is preserved as the error body.
    bad = "NoSuchType_ZZZ_e2e"
    r = call("get_platform_documentation", {"projectName": PROJECT, "typeName": bad})
    err = assert_error(r, "nonexistent type is a real is_error")
    # The error must name the bad value AND list the available types as the next step.
    assert_error_quality(err, names=[bad], suggests=["Available types"],
                         ctx="type not found names the bad value and lists available types")
    assert_no_diff("an invalid lookup must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_a_global_function_name_without_a_category_is_answered_with_its_documentation():
    for name in ("StrFind", "СтрНайти", "strfind"):
        arguments = {"projectName": PROJECT, "typeName": name}
        found = call("get_platform_documentation", arguments)
        assert_ok(found, "a global function name without a category: " + name)
        builtin = call("get_platform_documentation", dict(arguments, category="builtin"))
        assert_ok(builtin, "the same name with category=builtin: " + name)
        assert found.text == builtin.text, "one function, one answer: %r / %r" % (found.text, builtin.text)
        assert_contains(found.text, "# StrFind / ", "the function's own heading")

    refused = assert_error(call("get_platform_documentation", {
        "projectName": PROJECT, "typeName": "StrFind", "memberName": "Add"}), "members of a function")
    assert_error_quality(refused, names=["StrFind", "is a global built-in function"], suggests=["category='builtin'"])
    assert_not_contains(refused, "Available types", "no list of unrelated type names")
    assert_no_diff("a documentation lookup must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_the_available_types_list_only_holds_names_that_resolve():
    """Issue #355: the banner listed the FIRST 30 names the provider handed out, and on a metadata
    platform those are exactly the ones the lookup could not resolve - so the answer to
    'CatalogObject' said "not found" and then listed CatalogObject as available. An agent read its
    own query back out and looped through the other spellings from the same list.

    Every name the banner offers must now answer a real lookup. Asserted by taking the list apart
    and re-querying the names in it - the only check that cannot pass by accident."""
    r = call("get_platform_documentation",
             {"projectName": PROJECT, "typeName": "NoSuchType_ZZZ_e2e"})
    err = assert_error(r, "nonexistent type is a real is_error")

    listed = [ln[2:].strip() for ln in err.splitlines() if ln.startswith("- ")]
    assert len(listed) >= 10, "the banner must offer a usable sample, got %r" % listed[:5]
    for name in listed[:12]:
        probe = call("get_platform_documentation", {"projectName": PROJECT, "typeName": name})
        assert_ok(probe, "a name the not-found banner lists must resolve: %r" % name)
        assert_contains(probe.text, "# ",
                        "the listed name %r must render a real doc, not a banner" % name)

    # The scale is stated, not hidden behind "... (more available)". "published", not "documented":
    # the total counts what the provider publishes, while the LISTED names are the ones re-checked
    # one by one — the banner must not claim more than it verified.
    assert_contains(err, "candidate names",
                    "the banner must state how many names exist, not just show a sample")
    assert_contains(err, "every name listed here resolves",
                    "the banner must state the guarantee it now keeps")
    assert_no_diff("an invalid lookup must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Metadata TYPE SETS — CatalogObject / СправочникОбъект and friends (issue #355)
# ──────────────────────────────────────────────────────────────────────────────

# The type sets the report named, in both languages. A set is a TypeSet rather than a Type and
# carries no members itself; the platform documents the generic type behind it, which the provider
# names in the description's user data.
TYPE_SETS = [
    ("CatalogObject", "Write"),
    ("СправочникОбъект",
     "Write"),                                     # СправочникОбъект
    ("CatalogRef", "GetObject"),
    ("СправочникСсылка",
     "GetObject"),                                 # СправочникСсылка
    ("DocumentObject", "Write"),
    ("EnumRef", "Metadata"),
    ("CatalogManager", "FindByDescription"),
]


@e2e_test(tool="get_platform_documentation", kind="read")
def test_metadata_type_sets_resolve_in_both_languages():
    # Every one of these returned "Type not found" before, in BOTH languages - the exact matrix the
    # report and its confirmation listed. Each must now render the shared API of that kind of object.
    for type_name, member in TYPE_SETS:
        r = call("get_platform_documentation",
                 {"projectName": PROJECT, "typeName": type_name})
        assert_ok(r, "type set %r must resolve" % type_name)
        # The answer names the SET the caller asked for, so the H1 (the generic platform type, e.g.
        # CatalogObjectCatalogName) can be connected back to the query.
        assert_contains(r.text, "**Type set:**",
                        "%r must be labelled with the type set it resolved through" % type_name)
        assert_contains(r.text, "### %s" % member,
                        "%r must render the shared member %r" % (type_name, member))
        assert_not_contains(r.text, "Type not found",
                            "%r must not fall through to the not-found banner" % type_name)
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_type_set_members_carry_signatures_and_the_member_filter_applies():
    # A type set must be a first-class type here, not a special case: detailed rendering and the
    # member filters have to work on it exactly as on ValueTable.
    r = call("get_platform_documentation",
             {"projectName": PROJECT, "typeName": "CatalogObject",
              "memberName": "Write", "memberType": "method",
              "responseFormat": "detailed"})
    assert_ok(r, "detailed member lookup on a type set")
    assert_contains(r.text, "### Write", "the filtered member must render")
    # memberType=method narrows away the properties: 'Code' is a property of every catalog object.
    assert_not_contains(r.text, "### Code",
                        "memberType=method must exclude the Code property of the type set")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_the_type_set_label_survives_the_default_concise_rendering():
    # concise drops per-member bodies. The type-set line is not a body: without it the concise answer
    # to 'CatalogObject' is headed by CatalogObjectCatalogName - a name the caller never asked for.
    r = call("get_platform_documentation", {"projectName": PROJECT, "typeName": "CatalogObject"})
    assert_ok(r, "concise type set")
    assert_contains(r.text, "**Type set:** CatalogObject",
                    "the concise rendering must keep the type-set line")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_a_type_set_with_nothing_to_document_says_so_instead_of_not_found():
    # AnyRef / ЛюбаяСсылка unions the reference sets and declares no members of its own. Reporting it
    # as non-existent was a wrong diagnosis that sent callers looking for another spelling; the
    # answer must name what it is and where to go instead.
    for name in ("AnyRef",
                 "ЛюбаяСсылка"):  # ЛюбаяСсылка
        r = call("get_platform_documentation", {"projectName": PROJECT, "typeName": name})
        err = assert_error(r, "an undocumented type set is still a machine-detectable miss")
        assert_error_quality(err, names=[name], suggests=["TYPE SET", "CatalogRef"],
                             ctx="undocumented type set explains itself and offers a next step")
        # ... and it must NOT be advertised as available, which is what made the old list a loop.
        assert_not_contains(err, "\n- %s\n" % name,
                            "a name that answers nothing must not be listed as available")
        # There are two ways a known type set can fail, and they carry OPPOSITE advice: this one
        # documents nothing and never will, while an unreachable target is worth retrying. Telling
        # a caller to retry a set that has nothing to give is the same wasted loop in a new costume.
        assert_not_contains(err, "Documentation unavailable",
                            "a set that genuinely documents nothing must not read as unreachable")
    assert_no_diff("an invalid lookup must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_a_type_set_the_help_does_not_document_falls_back_to_its_generic_type():
    # The syntax helper files a type set under its OWN name (CatalogObject.<Catalog name>) — but not
    # always: 'Characteristic' has no page while the generic type behind it
    # (CharacteristicsDescription) does. Committing to the set's name unconditionally rendered the
    # model and silently dropped every description for it.
    r = call("get_platform_documentation",
             {"projectName": PROJECT, "typeName": "Characteristic",
              "memberName": "KeyField", "responseFormat": "detailed"})
    assert_ok(r, "detailed lookup of a type set the help does not document")
    assert_contains(r.text, "**Type set:** Characteristic",
                    "it is still reached through the type set")
    # The type's own description and the member's, both from the GENERIC type's help page.
    assert_contains(r.text, "Contains characteristics description",
                    "the type description must fall back to the generic type's help page")
    assert_contains(r.text, "characteristics key",
                    "the member description must come along with the fallback")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_a_type_set_the_help_documents_keeps_its_own_page():
    # The fallback must not steal the normal case: CatalogObject HAS its own help page, and its
    # set-level prose is what a caller should get, not the generic type's.
    r = call("get_platform_documentation",
             {"projectName": PROJECT, "typeName": "CatalogObject",
              "memberName": "Write", "responseFormat": "detailed"})
    assert_ok(r, "detailed lookup of a type set the help documents")
    assert_contains(r.text, "catalog items",
                    "the set's OWN documentation page must still win when it exists")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_a_concrete_metadata_type_is_pointed_at_its_type_set():
    # 'CatalogObject.Currencies' is a configuration-specific type this tool does not document; the
    # generic set is what the caller wants and the banner must say so rather than list 30 unrelated
    # names (issue #355 confirmation).
    bad = "CatalogObject.NoSuchCatalog_e2e"
    r = call("get_platform_documentation", {"projectName": PROJECT, "typeName": bad})
    err = assert_error(r, "a qualified metadata type is a miss")
    assert_error_quality(err, names=[bad], suggests=["CatalogObject"],
                         ctx="a qualified name is pointed at the type set that documents it")
    assert_contains(err, "Did you mean",
                    "the banner must offer the closest names, not just a sample")
    assert_no_diff("an invalid lookup must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_nonexistent_builtin_reports_not_found_with_suggestions():
    # Same shape on the builtin branch: "Built-in function not found: <name>\n\n
    # Available global methods (...)". execute() now surfaces the soft banner via
    # ToolResult.error(...) -> is_error=TRUE, preserving the available-methods list.
    bad = "NoSuchBuiltin_ZZZ_e2e"
    r = call("get_platform_documentation",
             {"projectName": PROJECT, "typeName": bad, "category": "builtin"})
    err = assert_error(r, "nonexistent builtin is a real is_error")
    # The error must name the bad value, the version of the project that was searched (#1693: the fixture's
    # Runtime-Version), AND list the available global methods.
    assert_error_quality(err, names=[bad, "Searched platform version 8.5.1"], suggests=["Available global methods"],
                         ctx="builtin not found names the bad value and lists available methods")
    assert_no_diff("an invalid lookup must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# System enumerations, and the documentation the model does not carry — issue #299.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_platform_documentation", kind="read")
def test_system_enumeration_lists_its_values():
    """Issue #299: a system enumeration rendered as a bare, self-contradicting "Constructor 1 /
    No parameters" under "Created by New: No" and NOT ONE of its values - so the only thing such a
    type actually has could not be learned from this tool at all.

    The values live on a companion type reached through the global-context property named after the
    enumeration, which is what BSL itself resolves for `DateFractions.Date`."""
    r = call("get_platform_documentation", {
        "projectName": PROJECT, "typeName": "DateFractions", "responseFormat": "detailed"})
    assert_ok(r, "document a system enumeration")
    assert_contains(r.text, "## Values", "a system enumeration must render its values")
    for value in ("DateFractions.Date", "DateFractions.DateTime", "DateFractions.Time"):
        assert_contains(r.text, value, "the enumeration value %s must be listed" % value)
    # The Russian names come along, the way every other member renders bilingually.
    assert_contains(r.text, "ЧастиДаты.Дата", "the value's Russian name must be listed too")
    # ... and the constructor that never applied is gone: this type is not created by New.
    assert_not_contains(r.text, "## Constructors",
                        "a non-constructible enumeration must not render a Constructors section")
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_russian_rendering_names_the_enumeration_in_both_languages():
    # The alternate identifier must be wholly English: the first cut prefixed the ENGLISH value with
    # the RUSSIAN enumeration name, producing 'ЧастиДаты.Date' - an identifier that exists in
    # neither language (issue #299 review).
    r = call("get_platform_documentation", {
        "projectName": PROJECT, "typeName": "DateFractions", "responseFormat": "detailed",
        "language": "ru"})
    assert_ok(r, "document a system enumeration in Russian")
    assert_contains(r.text, "`ЧастиДаты.Дата` / `DateFractions.Date`",
                    "the alternate identifier must name the enumeration in the other language too")
    assert_not_contains(r.text, "`ЧастиДаты.Date`",
                        "a half-Russian, half-English identifier must never be rendered")
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_enumeration_values_survive_the_member_name_filter():
    # The values are members like any other, so memberName narrows them instead of being ignored.
    r = call("get_platform_documentation", {
        "projectName": PROJECT, "typeName": "DateFractions", "responseFormat": "detailed",
        "memberName": "DateTime"})
    assert_ok(r, "filter the enumeration values by name")
    assert_contains(r.text, "DateFractions.DateTime", "the matching value must survive the filter")
    # The needle must be one the renderer really emits: values are rendered inside backticks,
    # so "DateFractions.Time\n" never appeared and this could not fail whatever the filter did.
    assert_not_contains(r.text, "`DateFractions.Time`",
                        "a non-matching value must be filtered out")
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_system_enumeration_values_survive_the_default_concise_rendering():
    # 'concise' is the DEFAULT, and it drops per-member bodies - but an enumeration's values ARE its
    # inventory, not a body. They are bullets rather than '###' headings, so the concise filter
    # silently removed them and left an empty "## Values" section (issue #299 review).
    r = call("get_platform_documentation", {"projectName": PROJECT, "typeName": "DateFractions"})
    assert_ok(r, "document a system enumeration in the default format")
    assert_contains(r.text, "## Values", "the concise rendering must keep the Values section")
    assert_contains(r.text, "DateFractions.Date",
                    "the concise rendering must keep the values themselves, not just the heading")
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_type_and_members_carry_the_platform_documentation():
    """Issue #299: the model carries names, parameters and flags but no PROSE, so a caller could not
    learn what a type or a member is for. The syntax helper has it; this pulls it in."""
    r = call("get_platform_documentation", {
        "projectName": PROJECT, "typeName": "AccessToken", "responseFormat": "detailed"})
    assert_ok(r, "document a type that the platform help describes")
    # The type's own description...
    assert_contains(r.text, "JSON Web Token", "the type description must come from the platform help")
    # ... a method's ...
    assert_contains(r.text, "Adds a signature to the access token",
                    "a method's description must come from the platform help")
    # ... and a property's, which is the part that maps the property to its JWT claim - exactly what
    # the issue reported as missing and needed.
    assert_contains(r.text, "iat", "a property's description must come from the platform help")
    # The markup the help stores its sections in must NOT reach the answer.
    for markup in ("<a href", "<br>", "&nbsp;", "SyntaxHelperContext"):
        assert_not_contains(r.text, markup, "the help markup %s must be stripped" % markup)
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_a_type_whose_name_collides_with_a_help_catalog_still_gets_its_documentation():
    # The help tree holds GROUPING CATALOGS that can carry a type's very name - there is a catalog
    # named like the Query type. Having children, such a catalog won the name search, the member
    # lookup then walked the wrong subtree, and the type silently lost every description. Types
    # without such a namesake (AccessToken, Chart, DateFractions) never showed it (issue #299 review).
    r = call("get_platform_documentation", {
        "projectName": PROJECT, "typeName": "Query", "responseFormat": "detailed",
        "memberName": "Execute"})
    assert_ok(r, "document a type whose name collides with a help catalog")
    assert_contains(r.text, "Executes the database query",
                    "the member description must come from the TYPE's page, not a same-named catalog")
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_a_documented_return_value_is_rendered_next_to_the_modelled_type():
    # Issue #299: the model gives the return TYPE, the help says what the value MEANS - a caller
    # needs both. The documented-ONLY branch is deliberately not asserted here: AccessToken.Sign,
    # the case the report cited, is documented as a PROCEDURE, so neither source records a return
    # for it and none is invented.
    r = call("get_platform_documentation", {
        "projectName": PROJECT, "typeName": "Chart", "responseFormat": "detailed",
        "memberName": "GetValue"})
    assert_ok(r, "document a method whose return the platform help describes")
    assert_contains(r.text, "**Returns:** ChartValue", "the modelled return type must still render")
    assert_contains(r.text, "The chart value at the given point",
                    "the documented meaning of the return must render next to it")
    assert_no_diff("a read tool must not touch the project")



# Issue #1640: a method's parameters carry the help's own text. EDT ships the help for every platform
# version, so these need no installed platform.

GET_HEADERS = (
    ("en", "InternetMail", "GetHeaders", "FilterParameters", "Structure",
     (("AfterDateOfPosting", "Date"), ("Subject", "String"), ("Seen", "Boolean"))),
    ("ru", "ИнтернетПочта", "ПолучитьЗаголовки", "ПараметрыОтбора", "Структура",
     (("ПослеДатыОтправления (AfterDateOfPosting)", "Дата"), ("Тема (Subject)", "Строка"),
      ("Прочитанные (Seen)", "Булево"))),
)


@e2e_test(tool="get_platform_documentation", kind="read")
def test_method_parameter_lists_the_keys_of_a_filter_structure_in_both_languages():
    for language, type_name, method, parameter, parameter_type, keys in GET_HEADERS:
        args = {"typeName": type_name, "memberName": method, "language": language}
        r = call("get_platform_documentation", {**args, "responseFormat": "detailed"})
        assert_ok(r, "%s.%s" % (type_name, method))
        lines = r.text.splitlines()
        at = lines.index("- `%s` (%s) - *optional*" % (parameter, parameter_type))
        assert lines[at + 1].startswith("  ") and not lines[at + 1].startswith("  - "), \
            "the parameter's own prose follows its signature: %r" % lines[at + 1]
        for key, key_type in keys:
            assert [ln for ln in lines[at:] if ln.startswith("  - %s - %s. " % (key, key_type))], \
                "the key %r needs its own line with its type and meaning: %s" % (key, r.text)
        for markup in ("<li", "<a ", "&nbsp;", "v8help:"):
            assert_not_contains(r.text, markup, "the help markup must not leak")
        assert_not_contains(r.text, "could not be read", "the help is part of EDT")

        concise = call("get_platform_documentation", args)
        assert_ok(concise, "concise %s.%s" % (type_name, method))
        assert_contains(concise.text, "### " + method, "concise keeps the member")
        assert_not_contains(concise.text, keys[0][0], "concise carries no parameter text")
        assert_not_contains(concise.text, parameter, "concise carries no parameters")
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_a_method_and_a_property_of_one_name_keep_their_own_texts():
    # InternetProxy.User is a property and a method with a parameter; the help has a page for each.
    r = call("get_platform_documentation", {
        "typeName": "InternetProxy", "memberName": "User", "responseFormat": "detailed"})
    assert_ok(r, "InternetProxy.User")
    method, separator, prop = r.text.partition("## Properties")
    assert separator, "both members are listed: " + r.text
    bullet = method.index("- `")
    assert "\n  " in method[bullet:], "the method's parameter carries its text: " + method
    body = lambda part: part.split("### User", 1)[1].split("\n\n", 1)[1].strip()
    assert body(method).splitlines()[0] not in prop, "the property must not repeat the method's text"
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_constructors_and_events_carry_the_platform_documentation():
    r = call("get_platform_documentation", {
        "typeName": "HTTPConnection", "memberType": "constructor", "responseFormat": "detailed"})
    assert_ok(r, "HTTPConnection constructors")
    lines = r.text.splitlines()
    host = [i for i, ln in enumerate(lines) if ln.startswith("- `Host`")]
    assert host and lines[host[0] + 1].startswith("  "), "a constructor's parameter has its text: " + r.text

    r = call("get_platform_documentation", {
        "typeName": "ClientApplicationForm", "memberName": "BeforeClose", "memberType": "event",
        "responseFormat": "detailed"})
    assert_ok(r, "ClientApplicationForm.BeforeClose")
    lines = r.text.splitlines()
    cancel = [i for i, ln in enumerate(lines) if ln.startswith("- `Cancel`")]
    assert cancel and lines[cancel[0] + 1].startswith("  "), "an event's parameter has its text: " + r.text
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_an_overload_never_takes_the_text_of_another_one():
    # The model and the help list the two overloads of CreateSet in different orders, under one parameter name.
    for language, parameter, texts in (
            ("en", "ConstantsSet", (("Array", "an array"), ("String", "a string"))),
            ("ru", "НаборКонстант", (("Массив", "массив"), ("Строка", "строка")))):
        r = call("get_platform_documentation", {
            "typeName": "ConstantsManager", "memberName": "CreateSet", "language": language,
            "responseFormat": "detailed"})
        assert_ok(r, "ConstantsManager.CreateSet in " + language)
        lines = r.text.splitlines()
        for parameter_type, start in texts:
            at = [i for i, ln in enumerate(lines) if ln.startswith("- `%s` (%s)" % (parameter, parameter_type))]
            assert len(at) == 1, "one overload takes %s: %s" % (parameter_type, r.text)
            assert lines[at[0] + 1].strip().lower().startswith(start), \
                "the overload for %s has the text of its own type: %s" % (parameter_type, r.text)

    # The platform gives the constructors by a file name and by a stream one code; its page describes the stream.
    r = call("get_platform_documentation", {
        "typeName": "ArchiveFileReader", "memberType": "constructor", "responseFormat": "detailed"})
    assert_ok(r, "ArchiveFileReader constructors")
    blocks = r.text.split("### Constructor ")[1:]
    by_name = [b for b in blocks if "- `FileName`" in b]
    by_stream = [b for b in blocks if "- `Stream`" in b]
    assert len(by_name) == 1 and len(by_stream) == 1, "both constructors are listed: " + r.text
    assert "stream" not in by_name[0].lower(), "not the text of the other constructor: " + by_name[0]
    assert "\n  " in by_stream[0], "the documented constructor keeps its texts: " + by_stream[0]
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_a_global_function_with_a_deprecated_twin_keeps_its_parameters():
    # The platform model lists UnloadEventLog twice, first a deprecated entry without parameters.
    r = call("get_platform_documentation", {
        "typeName": "UnloadEventLog", "category": "builtin", "responseFormat": "detailed"})
    assert_ok(r, "UnloadEventLog")
    lines = r.text.splitlines()
    at = [i for i, ln in enumerate(lines) if ln.startswith("- `Filter` (Structure")]
    assert at, "the current entry has a Filter parameter: " + r.text[:600]
    assert [ln for ln in lines[at[0]:] if ln.startswith("  - StartDate")], "its keys are listed one per line"
    assert_not_contains(r.text, "[OUTPUT TRUNCATED]", "the whole text fits into one answer")
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_a_long_parameter_text_is_cut_until_the_member_is_named_exactly():
    # DataReader repeats a list of encoding names in most of its methods.
    note = "For the full text pass `memberName='ReadChars'`"
    whole_type = call("get_platform_documentation", {
        "typeName": "DataReader", "limit": 200, "responseFormat": "detailed"})
    assert_ok(whole_type, "DataReader")
    assert_contains(whole_type.text, note, "a cut text says how to get the rest")
    assert_not_contains(whole_type.text, "[OUTPUT TRUNCATED]", "the whole type fits into one answer")

    one = call("get_platform_documentation", {
        "typeName": "DataReader", "memberName": "ReadChars", "memberType": "method",
        "responseFormat": "detailed"})
    assert_ok(one, "DataReader.ReadChars")
    assert_not_contains(one.text, note, "the named member is whole")
    body = one.text.split("### ReadChars /", 1)[1].split("\n### ", 1)[0]
    assert len(body) > 3000, "the whole list of names is there, got %d characters" % len(body)
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_a_misspelled_type_gets_a_did_you_mean():
    # A transposition shares no prefix with the real name and contains nothing of it, so the
    # substring rules alone answered the commonest kind of miss with no suggestion at all.
    r = call("get_platform_documentation", {"projectName": PROJECT, "typeName": "ValueTabel"})
    err = assert_error(r, "a misspelled type is a miss")
    assert_error_quality(err, names=["ValueTabel"], suggests=["Did you mean", "ValueTable"],
                         ctx="a misspelling is offered the name it was reaching for")
    assert_no_diff("an invalid lookup must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_the_builtin_not_found_list_only_holds_names_that_resolve():
    # The builtin branch had the same defect as the type branch: it advertised the first 30 names the
    # METHOD provider handed out, without checking any of them resolves. Same proof as for types —
    # take the list apart and re-query it.
    r = call("get_platform_documentation",
             {"projectName": PROJECT, "typeName": "NoSuchBuiltin_ZZZ_e2e", "category": "builtin"})
    err = assert_error(r, "nonexistent builtin is a real is_error")
    assert_contains(err, "candidate names", "the builtin banner must state the scale too")

    listed = [ln[2:].strip() for ln in err.splitlines() if ln.startswith("- ")]
    assert len(listed) >= 10, "the builtin banner must offer a usable sample, got %r" % listed[:5]
    for name in listed[:10]:
        probe = call("get_platform_documentation",
                     {"projectName": PROJECT, "typeName": name, "category": "builtin"})
        assert_ok(probe, "a name the builtin banner lists must resolve: %r" % name)
        assert_contains(probe.text, "Built-in function",
                        "the listed builtin %r must render a real doc, not a banner" % name)
    assert_no_diff("an invalid lookup must not touch the project on disk")


@e2e_test(tool="get_platform_documentation", kind="read")
def test_missing_named_member_reports_kind_type_and_nearby_names():
    actual = {"projectName": PROJECT, "typeName": "ОбластьЯчеекТабличногоДокумента",
              "memberName": "ФорматированнаяСтрока", "memberType": "property",
              "language": "ru", "responseFormat": "detailed"}
    err = assert_error(call("get_platform_documentation", actual), "unknown property on SpreadsheetDocumentRange")
    assert_error_quality(err, names=[actual["memberName"], actual["typeName"], "property"],
                         suggests=["Omit memberName"])
    for language, response_format, miss, expected in (
        ("en", "concise", "Colums", "Columns"),
        ("ru", "detailed", "Колонко", "Колонки"),
    ):
        args = {"projectName": PROJECT, "typeName": "ValueTable", "memberName": miss,
                "memberType": "property", "language": language, "responseFormat": response_format}
        err = assert_error(call("get_platform_documentation", args), "missing named property")
        assert_error_quality(err, names=[miss, "ValueTable", "property"], suggests=["Did you mean", expected])
        args["memberName"] = expected
        member = call("get_platform_documentation", args)
        assert_ok(member, "follow member suggestion")
        assert_contains(member.text, "### " + expected, "suggested property resolves")
    assert_no_diff()


@e2e_test(tool="get_platform_documentation", kind="read")
def test_member_name_excludes_unnamed_constructors_and_filters_enum_values():
    args = {"projectName": PROJECT, "typeName": "Array", "limit": 1, "memberName": "Добав"}
    response = call("get_platform_documentation", args)
    assert_ok(response, "Russian method substring with an English answer")
    assert_contains(response.text, "### Add", "a constructor cannot use up the limit")
    error = assert_error(call("get_platform_documentation", dict(args, memberName="AbsentMember")))
    assert_error_quality(error, names=["AbsentMember", "Array"], suggests=["Omit memberName"])
    enum_args = dict(args, typeName="DateFractions", memberName="DateTiem", memberType="property")
    error = assert_error(call("get_platform_documentation", enum_args))
    assert_error_quality(error, names=["DateTiem", "DateFractions"], suggests=["DateTime"])
    assert_no_diff()


@e2e_test(tool="get_platform_documentation", kind="read")
def test_unknown_project_is_refused():
    bad = "NoSuchProject_ZZZ_e2e"
    result = call("get_platform_documentation", {"projectName": bad, "typeName": "Array"})
    assert_unknown_project_refusal(result, bad)
    assert_no_diff()


@e2e_test(tool="get_platform_documentation", kind="action")
def test_a_builtin_is_searched_in_the_platform_version_of_the_named_project():
    """#1693: with category=builtin the lookup took the version of the FIRST project of the workspace.

    GetCommonTableIconsColorPalette is a global function of 8.5.1, the version of the fixture, and not of
    8.3.27. With a project of each version open, one of the two answers is wrong whenever projectName is
    ignored, whichever of the two EDT lists first. An EDT without support for 8.3.27 cannot hold the
    second project, so the test skips there; the unit tests cover the choice of the version."""
    older = "ZZDocVersion" + uuid.uuid4().hex[:8]
    with tempfile.TemporaryDirectory(prefix="edt_doc_version_") as folder:
        # An empty folder is never imported: the refusal only tells whether EDT supports the version.
        probe = assert_error(import_xml_call({"importPath": rooted(folder), "projectName": older,
                                              "platformVersion": "8.3.27"}), "platform version probe")
    if probe.startswith("platformVersion '8.3.27' is not supported by this EDT"):
        raise E2ESkip("no project of a second platform version can be created: " + probe)
    assert_contains(probe, "neither Configuration.xml nor an external-object XML file", "supported version")
    name = "GetCommonTableIconsColorPalette"
    arguments = {"typeName": name, "category": "builtin"}
    try:
        created = call("create_project", {"projectKind": "configuration", "name": older, "version": "8.3.27"})
        assert_ok(created, "a project of an older platform version")
        states = wait_for_named_projects_ready([older, PROJECT], ctx="the two platform versions")
        assert states.get(older) == states.get(PROJECT) == "ready", states
        found = call("get_platform_documentation", dict(arguments, projectName=PROJECT))
        assert_ok(found, "the function exists in the version of " + PROJECT)
        assert_contains(found.text, "# " + name, "resolved builtin heading")
        missed = assert_error(call("get_platform_documentation", dict(arguments, projectName=older)),
                              "8.3.27 has no such function")
        assert_error_quality(missed, names=[name, "Searched platform version 8.3.27"], suggests=["projectName"],
                             ctx="the miss names the version that was searched")
    finally:
        removed = call("delete_project", {"projectName": older, "deleteContent": True, "confirm": True})
    # After the finally block, so a failed cleanup cannot hide the failure of the test itself.
    assert_ok(removed, "remove the temporary project")
    left = call("list_projects", {"format": "json"})
    assert_ok(left, "list the projects after the cleanup")
    assert older not in [row["name"] for row in left.structured["projects"]], "the temporary project is still there"
    assert_no_diff("the fixture must be untouched after the round-trip")
