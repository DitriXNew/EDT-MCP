"""Template persistence, concurrency and binary template content (templateFile) for #730 / #707.1 / #1209."""

import hashlib
import re
import shutil
import tempfile
from pathlib import Path
from xml.etree import ElementTree

from harness import (
    PROJECT, PROJECT_DIR, call, e2e_test, assert_ok, assert_error,
    assert_error_quality, assert_contains, assert_not_contains, poll_disk_path_gone, allowed_roots, rooted,
    read_disk, assert_no_diff, tree_snapshot, assert_tree_unchanged, split_markdown_row,
)


def _hash(text):
    return hashlib.sha256(text.replace("\r\n", "\n").encode("utf-8")).hexdigest()[:16]


def _details(fqn):
    result = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": [fqn],
    })
    assert_ok(result, "template model read-back")
    return result.text


def _text_and_hash(details):
    match = re.search(r"\n(`{3,})text\n(.*?)\n\1(?:\n|$)", details, re.S)
    assert match, "details must contain a fenced text section: %r" % details
    digest = re.search(r"(?m)^contentHash: [\"']?([0-9a-f]{16})[\"']?$", details)
    assert digest, "details must publish the full-text contentHash: %r" % details
    return match.group(2), digest.group(1)


def _owner(suffix):
    name = "E2EText730" + suffix
    fqn = "DataProcessor." + name
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}),
              "create test-owned data processor")
    # Creation supports synonym/comment on this node; no template-only property is sent here.
    owner_file = "src/DataProcessors/%s/%s.mdo" % (name, name)
    assert "<name>%s</name>" % name in read_disk(owner_file)
    assert_contains(_details(fqn), name, "owner exists in model")
    return fqn, "src/DataProcessors/" + name


def _create(owner, root, name, template_type):
    fqn = owner + ".Template." + name
    result = call("create_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "templateType", "value": template_type}],
    })
    assert_ok(result, "create typed template")
    path = Path(PROJECT_DIR, root, "Templates", name, "Template.txt")
    expected = "TextDocument" if template_type in ("TextDocument", "ТекстовыйДокумент") else "SpreadsheetDocument"
    _descriptor(root, name, expected)
    return fqn, path


def _descriptor(root, name, expected):
    """Pin the inline template and its type in the owner's actual exported metadata."""
    owner_name = root.rsplit("/", 1)[-1]
    xml = ElementTree.fromstring(read_disk(root + "/" + owner_name + ".mdo"))
    definitions = [item for item in xml.findall("templates") if item.findtext("name") == name]
    assert len(definitions) == 1, "owner .mdo must contain exactly the created template"
    # SpreadsheetDocument is enum value zero and EDT omits that default on disk.
    assert definitions[0].findtext("templateType", "SpreadsheetDocument") == expected


def _cleanup(owner, root):
    assert_ok(call("delete_metadata", {
        "projectName": PROJECT, "fqn": owner, "confirm": True,
    }), "remove test-owned data processor and templates")
    assert "<dataProcessors>%s</dataProcessors>" % owner not in read_disk(
        "src/Configuration/Configuration.mdo")
    poll_disk_path_gone(root, ctx="test-owned data processor resources removed")
    _absent(owner)
    assert_no_diff("all test-owned resources and configuration references cleaned")


def _absent(fqn):
    result = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": [fqn], "assignable": True,
    })
    assert_ok(result, "per-object absence uses the in-band Errors table")
    assert_contains(result.text, "## Errors", "missing FQN is reported")
    rows = [split_markdown_row(line) for line in result.text.splitlines() if line.startswith("|")]
    assert any(len(row) == 3 and row[0] == fqn and row[1] == "ERROR"
               and "not found" in row[2].lower() for row in rows), result.text


def _template_model(fqn, expected):
    result = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": [fqn], "assignable": True,
    })
    assert_ok(result, "specific template assignable model")
    assert "## Errors" not in result.text, result.text
    assert "## Assignable properties: " + fqn in result.text, result.text
    rows = [split_markdown_row(line) for line in result.text.splitlines() if line.startswith("|")]
    assert any(len(row) == 4 and row[0] == "templateType" and row[2] == expected
               for row in rows), result.text


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_text_template_roundtrip_utf8_hash_and_stale_guard():
    owner, root = _owner("Roundtrip")
    try:
        fqn, path = _create(owner, root, "Contract", "TextDocument")
        assert path.read_bytes() == b"", "creation must create an empty Template.txt"
        assert _text_and_hash(_details(fqn)) == ("", _hash(""))
        text = '{\n  "message": "Привет, мир",\n  "version": 730\n}\n'
        written = call("template_content", {
            "method": "modify",
            "projectName": PROJECT, "fqn": fqn,
            "template": {"mode": "replace", "text": text, "expectedHash": _hash("")},
        })
        assert path.read_bytes() == text.encode("utf-8"), "exact UTF-8 bytes, no BOM, trailing LF"
        assert _text_and_hash(_details(fqn)) == (text, _hash(text))
        assert_ok(written, "write text with matching hash")
        assert written.structured["template"]["contentHash"] == _hash(text)

        before_tree = tree_snapshot()
        stale = call("template_content", {
            "method": "modify",
            "projectName": PROJECT, "fqn": fqn,
            "template": {"mode": "replace", "text": "must not replace", "expectedHash": _hash("")},
        })
        assert_tree_unchanged(before_tree, "stale expectedHash must change nothing")
        assert path.read_bytes() == text.encode("utf-8"), "stale hash leaves disk unchanged"
        assert _text_and_hash(_details(fqn)) == (text, _hash(text))
        error = assert_error(stale, "lost-update guard")
        assert_error_quality(error, names=[_hash(text)], suggests=["get_metadata_details"])
    finally:
        _cleanup(owner, root)


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_text_template_russian_type_spelling_creates_txt():
    owner, root = _owner("Russian")
    try:
        fqn, path = _create(owner, root, "ContractRu", "ТекстовыйДокумент")
        assert path.read_bytes() == b""
        assert _text_and_hash(_details(fqn)) == ("", _hash(""))
    finally:
        _cleanup(owner, root)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_text_template_retype_nonempty_refused_empty_allowed():
    owner, root = _owner("Retype")
    try:
        fqn, path = _create(owner, root, "Retype", "TextDocument")
        assert path.read_bytes() == b""
        assert _text_and_hash(_details(fqn))[0] == ""
        assert_ok(call("template_content", {
            "method": "modify",
            "projectName": PROJECT, "fqn": fqn, "template": {"mode": "replace", "text": "keep\n", "expectedSource": ""},
        }), "populate before retype")
        before = path.read_bytes()
        before_tree = tree_snapshot()
        refused = call("modify_metadata", {
            "projectName": PROJECT, "fqn": fqn,
            "properties": [{"name": "templateType", "value": "SpreadsheetDocument"}],
        })
        assert_tree_unchanged(before_tree, "non-empty text retype must change nothing")
        assert path.read_bytes() == before
        _descriptor(root, "Retype", "TextDocument")
        assert _text_and_hash(_details(fqn))[0] == "keep\n"
        assert_error_quality(assert_error(refused, "non-empty retype"),
                             names=["content"], suggests=["create_metadata"])
        assert_ok(call("template_content", {
            "method": "modify",
            "projectName": PROJECT, "fqn": fqn, "template": {"mode": "replace", "text": "", "expectedSource": "keep\n"},
        }), "clear text explicitly")
        retyped = call("modify_metadata", {
            "projectName": PROJECT, "fqn": fqn,
            "properties": [{"name": "templateType", "value": "SpreadsheetDocument"}],
        })
        mxlx = path.with_name("Template.mxlx")
        assert mxlx.is_file(), "empty retype must create spreadsheet content"
        assert not path.exists(), "old empty text resource must be removed"
        _descriptor(root, "Retype", "SpreadsheetDocument")
        assert_ok(retyped, "retype empty text template")
        # A spreadsheet payload accepted on the same FQN proves the model type changed too.
        authored = call("template_content", {
            "method": "modify",
            "projectName": PROJECT, "fqn": fqn,
            "template": {"cells": [{"row": 0, "col": 0, "text": "Retyped730"}]},
        })
        assert "Retyped730" in mxlx.read_text(encoding="utf-8")
        _template_model(fqn, "SpreadsheetDocument")
        assert_ok(authored, "author retyped spreadsheet")
    finally:
        _cleanup(owner, root)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_spreadsheet_template_empty_retype_to_text_then_cell_retype_refused():
    owner, root = _owner("Sheet")
    try:
        fqn, path = _create(owner, root, "Empty", "ТабличныйДокумент")
        mxlx = path.with_name("Template.mxlx")
        assert mxlx.is_file()
        _template_model(fqn, "SpreadsheetDocument")
        retyped = call("modify_metadata", {
            "projectName": PROJECT, "fqn": fqn,
            "properties": [{"name": "templateType", "value": "TextDocument"}],
        })
        assert path.read_bytes() == b""
        assert not mxlx.exists(), "old empty spreadsheet resource removed"
        _descriptor(root, "Empty", "TextDocument")
        assert _text_and_hash(_details(fqn)) == ("", _hash(""))
        assert_ok(retyped, "empty spreadsheet retyped to text")

        sheet_fqn, sheet_path = _create(owner, root, "Populated", "SpreadsheetDocument")
        assert_ok(call("template_content", {
            "method": "modify",
            "projectName": PROJECT, "fqn": sheet_fqn,
            "template": {"cells": [{"row": 0, "col": 0, "text": "KeepCell730"}]},
        }), "populate spreadsheet before refused retype")
        sheet_file = sheet_path.with_name("Template.mxlx")
        assert "KeepCell730" in sheet_file.read_text(encoding="utf-8")
        _descriptor(root, "Populated", "SpreadsheetDocument")
        _template_model(sheet_fqn, "SpreadsheetDocument")
        before = sheet_file.read_bytes()
        before_tree = tree_snapshot()
        refused = call("modify_metadata", {
            "projectName": PROJECT, "fqn": sheet_fqn,
            "properties": [{"name": "templateType", "value": "TextDocument"}],
        })
        assert_tree_unchanged(before_tree, "non-empty spreadsheet retype must change nothing")
        assert sheet_file.read_bytes() == before
        assert not sheet_path.exists()
        _descriptor(root, "Populated", "SpreadsheetDocument")
        _template_model(sheet_fqn, "SpreadsheetDocument")
        assert_error_quality(assert_error(refused, "non-empty spreadsheet retype"),
                             names=["content"], suggests=["create_metadata"])
    finally:
        _cleanup(owner, root)


def _scratch_file(payload):
    """A binary file under an Allowed root, as (local path, '<root>/<file>')."""
    folder = tempfile.mkdtemp(prefix="e2e_template_file_")
    path = Path(folder, "payload.bin")
    path.write_bytes(payload)
    return path, rooted(path)


def _create_binary(fqn, kind, expected_path, template_file=None, payload=None):
    arguments = {"projectName": PROJECT, "fqn": fqn,
                 "properties": [{"name": "templateType", "value": kind}]}
    if template_file is not None:
        arguments["templateFile"] = template_file
    result = call("create_metadata", arguments)
    assert_ok(result, "create " + fqn)
    # DISK FIRST: the call exports its own content before answering.
    if payload is None:
        assert not expected_path.exists(), "no templateFile: no content file is created"
        assert not list(expected_path.parent.glob("Template.*")), "no placeholder or default spreadsheet"
    else:
        assert expected_path.is_file(), "templateFile content must land at %s" % expected_path
        assert expected_path.read_bytes() == payload, "the copied content must be byte-identical"
        assert [p.name for p in expected_path.parent.glob("Template.*")] == [expected_path.name]
    assert result.structured["persisted"] is True, result.structured
    assert "templateFilePath" not in result.structured, result.structured
    message = result.structured["message"]
    if payload is None:
        assert_contains(message, "It has no content file; to supply one, create it with templateFile",
                        "the answer says the template has no content")
        assert_not_contains(message, "copied from", "no copy happened")
    else:
        assert_contains(message, "Its content was copied from " + template_file, "the answer names the source root form")
        assert_not_contains(message, "no content file", "a copied template has content")
        for _, folder in allowed_roots():
            assert_not_contains(message, folder, "the answer never prints a root folder")


def _remove_scratch(path):
    shutil.rmtree(str(path.parent), ignore_errors=True)


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_common_binary_templates_copy_template_file_or_create_no_content():
    for kind, filename, payload in (("AddIn", "Template.addin", b"PK\x03\x04e2e-addin\x00\xff"),
                                    ("BinaryData", "Template.bin", None)):
        name = "E2ECommon1209" + kind
        fqn = "CommonTemplate." + name
        folder = Path(PROJECT_DIR, "src", "CommonTemplates", name)
        source = None
        try:
            if payload is not None:
                source, template_file = _scratch_file(payload)
                _create_binary(fqn, kind, folder / filename, template_file, payload)
            else:
                _create_binary(fqn, kind, folder / filename)
            descriptor = ElementTree.parse(folder / (name + ".mdo")).getroot()
            assert descriptor.findtext("name") == name
            assert descriptor.findtext("templateType") == kind
            config = ElementTree.fromstring(read_disk("src/Configuration/Configuration.mdo"))
            assert fqn in [item.text for item in config.findall("commonTemplates")]
            _template_model(fqn, kind)
        finally:
            assert_ok(call("delete_metadata", {
                "projectName": PROJECT, "fqn": fqn, "confirm": True,
            }), "remove test-owned common template")
            poll_disk_path_gone("src/CommonTemplates/" + name, ctx="common template removed")
            _absent(fqn)
            assert_no_diff("common template and configuration reference cleaned")
            if source is not None:
                _remove_scratch(source)


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_nested_binary_templates_copy_template_file_in_both_spellings():
    owner, root = _owner("Binary1209")
    sources = []
    try:
        for kind, spelling, filename in (("AddIn", "Внешняя компонента", "Template.addin"),
                                         ("BinaryData", "ДвоичныеДанные", "Template.bin")):
            name = "Payload" + kind
            fqn = owner + ".Template." + name
            payload = ("e2e-" + kind).encode("ascii") + bytes(range(256))
            source, template_file = _scratch_file(payload)
            sources.append(source)
            _create_binary(fqn, spelling, Path(PROJECT_DIR, root, "Templates", name, filename),
                           template_file, payload)
            _descriptor(root, name, kind)
            _template_model(fqn, kind)
    finally:
        _cleanup(owner, root)
        for source in sources:
            _remove_scratch(source)


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_template_file_misuse_is_refused_before_any_write():
    owner, root = _owner("TemplateFile")
    source, template_file = _scratch_file(b"e2e-refused")
    try:
        owner_file = Path(PROJECT_DIR, root, root.rsplit("/", 1)[-1] + ".mdo")
        names = [name for name, _ in allowed_roots()]
        cases = (
            ("text template", owner + ".Template.RefusedText",
             {"properties": [{"name": "templateType", "value": "TextDocument"}], "templateFile": template_file},
             ["templateFile", "AddIn", "BinaryData"]),
            ("non-template fqn", "Catalog.E2ETemplateFileRefused",
             {"templateFile": template_file}, ["templateFile", "Catalog.E2ETemplateFileRefused"]),
            ("absolute templateFile", owner + ".Template.RefusedAbsolute",
             {"properties": [{"name": "templateType", "value": "BinaryData"}], "templateFile": str(source)},
             ["templateFile", "must be '<root>/<relative path>'"] + names),
            ("missing templateFile", owner + ".Template.RefusedMissing",
             {"properties": [{"name": "templateType", "value": "AddIn"}],
              "templateFile": template_file + ".missing"},
             ["templateFile", template_file + ".missing", "is not an existing file"]),
        )
        for ctx, fqn, extra, needles in cases:
            before = owner_file.read_bytes()
            before_tree = tree_snapshot()
            refused = call("create_metadata", dict({"projectName": PROJECT, "fqn": fqn}, **extra))
            assert_tree_unchanged(before_tree, ctx + " must create nothing")
            assert owner_file.read_bytes() == before
            error = assert_error(refused, ctx)
            for needle in needles:
                assert_contains(error, needle, ctx + " refusal")
            # Only the caller's own value may carry a folder.
            for _, folder in allowed_roots():
                assert_not_contains(error.replace(str(source), ""), folder,
                                    ctx + " refusal must not print a root folder")
            _absent(fqn)
    finally:
        _cleanup(owner, root)
        _remove_scratch(source)


@e2e_test(tool="create_metadata", kind="write-metadata")
def test_text_template_unknown_type_refused_without_creation():
    owner, root = _owner("Refused")
    try:
        for index, bad in enumerate(("NoSuchTemplateType730", "ActiveDocument")):
            fqn = owner + ".Template.Refused%d" % index
            owner_file = Path(PROJECT_DIR, root, root.rsplit("/", 1)[-1] + ".mdo")
            before = owner_file.read_bytes()
            before_tree = tree_snapshot()
            refused = call("create_metadata", {
                "projectName": PROJECT, "fqn": fqn,
                "properties": [{"name": "templateType", "value": bad}],
            })
            assert_tree_unchanged(before_tree, "unsupported type must not create anything")
            assert owner_file.read_bytes() == before
            assert not Path(PROJECT_DIR, root, "Templates", "Refused%d" % index).exists()
            _absent(fqn)
            assert_error_quality(assert_error(refused, "unsupported template type"),
                                 names=[bad], suggests=["TextDocument", "SpreadsheetDocument", "BinaryData", "AddIn"])
    finally:
        _cleanup(owner, root)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_text_template_payload_kind_mismatches_leave_content_unchanged():
    owner, root = _owner("Mismatch")
    try:
        fqn, path = _create(owner, root, "Text", "TextDocument")
        assert path.read_bytes() == b""
        before = path.read_bytes()
        before_tree = tree_snapshot()
        refused = call("template_content", {
            "method": "modify",
            "projectName": PROJECT, "fqn": fqn, "template": {"cells": []},
        })
        assert_tree_unchanged(before_tree, "cells on text must change nothing")
        assert path.read_bytes() == before
        assert _text_and_hash(_details(fqn)) == ("", _hash(""))
        assert_error_quality(assert_error(refused, "cells on text"),
                             names=["cells"], suggests=["text"])
        sheet_fqn, sheet_path = _create(owner, root, "Sheet", "SpreadsheetDocument")
        sheet_file = sheet_path.with_name("Template.mxlx")
        before_sheet = sheet_file.read_bytes()
        before_tree = tree_snapshot()
        refused = call("template_content", {
            "method": "modify",
            "projectName": PROJECT, "fqn": sheet_fqn, "template": {"text": "wrong"},
        })
        assert_tree_unchanged(before_tree, "text on spreadsheet must change nothing")
        assert sheet_file.read_bytes() == before_sheet
        assert not sheet_path.exists()
        _template_model(sheet_fqn, "SpreadsheetDocument")
        assert_error_quality(assert_error(refused, "text on spreadsheet"),
                             names=["text"], suggests=["TextDocument", "cells"])
    finally:
        _cleanup(owner, root)
