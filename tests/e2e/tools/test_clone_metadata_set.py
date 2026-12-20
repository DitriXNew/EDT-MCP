"""clone_metadata_set: a set of top objects cloned into ANOTHER project with a name-prefix swap (#1057 part 2).

Source P = TestConfiguration (seeded here, reset by the orchestrator), destination E = the extension
TestConfiguration.tests (namePrefix "tests_"; restored by _restoring_extension). Every apply checks the disk of
the destination BEFORE another MCP call; the model is read back afterwards through other tools.

Run alone: python tests/e2e/run_all.py --project TestConfiguration --filter clone_metadata_set
"""
import hashlib
import os
import re
import time
import xml.etree.ElementTree as ET

import harness
from harness import (
    module_address,
    module_file,
    call, assert_ok, assert_error, assert_error_quality, assert_contains, assert_no_diff_rel,
    e2e_test, PROJECT, PROJECT_DIR, TESTS_PROJECT, TESTS_PROJECT_REL, PROJECT_REL, REPO_ROOT,
    E2ECallTimeout, EXT_OBJECTS_PROJECT, read_fixture_file, restore_extension_fixture, settle_or_fail,
    status_porcelain_rel, diff_rel, wait_for_project_ready,
)

FROM = "E2ESet_"
TO = "tests_"
_EXT_CONFIGURATION = "src/Configuration/Configuration.mdo"
# "Справочник" and the Cyrillic prefix/names, written as escapes like the other clone tests.
_RU_CATALOG = "Справочник"
_RU_PREFIX = "ДопФункБГУ_"          # DopFunkBGU_
_RU_KIND = "Вид"                                                      # Vid
_RU_MODULE = "Модуль"                                  # Modul
_RU_METHOD = "Метод"                                        # Metod


# ----------------------------------------------------------------------------- helpers
def _set(_from=PROJECT, _to=TESTS_PROJECT, **arguments):
    return call("clone_metadata_set", {"projectName": _from, "targetProjectName": _to, **arguments})


def _seed(*steps, project=PROJECT):
    for tool, arguments, ctx in steps:
        assert_ok(call(tool, {"projectName": project, **arguments}), ctx)
    wait_for_project_ready()


def _create(fqn, ctx=None):
    return ("create_metadata", {"fqn": fqn}, ctx or "seed " + fqn)


def _ref_type(fqn, target, ctx):
    return ("modify_metadata", {"fqn": fqn, "properties": [
        {"name": "type", "value": {"types": [{"kind": "Ref", "ref": target}]}}]}, ctx)


def _module(path, source, ctx):
    return ("write_module_source", {**module_address(path), "mode": "replace", "source": source, "overwrite": True}, ctx)


def _source_bytes(path):
    with open(os.path.join(PROJECT_DIR, *path.split("/")), "rb") as stream:
        return stream.read()


def _ext_bytes(path):
    with open(os.path.join(REPO_ROOT, *TESTS_PROJECT_REL.split("/"), *path.split("/")), "rb") as stream:
        return stream.read()


def _ext_exists(path):
    return os.path.exists(os.path.join(REPO_ROOT, *TESTS_PROJECT_REL.split("/"), *path.split("/")))


def _ext_xml(path):
    return ET.fromstring(read_fixture_file(TESTS_PROJECT_REL, path))


def _ext_registered(tag, fqn):
    return fqn in [node.text for node in _ext_xml(_EXT_CONFIGURATION).findall(tag)]


def _ext_details(fqn, project=None):
    project = project or TESTS_PROJECT
    result = call("get_metadata_details", {"projectName": project, "objectFqns": [fqn], "full": True})
    assert_ok(result, "read back " + fqn + " from the model of " + project)
    return result.text


def _attribute_row(owner_fqn, attribute, project=None):
    """The owner's details row of one attribute (a member FQN is not a full-details target)."""
    text = _ext_details(owner_fqn, project)
    rows = [line for line in text.splitlines() if line.startswith("|") and ("| " + attribute + " |") in line]
    assert rows, "no row of attribute " + attribute + " in the details of " + owner_fqn + ":\n" + text
    return "\n".join(rows)


def _source_state():
    """Every file of the source project with its digest (a refusal must not write a byte there)."""
    root = os.path.join(REPO_ROOT, *PROJECT_REL.split("/"))
    state = {}
    for folder, _dirs, files in os.walk(root):
        for name in files:
            path = os.path.join(folder, name)
            with open(path, "rb") as stream:
                state[os.path.relpath(path, root)] = hashlib.sha256(stream.read()).hexdigest()
    return state


def _assert_source_unchanged(before, ctx):
    after = _source_state()
    changed = sorted(k for k in set(before) | set(after) if before.get(k) != after.get(k))
    assert not changed, "%s: %s" % (ctx, changed[:20])


def _ext_state():
    return status_porcelain_rel(TESTS_PROJECT_REL), diff_rel(TESTS_PROJECT_REL)


def _swap(text, frm=FROM, to=TO):
    """The documented rule as an independent oracle: every token (letters, digits, underscores) that starts with
    frm, compared without case, starts with to instead; everything between tokens is kept as it is."""
    def one(match):
        token = match.group(0)
        return to + token[len(frm):] if token.lower().startswith(frm.lower()) else token
    return re.sub(r"\w+", one, text)


def _prefixed_tokens(text, frm=FROM):
    """(token, 1-based line) of every token the rule rewrites."""
    found = []
    for number, line in enumerate(text.split("\n"), 1):
        for match in re.finditer(r"\w+", line):
            if match.group(0).lower().startswith(frm.lower()):
                found.append((match.group(0), number))
    return found


def _preview(settle=True, _from=PROJECT, _to=TESTS_PROJECT, **arguments):
    """A successful preview; with settle, one the destination's files and the hash hold still for 10 s on (the
    extension's model may change once more right after a seed, and the hash rightly refuses a confirm across it)."""
    def take():
        result = _set(_from, _to, **arguments)
        assert_ok(result, "clone_metadata_set preview")
        data = result.structured
        assert isinstance(data, dict) and data.get("success") is True and data["action"] == "preview", data
        assert data["contentHash"], data
        return (_ext_state(), status_porcelain_rel(PROJECT_REL)), data

    if not settle:
        return take()[1]
    deadline = time.time() + 120
    previous = take()
    while True:
        time.sleep(10)
        current = take()
        if current[0] == previous[0] and current[1]["contentHash"] == previous[1]["contentHash"]:
            return current[1]
        assert time.time() < deadline, "the fixtures kept changing for 120s after the seeds"
        previous = current


def _apply(preview, _from=PROJECT, _to=TESTS_PROJECT, **arguments):
    result = _set(_from, _to, **arguments, confirm=True, expectedHash=preview["contentHash"])
    assert_ok(result, "clone_metadata_set apply")
    data = result.structured
    assert data["action"] == "cloned" and data["persisted"] is True, data
    assert data["writtenProjects"] == [_to], "only the destination is written: %r" % data
    assert data["targetProjectName"] == _to, data
    assert data["resources"] and all(row["verified"] for row in data["resources"]), data
    return data


def _restoring_extension(ctx, body):
    try:
        body()
    except E2ECallTimeout:
        # NO cleanup: the timed-out call may still be writing these files; the orchestrator aborts.
        raise
    except BaseException:
        restore_extension_fixture(ctx)
        raise
    else:
        restore_extension_fixture(ctx)


def _refused(arguments, names, suggests, ctx):
    """A refusal of a seeded set: nothing written in either project; returns the result for field checks."""
    before_source = _source_state()
    assert_no_diff_rel(TESTS_PROJECT_REL, "the extension starts clean before " + ctx)
    result = _set(**arguments)
    message = assert_error(result, ctx)
    assert_error_quality(message, names=names, suggests=suggests, ctx=ctx)
    assert_no_diff_rel(TESTS_PROJECT_REL, ctx + " writes nothing in the extension")
    _assert_source_unchanged(before_source, ctx + " writes nothing in the source")
    return result


def _pair_seeds():
    """Catalog.E2ESet_A and Catalog.E2ESet_B reference each other: neither can be cloned alone."""
    return [_create("Catalog.E2ESet_A"), _create("Catalog.E2ESet_B"),
            _create("Catalog.E2ESet_A.Attribute.RefB"), _create("Catalog.E2ESet_B.Attribute.RefA"),
            _ref_type("Catalog.E2ESet_A.Attribute.RefB", "Catalog.E2ESet_B", "A references B"),
            _ref_type("Catalog.E2ESet_B.Attribute.RefA", "Catalog.E2ESet_A", "B references A")]


_UTIL_MODULE = (
    "// E2ESet_Util: helper of the set, see E2ESet_A\n"
    "Procedure Run() Export\n"
    "\tItem = Catalogs.E2ESet_A.CreateItem();\n"
    "\tQuery = New Query(\"SELECT Ref FROM Catalog.E2ESet_B WHERE Description = \"\"E2ESet_B\"\"\");\n"
    "\tTemplate = GetCommonTemplate(\"E2ESet_Missing\");\n"
    "\tValue = E2ESet_Missing();\n"
    "\tWrapped = MyE2ESet_Word + 1; // a longer word keeps its name\n"
    "EndProcedure\n")

_FORM_MODULE = (
    "&AtServer\n"
    "Procedure E2ESet_Fill() // fills E2ESet_Kind of E2ESet_A\n"
    "\tCatalogs.E2ESet_A.EmptyRef();\n"
    "EndProcedure\n")

_RLS = "WHERE Ref = &Param /* E2ESet_A */"


# ----------------------------------------------------------------------------- happy path
@e2e_test(tool="clone_metadata_set", kind="write-metadata")
def test_clone_set_of_a_mutual_pair_with_code_form_role_and_job():
    """A, B (reference each other), a form with a module, a common module, a scheduled job and a role are cloned
    in one call with E2ESet_ -> tests_. Disk first: folders, .mdo names, rewritten .bsl byte for byte, the role's
    rights and RLS, the job's methodName, registration; then the model: reference types point at the clones."""
    def body():
        _seed(*_pair_seeds(),
              _create("Catalog.E2ESet_A.Attribute.E2ESet_Kind"),
              _create("Catalog.E2ESet_A.Form.E2ESet_ItemForm"),
              _module(module_file("Catalogs/E2ESet_A/Forms/E2ESet_ItemForm/Module.bsl", "Catalog.E2ESet_A.Form.E2ESet_ItemForm", "Module"),
                      _FORM_MODULE, "seed the form module"),
              _create("CommonModule.E2ESet_Util"),
              _module(module_file("CommonModules/E2ESet_Util/Module.bsl", "CommonModule.E2ESet_Util", "Module"), _UTIL_MODULE, "seed the common module"),
              _create("ScheduledJob.E2ESet_Job"),
              ("modify_metadata", {"fqn": "ScheduledJob.E2ESet_Job", "properties": [
                  {"name": "methodName", "value": "CommonModule.E2ESet_Util.Run"}]}, "seed the job's method"),
              _create("Role.E2ESet_Role"),
              ("modify_metadata", {"fqn": "Role.E2ESet_Role", "rights": [
                  {"object": "Catalog.E2ESet_A", "right": "Read", "value": "set", "rls": _RLS}]}, "seed rights"))
        settle_or_fail("the set clone")
        util_path = "src/CommonModules/E2ESet_Util/Module.bsl"
        form_path = "src/Catalogs/E2ESet_A/Forms/E2ESet_ItemForm/Module.bsl"
        util_source = _source_bytes(util_path).decode("utf-8")
        form_source = _source_bytes(form_path).decode("utf-8")
        assert "E2ESet_Missing" in util_source and "MyE2ESet_Word" in util_source, "seed text must be on disk"
        util_expected = _swap(util_source)
        form_expected = _swap(form_source)
        assert util_expected != util_source and "tests_Missing" in util_expected
        assert "MyE2ESet_Word" in util_expected, "the oracle keeps a token inside a longer word"
        source_before = _source_state()
        scope = {"fqns": ["Catalog.E2ESet_A", "Catalog.E2ESet_B", "CommonModule.E2ESet_Util",
                          "ScheduledJob.E2ESet_Job", "Role.E2ESet_Role"],
                 "fromPrefix": FROM, "toPrefix": TO}

        assert_no_diff_rel(TESTS_PROJECT_REL, "the extension starts clean")
        preview = _preview(**scope)
        assert_no_diff_rel(TESTS_PROJECT_REL, "a preview writes nothing in the extension")
        _assert_source_unchanged(source_before, "a preview writes nothing in the source")
        assert preview["fromPrefix"] == FROM and preview["toPrefix"] == TO, preview
        names = {row["sourceFqn"]: row["fqn"] for row in preview["objects"]}
        assert names == {"Catalog.E2ESet_A": "Catalog.tests_A", "Catalog.E2ESet_B": "Catalog.tests_B",
                         "CommonModule.E2ESet_Util": "CommonModule.tests_Util",
                         "ScheduledJob.E2ESet_Job": "ScheduledJob.tests_Job",
                         "Role.E2ESet_Role": "Role.tests_Role"}, preview["objects"]
        assert all(row["renamed"] for row in preview["objects"]), preview["objects"]
        # The plan counts exactly the files and tokens the oracle finds in the two modules.
        expected_tokens = {util_path: len(_prefixed_tokens(util_source)), form_path: len(_prefixed_tokens(form_source))}
        planned = {row["file"].split("src/", 1)[-1]: row["tokens"] for row in preview["moduleRewrites"]}
        assert planned == {k.split("src/", 1)[-1]: v for k, v in expected_tokens.items()}, preview["moduleRewrites"]
        assert preview["renames"]["moduleFiles"] == 2, preview["renames"]
        assert preview["renames"]["moduleTokens"] == sum(expected_tokens.values()), preview["renames"]
        assert preview["renames"]["memberNames"] > 0 and preview["renames"]["modelStrings"] > 0, preview["renames"]
        # The prefixed tokens that belong to no object or member of the set are listed, at their lines: the
        # template/function name E2ESet_Missing and the form module's own procedure E2ESet_Fill (a procedure is
        # code, not metadata, so the plan rewrites it and reports it as a name nothing in the set defines).
        unmatched = preview["unmatchedPrefixedNames"]
        assert {row["name"] for row in unmatched} == {"E2ESet_Missing", "E2ESet_Fill"}, unmatched
        by_name = {}
        for row in unmatched:
            by_name.setdefault(row["name"], []).append(row)
        assert all(row["newName"] == "tests_Missing" and row["file"].endswith("E2ESet_Util/Module.bsl")
                   for row in by_name["E2ESet_Missing"]), unmatched
        assert all(row["newName"] == "tests_Fill" and row["file"].endswith("E2ESet_ItemForm/Module.bsl")
                   for row in by_name["E2ESet_Fill"]), unmatched
        assert sorted(row["line"] for row in by_name["E2ESet_Missing"]) == sorted(
            line for token, line in _prefixed_tokens(util_source) if token == "E2ESet_Missing"), unmatched
        assert sorted(row["line"] for row in by_name["E2ESet_Fill"]) == sorted(
            line for token, line in _prefixed_tokens(form_source) if token == "E2ESet_Fill"), unmatched
        assert not preview.get("unmatchedTruncated"), preview

        data = _apply(preview, **scope)
        assert {row["sourceFqn"]: row["fqn"] for row in data["objects"]} == names, data["objects"]
        rewritten = {row["file"] for row in data["resources"] if row.get("rewritten")}
        assert rewritten == {"src/CommonModules/tests_Util/Module.bsl",
                             "src/Catalogs/tests_A/Forms/tests_ItemForm/Module.bsl"}, data["resources"]
        _assert_source_unchanged(source_before, "a clone into the extension must not touch the source project")

        # Disk of the destination first.
        assert _ext_bytes("src/CommonModules/tests_Util/Module.bsl") == util_expected.encode("utf-8")
        assert _ext_bytes("src/Catalogs/tests_A/Forms/tests_ItemForm/Module.bsl") == form_expected.encode("utf-8")
        assert not _ext_exists("src/Catalogs/E2ESet_A") and not _ext_exists("src/CommonModules/E2ESet_Util"), \
            "no folder keeps the source name"
        catalog_a = _ext_xml("src/Catalogs/tests_A/tests_A.mdo")
        catalog_b = _ext_xml("src/Catalogs/tests_B/tests_B.mdo")
        assert catalog_a.findtext("name") == "tests_A" and catalog_b.findtext("name") == "tests_B"
        attributes_a = {node.findtext("name"): node for node in catalog_a.findall("attributes")}
        assert set(attributes_a) == {"tests_Kind", "RefB"}, "a member with the prefix is renamed, the others are not"
        assert attributes_a["RefB"].findtext("type/types") == "CatalogRef.tests_B"
        assert catalog_b.find("attributes").findtext("type/types") == "CatalogRef.tests_A"
        assert catalog_a.find("forms/name").text == "tests_ItemForm"
        assert _ext_exists("src/Catalogs/tests_A/Forms/tests_ItemForm/Form.form")
        job = _ext_xml("src/ScheduledJobs/tests_Job/tests_Job.mdo")
        assert job.findtext("methodName") == "CommonModule.tests_Util.Run", ET.tostring(job, encoding="unicode")
        rights = _ext_xml("src/Roles/tests_Role/Rights.rights")
        row = next(node for node in rights.findall("{*}object") if node.findtext("{*}name") == "Catalog.tests_A")
        assert row.findtext("{*}right/{*}restrictionByCondition/{*}condition") == "WHERE Ref = &Param /* tests_A */"
        for tag, fqn in (("catalogs", "Catalog.tests_A"), ("catalogs", "Catalog.tests_B"),
                         ("commonModules", "CommonModule.tests_Util"), ("scheduledJobs", "ScheduledJob.tests_Job"),
                         ("roles", "Role.tests_Role")):
            assert _ext_registered(tag, fqn), fqn + " is not registered in the extension's Configuration.mdo"
        assert not _ext_registered("defaultRoles", "Role.tests_Role"), "a clone never joins defaultRoles"

        # Then the model, through another tool: the links between the clones point at the clones.
        details = _attribute_row("Catalog.tests_A", "RefB")
        assert_contains(details, "CatalogRef.tests_B", "A's reference now targets the clone of B")
        assert "E2ESet_B" not in details, details
        assert_contains(_attribute_row("Catalog.tests_B", "RefA"), "CatalogRef.tests_A", "B targets the clone of A")
        listing = call("get_metadata_objects", {"projectName": TESTS_PROJECT, "metadataType": "Catalog", "limit": 1000})
        assert_ok(listing, "list the extension's catalogs")
        assert "tests_A" in listing.text and "tests_B" in listing.text and "E2ESet_" not in listing.text, listing.text
    _restoring_extension("a set clone with code, form, job and role", body)


@e2e_test(tool="clone_metadata_set", kind="write-metadata")
def test_clone_set_with_a_cyrillic_prefix_and_lowercase_code():
    """The prefix is compared without case and Cyrillic works: ДопФункБГУ_ -> tests_ in names, paths and code."""
    def body():
        catalog = _RU_PREFIX + _RU_KIND
        module = _RU_PREFIX + _RU_MODULE
        code = ("// %s\nProcedure Run() Export\n\t%s.%s.EmptyRef();\n\t%s.%s();\nEndProcedure\n" % (
            module, _RU_CATALOG, catalog, module.lower(), _RU_METHOD))
        _seed(_create("Catalog." + catalog), _create("CommonModule." + module),
              _module(module_file("CommonModules/%s/Module.bsl" % module, "CommonModule." + module, "Module"), code, "seed the Cyrillic module"))
        settle_or_fail("the Cyrillic set clone")
        source_text = _source_bytes("src/CommonModules/%s/Module.bsl" % module).decode("utf-8")
        assert module.lower() in source_text, "the lowercase token must be on disk"
        expected = _swap(source_text, frm=_RU_PREFIX)
        assert "tests_" + _RU_MODULE.lower() in expected and "tests_" + _RU_KIND in expected, expected
        source_before = _source_state()
        scope = {"fqns": ["CommonModule." + module, _RU_CATALOG + "." + catalog],
                 "fromPrefix": _RU_PREFIX, "toPrefix": TO}
        preview = _preview(**scope)
        data = _apply(preview, **scope)
        assert {row["fqn"] for row in data["objects"]} == {"Catalog.tests_" + _RU_KIND,
                                                           "CommonModule.tests_" + _RU_MODULE}, data["objects"]
        _assert_source_unchanged(source_before, "the Cyrillic clone must not touch the source project")
        assert _ext_bytes("src/CommonModules/tests_%s/Module.bsl" % _RU_MODULE) == expected.encode("utf-8")
        assert _ext_xml("src/Catalogs/tests_%s/tests_%s.mdo" % (_RU_KIND, _RU_KIND)).findtext("name") == \
            "tests_" + _RU_KIND
        assert _ext_registered("commonModules", "CommonModule.tests_" + _RU_MODULE)
        assert_contains(_ext_details("Catalog.tests_" + _RU_KIND), "tests_" + _RU_KIND, "the clone is readable")
    _restoring_extension("a Cyrillic set clone", body)


_PAIR_A = "tests_PairA"
_PAIR_B = "tests_PairB"


def _extension_pair_seeds():
    """Two own objects of the EXTENSION that reference each other. Their names are free in its base, so they can
    be cloned into the base unchanged (a clone into the extension with the same names would repeat the base's)."""
    pairs = ((_PAIR_A, _PAIR_B, "LinkB"), (_PAIR_B, _PAIR_A, "LinkA"))
    # Both objects first: a reference type resolves its target when it is set.
    steps = [_create("Catalog." + name) for name, _other, _link in pairs]
    for name, other, link in pairs:
        fqn = "Catalog.%s.Attribute.%s" % (name, link)
        steps += [_create(fqn), _ref_type(fqn, "Catalog." + other, name + " references " + other)]
    return steps


def _base_xml(path):
    return ET.fromstring(read_fixture_file(PROJECT_REL, path))


@e2e_test(tool="clone_metadata_set", kind="write-metadata")
def test_clone_set_without_prefixes_keeps_the_names():
    """Without a prefix pair the set is cloned as it is: a mutual pair of the extension's own objects arrives whole
    in the base configuration, names unchanged (the destination must not hold the names: a clone of the base's
    objects into its own extension would repeat them, which another test refuses)."""
    def body():
        _seed(*_extension_pair_seeds(), project=TESTS_PROJECT)
        settle_or_fail("the plain set clone")
        extension_before = _ext_state()
        scope = {"fqns": ["Catalog." + _PAIR_B, "Catalog." + _PAIR_A]}
        preview = _preview(_from=TESTS_PROJECT, _to=PROJECT, **scope)
        assert not any(row["renamed"] for row in preview["objects"]), preview["objects"]
        assert preview["renames"]["moduleTokens"] == 0, preview["renames"]
        assert preview["targetProjectName"] == PROJECT, preview
        data = _apply(preview, _from=TESTS_PROJECT, _to=PROJECT, **scope)
        assert {row["fqn"] for row in data["objects"]} == {"Catalog." + _PAIR_A, "Catalog." + _PAIR_B}, data["objects"]
        assert _ext_state() == extension_before, "the clone out of the extension must not touch it"
        for name, other, link in ((_PAIR_A, _PAIR_B, "LinkB"), (_PAIR_B, _PAIR_A, "LinkA")):
            root = _base_xml("src/Catalogs/%s/%s.mdo" % (name, name))
            assert root.findtext("name") == name
            assert root.find("objectBelonging") is None, "a plain object of the base, not an own one of the extension"
            attributes = {node.findtext("name"): node for node in root.findall("attributes")}
            assert set(attributes) == {link}, attributes
            assert attributes[link].findtext("type/types") == "CatalogRef." + other
            configuration = [node.text for node in _base_xml(_EXT_CONFIGURATION).findall("catalogs")]
            assert "Catalog." + name in configuration, name + " is not registered in the base's Configuration.mdo"
        details = _attribute_row("Catalog." + _PAIR_A, "LinkB", PROJECT)
        assert_contains(details, "CatalogRef." + _PAIR_B, "the link between the unrenamed clones")
        assert_contains(_attribute_row("Catalog." + _PAIR_B, "LinkA", PROJECT),
                        "CatalogRef." + _PAIR_A, "the reverse link between the unrenamed clones")
    _restoring_extension("a set clone without a rename", body)


@e2e_test(tool="clone_metadata_set", kind="write-metadata")
def test_clone_set_with_an_empty_common_picture():
    """CommonPicture is a member kind. create_metadata only makes a picture WITHOUT content, so this proves the
    kind, the name swap and the registration; picture BYTES are covered by the unit tests of the picture plan
    (no fixture picture is committed)."""
    def body():
        _seed(_create("CommonPicture.E2ESet_Pic"))
        settle_or_fail("the picture set clone")
        source_before = _source_state()
        scope = {"fqns": ["CommonPicture.E2ESet_Pic"], "fromPrefix": FROM, "toPrefix": TO}
        data = _apply(_preview(**scope), **scope)
        assert [row["fqn"] for row in data["objects"]] == ["CommonPicture.tests_Pic"], data["objects"]
        _assert_source_unchanged(source_before, "the picture clone must not touch the source project")
        assert _ext_xml("src/CommonPictures/tests_Pic/tests_Pic.mdo").findtext("name") == "tests_Pic"
        assert _ext_registered("commonPictures", "CommonPicture.tests_Pic")
    _restoring_extension("a set clone of a picture", body)


# ----------------------------------------------------------------------------- refusals
@e2e_test(tool="clone_metadata_set", kind="write-metadata")
def test_clone_set_refuses_without_a_member_of_a_mutual_pair():
    """A references B and B references A: either alone is refused and names the missing object, the
    structured fields say which source object to add, and nothing is written in either project. Once with a
    prefix swap (configuration -> extension) and once without (the extension's own pair -> the base), because
    a clone into the extension that keeps the names is refused earlier, as a repeat of the base's names."""
    def body():
        _seed(*_pair_seeds())
        _seed(*_extension_pair_seeds(), project=TESTS_PROJECT)
        settle_or_fail("the missing member refusal")
        cases = [
            (PROJECT, TESTS_PROJECT, {"fromPrefix": FROM, "toPrefix": TO}, "Catalog.E2ESet_A", "Catalog.E2ESet_B",
             "with prefixes"),
            (PROJECT, TESTS_PROJECT, {"fromPrefix": FROM, "toPrefix": TO}, "Catalog.E2ESet_B", "Catalog.E2ESet_A",
             "with prefixes"),
            (TESTS_PROJECT, PROJECT, {}, "Catalog." + _PAIR_A, "Catalog." + _PAIR_B, "without prefixes"),
            (TESTS_PROJECT, PROJECT, {}, "Catalog." + _PAIR_B, "Catalog." + _PAIR_A, "without prefixes"),
        ]
        for source, target, swap, present, missing, how in cases:
            ctx = "the set without %s %s" % (missing, how)
            source_before = _source_state()
            extension_before = _ext_state()
            result = _set(source, target, fqns=[present], **swap)
            message = assert_error(result, ctx)
            assert_error_quality(message, names=[missing, target], suggests=["fqns", "preview again"], ctx=ctx)
            assert _ext_state() == extension_before, ctx + " writes nothing in the extension"
            _assert_source_unchanged(source_before, ctx + " writes nothing in the base configuration")
            assert result.structured["missingReferences"] == [missing], result.structured
            assert result.structured["addToSet"] == [missing], result.structured
    _restoring_extension("a missing member refusal", body)


@e2e_test(tool="clone_metadata_set", kind="write-metadata")
def test_clone_set_refuses_name_collisions():
    """Two members of one owner that the swap makes equal, two top objects that become one name, and a name that
    is already taken in the destination are all refused before any write, with advice that fits this tool."""
    _seed(_create("Catalog.E2ESet_Dup"),
          _create("Catalog.E2ESet_Dup.Attribute.E2ESet_Code"), _create("Catalog.E2ESet_Dup.Attribute.tests_Code"),
          _create("Catalog.E2ESet_X"), _create("Catalog.tests_X"),
          _create("Catalog.E2ESet_ExtOnly"))
    settle_or_fail("the name collision refusals")
    swap = {"fromPrefix": FROM, "toPrefix": TO}
    _refused({"fqns": ["Catalog.E2ESet_Dup"], **swap}, names=["Catalog.E2ESet_Dup", "E2ESet_Code", "tests_Code"],
             suggests=["would both be named", "toPrefix"], ctx="two members that become one name")
    _refused({"fqns": ["Catalog.E2ESet_X", "Catalog.tests_X"], **swap},
             names=["Catalog.E2ESet_X", "Catalog.tests_X", "Catalog.tests_X"], suggests=["would both be named"],
             ctx="two top objects that become one name")
    taken = _refused({"fqns": ["Catalog.E2ESet_ExtOnly"], **swap},
                     names=["Catalog.tests_ExtOnly", "already exists", TESTS_PROJECT],
                     suggests=["toPrefix", "fqns"], ctx="a name taken in the destination")
    assert "newName" not in taken.error_text(), "this tool has no newName parameter: " + taken.error_text()


@e2e_test(tool="clone_metadata_set", kind="write-metadata")
def test_clone_set_refuses_a_stale_or_missing_expected_hash():
    """A source change after the preview, a made-up hash and a missing hash are refused; the destination stays
    untouched and a fresh preview then applies."""
    def body():
        _seed(*_pair_seeds())
        settle_or_fail("the stale hash refusal")
        scope = {"fqns": ["Catalog.E2ESet_A", "Catalog.E2ESet_B"], "fromPrefix": FROM, "toPrefix": TO}
        preview = _preview(**scope)
        _seed(_create("Catalog.E2ESet_A.Attribute.E2ESetLate"))
        settle_or_fail("the source drift")
        before_source = _source_state()
        for hash_value, ctx in ((preview["contentHash"], "a hash of the preview taken before the source changed"),
                                ("0" * 64, "a made-up hash")):
            message = assert_error(_set(**scope, confirm=True, expectedHash=hash_value), ctx)
            assert_error_quality(message, names=["expectedHash"], suggests=["without confirm"], ctx=ctx)
            assert_no_diff_rel(TESTS_PROJECT_REL, ctx + " writes nothing in the extension")
        missing = assert_error(_set(**scope, confirm=True), "confirm without expectedHash")
        assert_error_quality(missing, names=["expectedHash"], suggests=["preview"], ctx="confirm without expectedHash")
        assert_no_diff_rel(TESTS_PROJECT_REL, "a refused confirm writes nothing in the extension")
        _assert_source_unchanged(before_source, "refused confirms write nothing in the source")
        fresh = _preview(**scope)
        assert fresh["contentHash"] != preview["contentHash"], "the hash must cover the changed source"
        data = _apply(fresh, **scope)
        assert {row["fqn"] for row in data["objects"]} == {"Catalog.tests_A", "Catalog.tests_B"}, data["objects"]
        assert "E2ESetLate" in [node.findtext("name") for node in
                                _ext_xml("src/Catalogs/tests_A/tests_A.mdo").findall("attributes")]
    _restoring_extension("a stale hash refusal", body)


@e2e_test(tool="clone_metadata_set", kind="read")
def test_clone_set_negative_contract():
    """Request-level refusals: each names the bad value and the next step; none needs a seed and none writes."""
    before_source = _source_state()
    base = {"fqns": ["Catalog.E2ESet_A"]}

    def refused(arguments, names, suggests, ctx, project=PROJECT):
        result = call("clone_metadata_set", {"projectName": project, "targetProjectName": TESTS_PROJECT,
                                             **arguments})
        assert_error_quality(assert_error(result, ctx), names=names, suggests=suggests, ctx=ctx)

    refused({**base, "fromPrefix": FROM}, ["fromPrefix", "toPrefix"], ["together"], "only fromPrefix")
    refused({**base, "toPrefix": TO}, ["fromPrefix", "toPrefix"], ["together"], "only toPrefix")
    refused({**base, "fromPrefix": FROM, "toPrefix": FROM.upper()}, [FROM], ["Omit both"], "equal prefixes")
    refused({**base, "fromPrefix": "1bad", "toPrefix": TO}, ["1bad"], ["identifier"], "an invalid prefix")
    refused({**base, "confirm": True}, ["expectedHash"], ["preview"], "confirm without a hash")
    refused({"fqns": ["Catalog.E2ESet_A", _RU_CATALOG + ".E2ESet_A"]}, ["E2ESet_A"], ["once"],
            "the same object in English and Russian")
    refused({"fqns": ["Subsystem.Subsystem"]}, ["Subsystem.Subsystem"], ["Type is one of"], "an unsupported kind")
    refused({"fqns": ["E2ESet_A"]}, ["E2ESet_A"], ["Type.Name"], "an fqn without a type")
    refused({"fqns": []}, ["fqns"], [], "an empty fqns")
    refused({"fqns": ["Catalog.E2ESet_A"], "targetProjectName": PROJECT}, [PROJECT, "targetProjectName"],
            ["clone_metadata_object"], "the same project")
    refused({"fqns": ["Catalog.E2ESet_A"], "targetProjectName": "NoSuchProject_e2e"}, ["NoSuchProject_e2e"],
            ["list_projects"], "an unknown destination")
    refused(base, ["NoSuchProject_e2e"], ["list_projects"], "an unknown source", project="NoSuchProject_e2e")
    refused({"fqns": ["Catalog.E2ESet_A"], "targetProjectName": EXT_OBJECTS_PROJECT}, [EXT_OBJECTS_PROJECT],
            ["configuration or extension project"], "an external-objects destination")
    too_many = ["Catalog.E2ESet_N%d" % number for number in range(101)]
    refused({"fqns": too_many}, ["101", "100"], ["several calls"], "more than 100 objects")
    # A source that does not exist is refused by the preview, naming the object.
    refused({"fqns": ["Catalog.E2ESet_NoSuchObject"]}, ["Catalog.E2ESet_NoSuchObject"], [], "an unknown object")
    result = call("clone_metadata_set", {"projectName": PROJECT, "fqns": ["Catalog.E2ESet_A"]})
    assert_error_quality(assert_error(result, "a missing targetProjectName"), names=["targetProjectName"],
                         suggests=[], ctx="a missing targetProjectName")
    assert_no_diff_rel(TESTS_PROJECT_REL, "request refusals write nothing in the extension")
    _assert_source_unchanged(before_source, "request refusals write nothing in the source")


# ----------------------------------------------------------------------------- owned templates (#1399)
_TEMPLATE = "Catalog.Catalog.Template.tests_E2ETpl"
_TEMPLATE_FILE = "src/Catalogs/Catalog/Templates/tests_E2ETpl/Template.mxlx"
# "Справочник.Catalog.Макет.tests_E2ETpl": both type tokens in Russian.
_RU_TEMPLATE = "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.Catalog.\u041c\u0430\u043a\u0435\u0442.tests_E2ETpl"


def _own_template_seeds(fqn, text):
    return [("create_metadata", {"fqn": fqn}, "seed the own template " + fqn),
            ("template_content", {"method": "modify", "fqn": fqn,
                                  "template": {"cells": [{"row": 0, "col": 0, "text": text}]}}, "fill " + fqn)]


def _template_names(owner_path, read):
    return [node.findtext("name") for node in read(owner_path).findall("templates")]


@e2e_test(tool="clone_metadata_set", kind="write-metadata")
def test_clone_set_of_an_owned_template_into_its_owner_in_another_project():
    """An own template of the extension, inside the adopted Catalog.Catalog, is cloned into the same owner of the
    base configuration: the base owner lists it, its content is byte-equal and reads back; addressed with Russian
    type tokens. A second clone of the same template is refused: clone never overwrites a template."""
    def body():
        _seed(*_own_template_seeds(_TEMPLATE, "E2E template 1399"), project=TESTS_PROJECT)
        settle_or_fail("the owned template clone")
        extension_before = _ext_state()
        scope = {"fqns": [_RU_TEMPLATE]}
        preview = _preview(_from=TESTS_PROJECT, _to=PROJECT, **scope)
        assert [row["fqn"] for row in preview["objects"]] == [_TEMPLATE], preview["objects"]
        assert "tests_E2ETpl" not in _template_names("src/Catalogs/Catalog/Catalog.mdo", _base_xml)
        data = _apply(preview, _from=TESTS_PROJECT, _to=PROJECT, **scope)
        assert [row["fqn"] for row in data["objects"]] == [_TEMPLATE], data["objects"]
        assert "templateOwners" not in data, data
        assert _source_bytes(_TEMPLATE_FILE) == _ext_bytes(_TEMPLATE_FILE), "the content is copied byte for byte"
        assert "tests_E2ETpl" in _template_names("src/Catalogs/Catalog/Catalog.mdo", _base_xml)
        assert _ext_state() == extension_before, "the clone out of the extension must not touch it"
        read = call("template_content", {"method": "read", "projectName": PROJECT, "fqn": _TEMPLATE})
        assert_ok(read, "read the cloned template from the base model")
        assert [cell.get("text") for cell in read.structured["template"]["cells"]] == ["E2E template 1399"]

        settle_or_fail("the repeated owned template clone")
        before_source = _source_state()
        again = assert_error(_set(TESTS_PROJECT, PROJECT, fqns=[_TEMPLATE]), "a template the owner already has")
        assert_error_quality(again, names=[_TEMPLATE, PROJECT, "already exists"], suggests=["delete_metadata"],
                             ctx="a template the owner already has")
        _assert_source_unchanged(before_source, "the refusal writes nothing in the base")
    _restoring_extension("an owned template clone", body)


@e2e_test(tool="clone_metadata_set", kind="write-metadata")
def test_clone_set_refuses_owned_templates_it_cannot_carry():
    """Before any write: a base template into the extension whose adopted owner inherits its name, an own template
    whose owner the destination lacks, and an adopted template into a project that is not an extension of its base."""
    def body():
        _seed(_create("Catalog.Catalog.Template.E2EBaseTpl"))
        _seed(*_own_template_seeds("Catalog.tests_ExtOnly.Template.tests_E2ETpl", "own owner"), project=TESTS_PROJECT)
        assert_ok(call("adopt_metadata_object", {"projectName": PROJECT, "extensionProjectName": TESTS_PROJECT,
                                                 "fqn": "Catalog.Catalog.Template.Invoice"}), "adopt a base template")
        wait_for_project_ready()
        settle_or_fail("the owned template refusals")
        cases = [
            (PROJECT, TESTS_PROJECT, "Catalog.Catalog.Template.E2EBaseTpl",
             ["Catalog.Catalog.Template.E2EBaseTpl", "base configuration"], ["adopt_metadata_object"]),
            (TESTS_PROJECT, PROJECT, "Catalog.tests_ExtOnly.Template.tests_E2ETpl",
             ["Catalog.tests_ExtOnly", PROJECT], ["create_metadata", "preview again"]),
            (TESTS_PROJECT, PROJECT, "Catalog.Catalog.Template.Invoice",
             ["Catalog.Catalog.Template.Invoice", "is not an extension", PROJECT],
             ["targetProjectName", "adopt_metadata_object"]),
        ]
        for source, target, fqn, names, suggests in cases:
            ctx = "%s from %s into %s" % (fqn, source, target)
            source_before = _source_state()
            extension_before = _ext_state()
            message = assert_error(_set(source, target, fqns=[fqn]), ctx)
            assert_error_quality(message, names=names, suggests=suggests, ctx=ctx)
            assert _ext_state() == extension_before, ctx + " writes nothing in the extension"
            _assert_source_unchanged(source_before, ctx + " writes nothing in the base configuration")
    _restoring_extension("owned template refusals", body)


_EXT_B = "tests_ExtB1399"
_INVOICE = "Catalog.Catalog.Template.Invoice"
_INVOICE_FILE = "src/Catalogs/Catalog/Templates/Invoice/Template.mxlx"
_RU_INVOICE = "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.Catalog.\u041c\u0430\u043a\u0435\u0442.Invoice"


def _tree_state(root):
    """Every file under root with its digest."""
    state = {}
    for folder, _dirs, files in os.walk(root):
        for name in files:
            path = os.path.join(folder, name)
            with open(path, "rb") as stream:
                state[os.path.relpath(path, root)] = hashlib.sha256(stream.read()).hexdigest()
    return state


@e2e_test(tool="clone_metadata_set", kind="write-metadata")
def test_clone_set_of_an_adopted_template_into_another_extension():
    """An adopted template whose content the extension replaced is cloned into a second extension of the same base
    that has adopted neither it nor its owner: the owner and the template are adopted there, the template content is
    marked Extended, the content file is byte-equal to the source's and reads back the replaced cell; addressed with
    Russian type tokens. A second clone is refused (clone never overwrites) and writes nothing."""
    extension_b = PROJECT + "." + _EXT_B
    call("delete_project", {"projectName": extension_b, "deleteContent": True, "confirm": True})
    created = False

    def body():
        nonlocal created
        assert_ok(call("create_project", {"projectKind": "extension", "name": _EXT_B, "baseProjectName": PROJECT}),
                  "create the second extension")
        created = True
        assert_ok(call("adopt_metadata_object", {"projectName": PROJECT, "extensionProjectName": TESTS_PROJECT,
                                                 "fqn": _INVOICE}), "adopt the base template into the extension")
        _seed(("template_content", {"method": "modify", "fqn": _INVOICE, "template": {
            "cells": [{"row": 0, "col": 0, "text": "Replaced 1399"}]}}, "replace the adopted content"),
              project=TESTS_PROJECT)
        settle_or_fail("the adopted template clone")
        root_b = harness.default_project_dir(extension_b)
        owner_b = os.path.join(root_b, "src", "Catalogs", "Catalog", "Catalog.mdo")
        assert not os.path.exists(owner_b), "the second extension starts without the owner"
        extension_before = _ext_state()
        base_before = _source_state()

        scope = {"fqns": [_RU_INVOICE]}
        preview = _preview(_from=TESTS_PROJECT, _to=extension_b, **scope)
        assert [(row["fqn"], row.get("adopted")) for row in preview["objects"]] == [(_INVOICE, True)], preview
        assert not os.path.exists(owner_b), "the preview writes nothing"
        data = _apply(preview, _from=TESTS_PROJECT, _to=extension_b, **scope)
        assert [row["fqn"] for row in data["objects"]] == [_INVOICE], data["objects"]
        assert [row["file"] for row in data["resources"]] == [_INVOICE_FILE], data["resources"]
        assert "templateOwners" not in data and "registrations" not in data, data
        assert data["persisted"] is True, data

        with open(os.path.join(root_b, *_INVOICE_FILE.split("/")), "rb") as stream:
            assert stream.read() == _ext_bytes(_INVOICE_FILE), "the content is the source's, byte for byte"
        owner = ET.parse(owner_b).getroot()
        assert owner.findtext("objectBelonging") == "Adopted", "the owner is adopted by the clone"
        templates = [node for node in owner.findall("templates") if node.findtext("name") == "Invoice"]
        assert len(templates) == 1 and templates[0].findtext("objectBelonging") == "Adopted", \
            ET.tostring(owner, encoding="unicode")
        assert templates[0].find("extension").findtext("template") == "Extended", "the content is the extension's"
        read = call("template_content", {"method": "read", "projectName": extension_b, "fqn": _INVOICE})
        assert_ok(read, "read the cloned content from the model of the second extension")
        assert read.structured["template"]["cells"][0].get("text") == "Replaced 1399", read.structured
        assert _ext_state() == extension_before, "the clone out of the extension must not touch it"
        _assert_source_unchanged(base_before, "the clone writes nothing in the base configuration")

        settle_or_fail("the repeated adopted template clone")
        state_b = _tree_state(root_b)
        again = assert_error(_set(TESTS_PROJECT, extension_b, fqns=[_INVOICE]), "a template already adopted")
        assert_error_quality(again, names=[_INVOICE, extension_b, "never overwrites"], suggests=["delete_metadata"],
                             ctx="a template already adopted")
        assert _tree_state(root_b) == state_b, "the refusal writes nothing in the second extension"

    try:
        _restoring_extension("an adopted template clone", body)
    finally:
        if created:
            assert_ok(call("delete_project", {"projectName": extension_b, "deleteContent": True, "confirm": True}),
                      "remove the second extension")


@e2e_test(tool="clone_metadata_set", kind="read")
def test_clone_set_owned_template_request_refusals():
    """Owned templates and top objects in one call, and a prefix pair with templates, are refused before any
    project is read."""
    def refused(arguments, names, suggests, ctx):
        result = call("clone_metadata_set", {"projectName": TESTS_PROJECT, "targetProjectName": PROJECT,
                                             **arguments})
        assert_error_quality(assert_error(result, ctx), names=names, suggests=suggests, ctx=ctx)

    refused({"fqns": [_TEMPLATE, "Catalog.tests_ExtOnly"]}, ["Type.Owner.Template.Name"], ["two calls"],
            "templates mixed with top objects")
    refused({"fqns": [_TEMPLATE], "fromPrefix": "tests_", "toPrefix": "E2E_"}, ["fromPrefix"], ["Omit both"],
            "a prefix pair with templates")
    assert_no_diff_rel(TESTS_PROJECT_REL, "request refusals write nothing in the extension")
