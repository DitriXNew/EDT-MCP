"""
e2e tests for the bundled workflow skills served as skill:// resources (kind: read).

Protocol-level, not a tool: registered under the synthetic "_resources" name like
test_resources_and_guide_hint.py.

WHAT IS COVERED
---------------
1. resources/list carries one skill://<name>/SKILL.md entry per bundled skill, text/markdown,
   named by the skill and described by its frontmatter, with the byte size of the served file.
2. resources/read of each returns the SKILL.md text: frontmatter first, name equal to the folder, then
   description and the metadata map listing the covered tools, and its UTF-8 byte length equal to the
   listed size.
3. An unknown skill uri and a traversal-shaped one are -32602, the spec's unknown-resource code.
4. skills/list and skills/get stay unknown methods (-32601): the 2025-11-25 session does not declare
   the skills extension, so it does not answer the extension's methods.
5. The initialize instructions point at the skill:// resources.
6. A covered tool's guide names its skills above the first section; an uncovered tool's guide names none.
"""

from harness import _post, _fail, assert_no_diff, e2e_test, initialize

SKILLS = ("edt-work-through-tools", "edt-metadata-changes", "edt-bsl-code", "edt-module-address",
          "edt-long-operations", "edt-run-and-debug")


def _uri(name):
    return "skill://%s/SKILL.md" % name


def _skill_entries():
    listed = _post("resources/list", {})
    resources = (listed.get("result", {}) or {}).get("resources", []) or []
    return {r.get("uri"): r for r in resources if str(r.get("uri", "")).startswith("skill://")}


@e2e_test(tool="_resources", kind="read")
def test_skills_are_listed_and_read_with_matching_size():
    """Every bundled skill is listed and readable, and the listed size is the read text's byte count.

    Mutation thinking: a skill dropped from the bundle (build.properties) or the catalogue is missing
    from the list; a size computed from characters instead of the served bytes differs from the UTF-8
    length of the read text; a body served without its frontmatter fails the header check.
    """
    entries = _skill_entries()
    if sorted(entries) != sorted(_uri(n) for n in SKILLS):
        _fail("resources/list must carry exactly the bundled skills %s, got %s" % (SKILLS, sorted(entries)))
    for name in SKILLS:
        entry = entries[_uri(name)]
        if entry.get("name") != name or entry.get("mimeType") != "text/markdown":
            _fail("skill entry must be named %r and text/markdown: %s" % (name, entry))
        if not entry.get("description"):
            _fail("skill entry %r must carry its frontmatter description" % name)
        read = _post("resources/read", {"uri": _uri(name)})
        contents = (read.get("result", {}) or {}).get("contents", []) or []
        if len(contents) != 1:
            _fail("resources/read of %r must return one content: %s" % (_uri(name), read))
        content = contents[0]
        text = content.get("text", "")
        if content.get("uri") != _uri(name) or content.get("mimeType") != "text/markdown":
            _fail("skill content must echo its uri and be text/markdown: %s" % {k: content.get(k) for k in ("uri", "mimeType")})
        head = "---\nname: %s\ndescription: %s\nmetadata:\n  edt-mcp-tools: " % (name, entry["description"])
        if not text.startswith(head):
            _fail("SKILL.md %r must open with its frontmatter (name, the listed description, metadata): %r"
                  % (name, text[:300]))
        tools = text[len(head):text.index("\n", len(head))].split(" ")
        if not tools or not all(tools) or text[text.index("\n", len(head)):].find("\n---\n") != 0:
            _fail("SKILL.md %r must list its tools on one line and close the frontmatter after it: %r"
                  % (name, text[:300]))
        if "\r" in text:
            _fail("SKILL.md %r must be served with LF line ends" % name)
        size = len(text.encode("utf-8"))
        if entry.get("size") != size:
            _fail("listed size of %r is %r, the served text is %d bytes" % (name, entry.get("size"), size))
        body = text.split("\n---\n", 1)[1]
        if len(body) > 1500:
            _fail("skill %r body is %d characters, over 1500" % (name, len(body)))
    assert_no_diff("reading skills must not modify the project")


@e2e_test(tool="_resources", kind="read")
def test_unknown_skill_uris_are_invalid_params():
    """An unknown or traversal-shaped skill uri is -32602, never another file's content."""
    for uri in ("skill://no-such-skill/SKILL.md",
                "skill://edt-bsl-code/../edt-run-and-debug/SKILL.md",
                "skill://edt-bsl-code/../../../etc/passwd",
                "skill://edt-bsl-code/other.md",
                "skill://edt-bsl-code"):
        response = _post("resources/read", {"uri": uri})
        error = response.get("error")
        if "result" in response or not error or error.get("code") != -32602:
            _fail("resources/read of %r must be a -32602 error, got %s" % (uri, response))
        if uri not in error.get("message", ""):
            _fail("the error must name the uri %r: %s" % (uri, error))
    assert_no_diff("refused reads must not modify the project")


@e2e_test(tool="_resources", kind="read")
def test_skills_methods_are_not_answered_on_the_legacy_session():
    """skills/list and skills/get are the extension's methods; undeclared at 2025-11-25, they are unknown."""
    for method, params in (("skills/list", {}), ("skills/get", {"uri": _uri("edt-bsl-code")})):
        response = _post(method, params)
        error = response.get("error")
        if "result" in response or not error or error.get("code") != -32601:
            _fail("%s must be method-not-found on a 2025-11-25 session, got %s" % (method, response))


@e2e_test(tool="_resources", kind="read")
def test_instructions_point_at_the_skill_resources():
    """The initialize instructions name the skill:// resources and where they are listed."""
    result = initialize().get("result", {})
    instructions = result.get("instructions", "")
    if "skill://" not in instructions or "resources/list" not in instructions:
        _fail("initialize instructions must point at skill:// in resources/list: %r" % instructions)
    if "extensions" in (result.get("capabilities") or {}):
        _fail("a 2025-11-25 initialize must not declare capabilities.extensions: %s" % result.get("capabilities"))
    if not isinstance((result.get("capabilities") or {}).get("resources"), dict):
        _fail("initialize must declare the resources capability the skills are served through")


def _guide(tool):
    read = _post("resources/read", {"uri": "guide://" + tool})
    contents = (read.get("result", {}) or {}).get("contents", []) or []
    if len(contents) != 1:
        _fail("resources/read of guide://%s must return one content: %s" % (tool, read))
    return contents[0].get("text", "")


@e2e_test(tool="_resources", kind="read")
def test_guides_name_the_skills_of_their_tool():
    """The pointer is generated from the skill frontmatter and sits between the description and Parameters.

    Mutation thinking: a pointer appended to the guide tail is cut from the default view of a guide with
    topics; a pointer hand-written per tool or dropped from the renderer misses the exact line here; a
    pointer added to every guide shows up on get_edt_version, which no skill lists.
    """
    one = "Skill: `edt-module-address`: load it by name, or resources/read `skill://edt-module-address/SKILL.md`."
    guide = _guide("list_modules")
    if ("\n\n%s\n\n## Parameters\n" % one) not in guide:
        _fail("the list_modules guide must name its skill above Parameters: %r" % guide[:600])
    two = ("Skills: `edt-bsl-code`, `edt-module-address`: load one by name, "
           "or resources/read `skill://<name>/SKILL.md`.")
    guide = _guide("read_module_source")
    if ("\n\n%s\n\n## Parameters\n" % two) not in guide:
        _fail("the read_module_source guide must name both skills in listing order: %r" % guide[:600])
    if "skill://" in _guide("get_edt_version"):
        _fail("a tool no skill lists must not carry a skill pointer")
    assert_no_diff("reading guides must not modify the project")
