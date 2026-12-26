"""
e2e tests for rename_metadata_object (kind: write-metadata).

The tool renames a metadata object (or a nested attribute) with full refactoring:
it updates references in BSL code, forms and other metadata. ResponseType is
MARKDOWN, so the tool body is in r.text (NOT r.structured).

TWO-PHASE CONTRACT (RenameMetadataObjectTool + MetadataRenameService):
  * confirm absent/false  -> PREVIEW only. Emits YAML "action: preview", a contentHash, a
    "## Change Points" table and "> To execute, call with `confirm=true`."
    The model is NOT mutated.
  * confirm=true          -> EXECUTE. Performs every enabled change point. Emits
    YAML "action: executed" and "# Rename Completed".

HOW THE EFFECT IS VERIFIED (two ways — the model AND the disk):
  PRIMARY: MODEL READ-BACK over the wire —
    - object rename  -> get_metadata_objects: NEW name present, OLD name absent.
    - attribute rename -> get_metadata_details(full=true): the renamed attribute
      row appears in the Attributes table, the old one is gone.
  ON DISK: a rename persists richly (the folder/.mdo are renamed Calc/ -> Compute/,
  the old .mdo deleted, Configuration.mdo's collection reference updated). The
  object-rename happy test additionally asserts WHAT changed on disk via
  poll_diff_contains — the Configuration collection element gains the new FQN AND the
  renamed object's own .mdo carries <name>Compute</name> (the export lags ~1-2s, hence
  poll). assert_no_diff() is NOT the happy-path guardrail (a rename legitimately
  changes the tree); it IS used on PREVIEW / REJECTED / NEGATIVE calls — a call that
  must not mutate must leave the working tree clean.

  The orchestrator runs reset_model() (clean_project, which refreshes the model
  from disk and discards the unsaved rename) AFTER each write-metadata test, so
  every test starts from the committed baseline. This test does NOT manage reset.

BOUNDED WAIT (issue #365): the cascade runs on EDT's UI thread and the call waits for
it with a deadline, exposed as `timeout` (seconds, default 374, clamped 60..374). On
expiry the call returns an error naming the stage the rename reached instead of hanging
the wire. Only the wire contract is testable here — see the section near the bottom.

Whole-call error matrix (server sets isError via ToolResult.error):
  - missing projectName / objectFqn / newName -> "<name> is required" (+ usage)
  - non-existent project                      -> "Project not found: <name>"
  - non-existent / malformed object FQN       -> "Object not found: <fqn>. ..."

NOTE on substring matching: ToolResult.toJson() HTML-escapes the apostrophe and
'>' in the JSON error channel, so negative assertions only match delimiter-free
substrings (e.g. "is required", "not found", "Attribute"), never raw quoted
fragments such as 'Catalog.Products'.

Fixture (TestConfiguration, English Names): Catalog.Catalog (attribute "Attribute"),
CommonModule.Error / OK / Calc. Cascade-only modules (dedicated, do not perturb the
count-asserted objects): CommonModule.CascadeEn (English Name) and CommonModule.Вычисление
(Russian Name), both called from CommonModule.CascadeUser — see the cascade section.
"""

import time
import xml.etree.ElementTree as ET

from harness import (
    module_address,
    module_file,
    rename_call,
    call,
    assert_configuration_list_settled,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_no_diff,
    poll_diff_contains,
    poll_disk_contains,
    poll_disk_lacks,
    read_disk,
    poll_disk_path_gone,
    tree_snapshot,
    assert_tree_unchanged,
    settle_or_fail,
    split_markdown_row,
    e2e_test,
    E2ESkip,
    PROJECT,
)


# ──────────────────────────────────────────────────────────────────────────────
# Read-back helpers (model truth over the wire — the primary verification)
# ──────────────────────────────────────────────────────────────────────────────

def _settle_before_rename():
    """Drain EDT's derived-data queue BEFORE a test starts a real rename.

    This test file is the single biggest source of red e2e runs: the common-module rename failed
    in 4 of the last 12 master runs, always the same way ("Renaming ... did not finish within 420
    seconds"), while passing in ~6s on the runs in between. That bimodality is the whole diagnosis
    - it is not the rename that is slow, it is the DERIVED-DATA PIPELINE it has to drain first.
    The orchestrator git-reverts the fixture before every test, EDT notices those files and starts
    recomputing, and a rename fired into that recompute ends up waiting for it from inside its own
    budget. So the deeper the PRECEDING test's diff, the likelier THIS one times out - on a cold
    shared runner most of all.

    Draining the queue before starting the clock costs seconds when there is nothing to drain and
    removes the coin flip when there is. It is NOT a timeout bump: 420s is the tool's own budget
    for a rename, and these failures are not renames that needed longer, they are renames that
    started too early. (resync_to_disk's happy path had the same flake and stopped failing once it
    got the same precondition.)

    Only for tests that actually EXECUTE a rename. A refused one - a bad FQN, a missing argument,
    a designer-owned child - never reaches the engine, so it has no pipeline to wait for and
    settling first would just spend time to prove nothing.

    Goes through settle_or_fail, which honours the wait's VERDICT. Calling the bare
    wait_for_project_ready and dropping its answer would start the rename into the very state this
    precondition exists to avoid - looking fixed while behaving exactly as before.
    """
    settle_or_fail("a rename (it waits for the derived-data drain inside its own 420s budget)")


def _commonmodule_names(name_filter=None):
    """Return the get_metadata_objects MARKDOWN body for the commonModules family.

    Filtered to commonModules so only CommonModule rows appear; the Name column is
    the first cell of each row, so a row marker "| <Name> " uniquely identifies a
    present object regardless of substring collisions in type tokens.
    """
    args = {"projectName": PROJECT, "metadataType": "commonModules"}
    if name_filter is not None:
        args["nameFilter"] = name_filter
    r = call("get_metadata_objects", args)
    assert_ok(r, "read-back: list commonModules")
    return r.text


def _catalog_names():
    r = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": "catalogs"})
    assert_ok(r, "read-back: list catalogs")
    return r.text


# ──────────────────────────────────────────────────────────────────────────────
# Happy path — EXECUTE (confirm=true): object rename, verified by model read-back
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_confirm_renames_common_module_and_readback_shows_new_name():
    _settle_before_rename()  # the flake this file is known for — see the helper
    # Keep this target out of the extension fixture's BSL. Renaming a referenced module makes EDT
    # rewrite and re-index extension code; that cross-project work can exceed the settle budget on
    # a slow runner. Metadata-only adoption is tolerable. DrySignal and Compute share no substring,
    # so the old row-marker absence check stays unambiguous.
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.DrySignal",
        "newName": "Compute",
        "confirm": True,
    })
    assert_ok(r, "execute rename CommonModule.DrySignal -> Compute")
    # Execute-mode markers (performRename): YAML action + completion header.
    assert_contains(r.text, "action: executed", "execute mode must emit YAML action: executed")
    assert_not_contains(r.text, "# Rename Failed: ")
    assert_not_contains(r.text, "# Rename Partially Applied: ")
    assert_contains(r.text, "# Rename Completed: ", "execute mode must emit the completion header")

    # PRIMARY proof: the in-memory model now reports the new module, not the old one.
    after_new = _commonmodule_names(name_filter="Compute")
    assert_contains(after_new, "Compute", "model read-back must show the renamed module 'Compute'")
    after_old = _commonmodule_names(name_filter="DrySignal")
    # The Name cell renders as "| DrySignal " at the start of a row; its absence proves
    # the old object is gone from the model (not merely filtered out — a still-present
    # 'DrySignal' would match nameFilter='DrySignal' and re-appear here).
    assert_not_contains(after_old, "| DrySignal ",
                        "the old module 'DrySignal' must be ABSENT after the rename")
    # ON DISK: the rename persists (the folder/.mdo were renamed DrySignal/ -> Compute/, and
    # Configuration.mdo's reference updated). Assert WHAT changed: the Configuration
    # collection element gains the new FQN, and the renamed object's own .mdo carries
    # <name>Compute</name>. The export lags a beat, so poll. ("Compute" appears nowhere
    # in the fixture before the rename, so both substrings can only come from the rename.)
    poll_diff_contains("<commonModules>CommonModule.Compute</commonModules>",
                       ctx="rename must update the Configuration.mdo reference to the new name on disk")
    poll_diff_contains("<name>Compute</name>",
                       ctx="rename must write the renamed object's own .mdo (<name>Compute</name>) on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_renamed_object_is_on_disk_in_its_autosorted_place_when_the_call_answers():
    _settle_before_rename()  # executes a real rename - see the helper
    # DrySignal stands fourth in the fixture; AutosortedFirst sorts before every module.
    r = rename_call({"projectName": PROJECT, "objectFqn": "CommonModule.DrySignal", "newName": "AutosortedFirst",
                     "confirm": True})
    assert_ok(r, "rename a module so that its place in the list changes")
    assert_configuration_list_settled("commonModules", holds="AutosortedFirst")
    assert_not_contains(r.text, "is not confirmed on disk yet", "the order was on disk when the call answered")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_confirm_renames_catalog_and_readback_shows_new_name():
    _settle_before_rename()  # executes a real rename - see the helper
    # Rename Catalog.Catalog -> Goods. New name shares no substring with "Catalog",
    # so the row-marker absence check is clean.
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "Catalog.Catalog",
        "newName": "Goods",
        "confirm": True,
    })
    assert_ok(r, "execute rename Catalog.Catalog -> Goods")
    assert_contains(r.text, "action: executed", "execute mode must emit YAML action: executed")
    assert_contains(r.text, "Rename Completed", "execute mode must emit the completion header")

    after = _catalog_names()
    assert_contains(after, "Goods", "model read-back must show the renamed catalog 'Goods'")
    # Robust 'old is gone' check that does NOT false-match the Type column ('Catalog' is
    # the metadata TYPE of the renamed object, so a name-cell substring is unsafe): the
    # NEW fqn resolves and the OLD fqn no longer does.
    new_ok = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": ["Catalog.Goods"]})
    assert_contains(new_ok.text, "Catalog: Goods", "the renamed object Catalog.Goods resolves in the model")
    old_gone = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": ["Catalog.Catalog"]})
    assert_contains(old_gone.text.lower(), "not found", "the old fqn Catalog.Catalog must not resolve after the rename")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_confirm_renames_catalog_attribute_and_details_readback_shows_new_name():
    _settle_before_rename()  # executes a real rename - see the helper
    # Nested rename: Catalog.Catalog.Attribute.Attribute -> Title. Verified through a
    # DIFFERENT read tool (get_metadata_details full=true), whose ### Attributes table
    # lists attribute Names. The new attribute name must appear and the old one must
    # be gone from the table.
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "Catalog.Catalog.Attribute.Attribute",
        "newName": "Title",
        "confirm": True,
    })
    assert_ok(r, "execute rename of the Catalog attribute 'Attribute' -> 'Title'")
    assert_contains(r.text, "action: executed", "attribute rename must execute")
    assert_contains(r.text, "Rename Completed", "attribute rename must report completion")

    details = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": ["Catalog.Catalog"],
        "full": True,
    })
    assert_ok(details, "read-back details for Catalog.Catalog after attribute rename")
    # The renamed attribute must now be listed.
    assert_contains(details.text, "Title", "details read-back must list the renamed attribute 'Title'")
    # And the old attribute name must no longer be a table row. The Attributes table
    # renders the Name as a leading cell "| Attribute "; assert that exact marker is gone.
    assert_not_contains(details.text, "| Attribute ",
                        "the old attribute 'Attribute' must be ABSENT from the Attributes table")


# ──────────────────────────────────────────────────────────────────────────────
# Cascade — the #1 corruption risk: a rename must rewrite BSL references too
#
# CascadeUser (a dedicated fixture module) calls CascadeEn.Marker() and
# Вычисление.Маркер(). Renaming the OBJECT must update those call sites. The card
# (e2e-rename-cascade-verification) calls this out as the single most valuable
# missing test: a rename that updates the object but NOT the BSL reference is exactly
# the silent corruption the tool exists to prevent. Verified the card's way —
# search_in_code old-vs-new — plus a direct read of the rewritten source line.
#
# Timing assumption: the rename goes through EDT's LTK engine, which applies the
# BSL text change SYNCHRONOUSLY inside the tool call (perform() completes before the
# call returns), and the server is single-threaded, so the very next search/read sees
# the rewrite without a poll. If a future EDT made that flush async and this flakes,
# wrap the post-rename reads in a poll_* helper — do NOT weaken these assertions.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_cascade_rewrites_english_named_module_reference_in_bsl():
    _settle_before_rename()  # executes a real rename - see the helper
    # New name "Reckoner" shares no substring with "CascadeEn", so the search
    # assertions are unambiguous. A rename that left the BSL reference untouched would
    # keep "CascadeEn.Marker" in the code and FAIL every cascade assertion below.
    base = call("search_in_code", {"projectName": PROJECT,
                                    "query": "CascadeEn.Marker", "outputMode": "files"})
    assert_ok(base, "baseline search for CascadeEn.Marker")
    assert_contains(base.text, "| CommonModule.CascadeUser | Module |",
                    "fixture precondition: CascadeUser references CascadeEn.Marker before the rename")

    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.CascadeEn",
        "newName": "Reckoner",
        "confirm": True,
    })
    assert_ok(r, "execute rename CommonModule.CascadeEn -> Reckoner")
    assert_contains(r.text, "action: executed", "the cascade rename must execute")

    # CASCADE PROOF #1 (the card's chosen verifier): the OLD token is gone project-wide,
    # the NEW token now appears in the caller.
    gone = call("search_in_code", {"projectName": PROJECT,
                                    "query": "CascadeEn.Marker", "outputMode": "count"})
    assert_contains(gone.text, "Total matching lines:** 0",
                    "after the cascade rename the old reference CascadeEn.Marker must be gone everywhere")
    moved = call("search_in_code", {"projectName": PROJECT,
                                    "query": "Reckoner.Marker", "outputMode": "files"})
    assert_contains(moved.text, "| CommonModule.CascadeUser | Module |",
                    "the rewritten reference Reckoner.Marker must appear in CascadeUser")
    # CASCADE PROOF #2: the exact source line was rewritten (strongest single check).
    src = call("read_module_source", {"projectName": PROJECT,
                                      "fqn": "CommonModule.CascadeUser"})
    assert_ok(src, "read CascadeUser source after the cascade rename")
    assert_contains(src.text, "Reckoner.Marker()",
                    "CascadeUser must now call the renamed module Reckoner.Marker()")
    assert_not_contains(src.text, "CascadeEn",
                        "CascadeUser must retain no trace of the old module name CascadeEn")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_cascade_rewrites_russian_named_module_reference_in_bsl():
    _settle_before_rename()  # executes a real rename - see the helper
    # Bilingual cascade: the renamed object has a RUSSIAN (Cyrillic) Name. A cascade
    # that mishandled the Cyrillic identifier — the exact failure mode this case exists
    # to catch — would leave the old reference and FAIL. "Вычислитель" is not a
    # substring of "Вычисление" past the shared "Вычисл" stem, so the dotted-method
    # searches are unambiguous.
    base = call("search_in_code", {"projectName": PROJECT,
                                    "query": "Вычисление.Маркер", "outputMode": "files"})
    assert_ok(base, "baseline search for Вычисление.Маркер")
    assert_contains(base.text, "| CommonModule.CascadeUser | Module |",
                    "fixture precondition: CascadeUser references Вычисление.Маркер before the rename")

    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.Вычисление",
        "newName": "Вычислитель",
        "confirm": True,
    })
    assert_ok(r, "execute rename CommonModule.Вычисление -> Вычислитель")
    assert_contains(r.text, "action: executed", "the bilingual cascade rename must execute")

    gone = call("search_in_code", {"projectName": PROJECT,
                                   "query": "Вычисление.Маркер", "outputMode": "count"})
    assert_contains(gone.text, "Total matching lines:** 0",
                    "after the cascade rename the old Cyrillic reference Вычисление.Маркер must be gone")
    moved = call("search_in_code", {"projectName": PROJECT,
                                    "query": "Вычислитель.Маркер", "outputMode": "files"})
    assert_contains(moved.text, "| CommonModule.CascadeUser | Module |",
                    "the rewritten Cyrillic reference Вычислитель.Маркер must appear in CascadeUser")
    src = call("read_module_source", {"projectName": PROJECT,
                                      "fqn": "CommonModule.CascadeUser"})
    assert_ok(src, "read CascadeUser source after the bilingual cascade rename")
    assert_contains(src.text, "Вычислитель.Маркер()",
                    "CascadeUser must now call the renamed module Вычислитель.Маркер()")
    assert_not_contains(src.text, "Вычисление",
                        "CascadeUser must retain no trace of the old Cyrillic module name Вычисление")


# ──────────────────────────────────────────────────────────────────────────────
# The two-phase INDEX HANDLE (disableIndices) — issue #388
#
# A preview "#N" is a CROSS-CALL HANDLE: preview numbers the change points in one
# walk, and the confirm call re-derives the numbering in a SECOND, independent walk
# to resolve disableIndices. If the two walks disagree, "skip #N" silently skips a
# DIFFERENT change point than the caller was shown — a cascade over the whole
# configuration, applied to the wrong place.
#
# The pair below is what makes that testable over the wire: the SAME call shape with
# a DIFFERENT index must produce the OPPOSITE outcome. The reference is skipped when
# its own previewed index is passed, and rewritten when the object-rename index is
# passed instead. Neither can pass for the wrong reason — a server that ignored
# disableIndices, applied it to everything, or shifted the numbering by one fails one
# half of the pair.
#
# SCOPE, stated honestly: these are a CONTRACT guard, not a reproduction of #388. The
# preview branch that took the second index (the fallback row) is not reachable on this
# fixture — measured, 18 rename previews over both projects, 31 change points, zero
# fallback rows — so this pair is GREEN on the pre-fix build too. What proves the fix is
# the unit ratchet, MetadataRenameNumberingParityTest, which is mutation-checked.
# ──────────────────────────────────────────────────────────────────────────────

def _change_points(preview_text):
    """Parse the preview's Change Points table into one dict per row.

    Columns: # | Type | Description | Line | Col | Default | Skippable | Project | FQN | Kind | Source
    (Kind and Source are appended last, so the first nine positions are unchanged).
    Rows are identified by a numeric first cell, so the header and separator lines are
    skipped. Cells go through the harness' split_markdown_row — a description may carry
    an escaped '\\|', and a naive split on every pipe would shift every later column.
    """
    rows = []
    for line in preview_text.splitlines():
        cells = split_markdown_row(line)
        if len(cells) < 9 or not cells[0].isdigit():
            continue
        rows.append({
            "index": int(cells[0]), "type": cells[1], "description": cells[2],
            "line": cells[3], "skippable": cells[6], "project": cells[7], "fqn": cells[8],
        })
    return rows


def _frontmatter_value(markdown, key):
    """Return one scalar from the preview YAML front matter."""
    prefix = key + ": "
    for line in markdown.splitlines():
        if line.startswith(prefix):
            return line[len(prefix):].strip()
    raise AssertionError("preview front matter has no %s:\n%s" % (key, markdown))


def _cascade_preview_and_reference_index():
    """Return preview rows, the BSL-ref index, and their optimistic-lock token.

    The fixture gives this rename exactly one SKIPPABLE change point — the reference
    CascadeUser makes to CascadeEn — plus the (non-skippable) object rename itself.
    """
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.CascadeEn",
        "newName": "Reckoner",
        # confirm omitted -> preview
    })
    assert_ok(r, "preview rename CommonModule.CascadeEn -> Reckoner")
    rows = _change_points(r.text)
    skippable = [row for row in rows if row["skippable"] == "yes" and row["type"] == "bslRef"]
    if len(skippable) != 1:
        raise AssertionError(
            "fixture precondition: the CascadeEn rename must preview exactly one skippable "
            "bslRef change point, got %d (rows=%r)" % (len(skippable), rows))
    content_hash = _frontmatter_value(r.text, "contentHash")
    return rows, skippable[0]["index"], content_hash


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_disableindices_skips_the_change_point_shown_under_that_index():
    _settle_before_rename()  # executes a real rename - see the helper
    base = call("search_in_code", {"projectName": PROJECT,
                                   "query": "CascadeEn.Marker", "outputMode": "files"})
    assert_ok(base, "baseline search for CascadeEn.Marker")
    assert_contains(base.text, "| CommonModule.CascadeUser | Module |",
                    "fixture precondition: CascadeUser references CascadeEn.Marker before the rename")

    _rows, reference_index, content_hash = _cascade_preview_and_reference_index()

    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.CascadeEn",
        "newName": "Reckoner",
        "confirm": True,
        "disableIndices": str(reference_index),
        "expectedHash": content_hash,
    })
    assert_ok(r, "execute rename with disableIndices=%d" % reference_index)
    assert_contains(r.text, "action: executed", "the rename must still execute")
    assert_contains(r.text, "1 change point(s) were skipped",
                    "the executed report must account for the skipped change point")

    # The object itself is renamed (that change point was NOT disabled)...
    assert_contains(_commonmodule_names(name_filter="Reckoner"), "| Reckoner ",
                    "the object rename change point was not disabled, so it must have applied")
    # ...but the reference the caller skipped under #N is left ALONE. This is the
    # assertion the numbering has to earn: if the confirm-side walk numbered the leaves
    # differently, index #N would have landed on another change point and this reference
    # would have been rewritten to Reckoner.Marker().
    src = call("read_module_source", {"projectName": PROJECT,
                                      "fqn": "CommonModule.CascadeUser"})
    assert_ok(src, "read CascadeUser source after the partially-skipped rename")
    assert_contains(src.text, "CascadeEn.Marker()",
                    "the change point shown under #%d is the BSL reference, so skipping it must "
                    "leave CascadeUser still calling CascadeEn.Marker()" % reference_index)
    assert_not_contains(src.text, "Reckoner.Marker()",
                        "the skipped reference must NOT have been rewritten")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_disableindices_for_another_index_leaves_the_bsl_reference_applied():
    # The discrimination half of the pair. Same call, same fixture, but the index passed
    # belongs to a DIFFERENT change point — the object rename itself, which the table marks
    # Skippable=no — so the cascade must land in FULL, exactly as an undisabled rename does.
    # Asserting the complete OPPOSITE state (old reference gone, new one present, object
    # renamed) is what makes this a control: a weaker "the new reference exists" check would
    # also pass on a run that duplicated the edit or skipped the object rename.
    _settle_before_rename()  # executes a real rename - see the helper
    rows, reference_index, content_hash = _cascade_preview_and_reference_index()
    required = [row["index"] for row in rows
                if row["type"] == "rename" and row["skippable"] == "no"]
    if len(required) != 1 or required[0] == reference_index:
        raise AssertionError(
            "fixture precondition: expected exactly one non-skippable rename row distinct "
            "from the reference row #%d, got %r" % (reference_index, rows))

    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.CascadeEn",
        "newName": "Reckoner",
        "confirm": True,
        "disableIndices": str(required[0]),
        "expectedHash": content_hash,
    })
    assert_ok(r, "execute rename with disableIndices=%d" % required[0])
    assert_contains(r.text, "action: executed", "the rename must still execute")

    src = call("read_module_source", {"projectName": PROJECT,
                                      "fqn": "CommonModule.CascadeUser"})
    assert_ok(src, "read CascadeUser source after disabling a different change point")
    assert_contains(src.text, "Reckoner.Marker()",
                    "disabling #%d must NOT have skipped the BSL reference — it is a different "
                    "change point, so the reference must be rewritten" % required[0])
    assert_not_contains(src.text, "CascadeEn",
                        "the reference was not the skipped change point, so no trace of the old "
                        "name may remain in CascadeUser")
    # The object rename is NOT skippable, so it must have applied regardless of the request.
    assert_contains(_commonmodule_names(name_filter="Reckoner"), "| Reckoner ",
                    "the object must still be renamed")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_stale_expected_hash_refuses_before_anything_is_renamed():
    _settle_before_rename()
    _rows, reference_index, content_hash = _cascade_preview_and_reference_index()

    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.CascadeEn",
        "newName": "Reckoner",
        "confirm": True,
        "disableIndices": str(reference_index),
        "expectedHash": "stale-" + content_hash,
    })

    err = assert_error(r, "execute rename with a stale expectedHash")
    assert_contains(err, "preview is stale",
                    "a mismatching token must name the stale preview")
    assert_contains(err, "Nothing was renamed",
                    "the refusal must state that the cascade did not start")
    assert_contains(err, "indices may now mean different change points",
                    "the refusal must explain why re-previewing is required")
    assert_contains(_commonmodule_names(name_filter="CascadeEn"), "| CascadeEn ",
                    "the old object must remain after the stale-token refusal")
    assert_not_contains(_commonmodule_names(name_filter="Reckoner"), "| Reckoner ",
                        "the new object must not appear after the stale-token refusal")
    assert_no_diff("a stale expectedHash must refuse before changing the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Happy path — PREVIEW (no confirm): lists change points AND does NOT mutate
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_preview_lists_change_points_and_does_not_mutate_module():
    # Without confirm the tool PREVIEWS: it must render the change-points table and
    # the "confirm=true" instruction, and the model must stay UNCHANGED (Calc still
    # present, Compute absent). A preview that secretly renamed would fail the
    # read-back below; a preview that produced nothing would fail the markers above.
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.Calc",
        "newName": "Compute",
        # confirm omitted -> preview
    })
    assert_ok(r, "preview rename CommonModule.Calc")
    assert_contains(r.text, "action: preview", "preview must emit YAML action: preview")
    assert_contains(r.text, "contentHash:", "preview must emit the index-lock token")
    assert_contains(r.text, "Refactoring Preview", "preview must emit the preview header")
    assert_contains(r.text, "Change Points", "preview must render the change-points table")
    assert_contains(r.text, "confirm=true", "preview must instruct how to execute (confirm=true)")

    # The model must be UNCHANGED by a preview.
    still = _commonmodule_names(name_filter="Calc")
    assert_contains(still, "| Calc ", "preview must NOT rename: 'Calc' must still be present")
    absent = _commonmodule_names(name_filter="Compute")
    assert_not_contains(absent, "Compute", "preview must NOT create the target name 'Compute'")
    # Rejected/preview guardrail: a non-executing call must not touch disk.
    assert_no_diff("a preview (confirm=false) must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_preview_for_catalog_does_not_mutate_catalog():
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "Catalog.Catalog",
        "newName": "Goods",
        "confirm": False,  # explicit preview
    })
    assert_ok(r, "preview rename Catalog.Catalog")
    assert_contains(r.text, "action: preview", "preview must emit YAML action: preview")
    assert_contains(r.text, "Change Points", "preview must render the change-points table")

    after = _catalog_names()
    assert_contains(after, "| Catalog ", "preview must NOT rename: 'Catalog' must still be present")
    assert_not_contains(after, "Goods", "preview must NOT create the target name 'Goods'")
    assert_no_diff("a preview (confirm=false) must not change the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# What disableIndices ACTUALLY did (issue #394)
#
# The executed report used to print the SIZE OF THE REQUEST as `disabledCount`, so
# "I asked to skip 1" and "1 was skipped" were the same sentence — and the tool said
# it just as loudly when nothing had been skipped at all. It matters because the caller
# is an agent deciding whether a change was left behind on purpose.
#
# The report now states the REAL number, and every accepted index that produced no skip comes
# back: one that matched nothing under `unknownIndices`, one naming a point the refactoring
# requires under `notSkippableIndices`, or one this tool cannot switch off under
# `unsupportedIndices`. Entries that can never be indices are refused before execution.
#
# CommonModule.CascadeEn is the target because its change set is tiny and fully known:
# exactly two points, `#0` the bslRef in CascadeUser (Skippable: yes) and `#1` the
# rename itself (Skippable: no).
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_unknown_disable_index_is_not_counted_as_a_skip():
    _settle_before_rename()  # executes a real rename - see the helper
    # #99 does not exist (the target has 2 change points). Before #394 this printed
    # "disabledCount: 1" and "1 change point(s) were skipped as requested" while the
    # cascade applied in full — the report contradicted the disk.
    _rows, _reference_index, content_hash = _cascade_preview_and_reference_index()
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.CascadeEn",
        "newName": "Reckoner",
        "confirm": True,
        "disableIndices": "99",
        "expectedHash": content_hash,
    })
    assert_ok(r, "execute rename with an out-of-range disableIndices")
    assert_contains(r.text, "action: executed", "the rename must still execute")
    assert_contains(r.text, "disabledCount: 0",
                    "nothing was skipped, so disabledCount must be 0 — not the size of the request")
    assert_not_contains(r.text, "were skipped as requested",
                        "the report must not claim a skip when no change point was switched off")
    assert_contains(r.text, "unknownIndices: [99]",
                    "an index that matched no change point must be reported, not swallowed")

    # The report's claim is checked against the DISK: the cascade really did apply.
    src = call("read_module_source", {"projectName": PROJECT,
                                      "fqn": "CommonModule.CascadeUser"})
    assert_ok(src, "read CascadeUser after a rename with an unknown disableIndices")
    assert_contains(src.text, "Reckoner.Marker()",
                    "the change point was NOT skipped, so the caller must have been rewritten")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_required_disable_index_is_reported_as_applied_not_skipped():
    # The second way a requested index produces no skip (issue #393): it names a change
    # point the refactoring deems mandatory. The preview prints `Skippable: no` for it and
    # the guide promises "required ones are always applied" — so the correct outcome is that
    # nothing is skipped, and the report has to SAY so rather than echo the request.
    #
    # SCOPE, stated so this test is not mistaken for more than it is: on this fixture the only
    # `Skippable: no` row is the core rename itself, which arrives as a PLAIN (non-native)
    # refactoring item. So what this pins is the ACCOUNTING for a required index — the
    # native-item guard from #393 has no live reproduction here (every native item on
    # TestConfiguration reports isOptional()==true) and is constrained headlessly instead, by
    # MetadataRenameDisableIndicesTest.testRequiredNativeItemKeepsItsLeavesEnabled.
    _settle_before_rename()  # executes a real rename - see the helper
    # Establish from the PREVIEW which index is the required one rather than hard-coding it:
    # the assertion is about the contract, and reading the number from the same table the
    # caller reads is what makes this a test of that contract.
    preview = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.CascadeEn",
        "newName": "Reckoner",
        "confirm": False,
    })
    assert_ok(preview, "preview rename CommonModule.CascadeEn")
    # | # | Type | Description | Line | Col | Default | Skippable | Project | FQN | Kind | Source |
    required = []
    for line in preview.text.splitlines():
        cells = split_markdown_row(line)
        if len(cells) >= 7 and cells[0].isdigit() and cells[6] == "no":
            required.append(cells[0])
    if not required:
        raise AssertionError(
            "fixture precondition: the preview of CommonModule.CascadeEn must contain at least one "
            "`Skippable: no` change point (the rename leaf itself); got:\n" + preview.text)

    index = required[0]
    content_hash = _frontmatter_value(preview.text, "contentHash")
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.CascadeEn",
        "newName": "Reckoner",
        "confirm": True,
        "disableIndices": index,
        "expectedHash": content_hash,
    })
    assert_ok(r, "execute rename asking to skip a REQUIRED change point")
    assert_contains(r.text, "action: executed", "the rename must still execute")
    assert_contains(r.text, "disabledCount: 0",
                    "a required change point cannot be skipped, so nothing was disabled")
    assert_not_contains(r.text, "were skipped as requested",
                        "the report must not claim a skip that the contract forbids")
    assert_contains(r.text, "notSkippableIndices: [%s]" % index,
                    "the requested-but-required index must be named in the report")
    assert_contains(r.text, "could NOT be skipped and were left in the rename",
                    "the report must say plainly that the change point stayed in the rename")
    assert_contains(r.text, "errors: 0",
                    "the rename itself must have succeeded, or the claim above is about nothing")

    # The report's claim checked against the model: the required point really did go through.
    after = _commonmodule_names(name_filter="Reckoner")
    assert_contains(after, "| Reckoner ",
                    "the required rename point was not skipped, so the new name must exist")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_unparsable_disable_index_token_is_refused_before_rename():
    # An entry that is not a whole number within int can never address a preview row, so #401
    # refuses it before the settle, refactoring build, consent gate, or cascade.
    # expectedHash is deliberately absent: malformed disableIndices is the first bad value
    # and must be the refusal the caller sees.
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.CascadeEn",
        "newName": "Reckoner",
        "confirm": True,
        "disableIndices": "abc",
    })
    err = assert_error(r, "execute rename with a non-numeric disableIndices")
    assert_contains(err, "could not be read as a change-point index",
                    "the refusal must explain why the value can never address a preview row")
    assert_contains(err, "Nothing was renamed",
                    "the malformed request must not start a configuration-wide cascade")
    assert_contains(err, "current indices",
                    "the refusal must tell the caller to read a fresh preview")
    assert_not_contains(err, "abc", "the caller's own text must not come back")
    assert_contains(_commonmodule_names(name_filter="CascadeEn"), "| CascadeEn ",
                    "the original object must remain after the refusal")
    assert_no_diff("an unparsable disableIndices must refuse without touching disk")


# ──────────────────────────────────────────────────────────────────────────────
# The cascade bound (issue #365)
#
# The rename runs on EDT's UI thread; nothing in that hand-off had an upper bound,
# so a wedged cascade held the MCP call open until the CLIENT gave up — which aborted
# the whole run and skipped ~188 tests. The bound now lives on our side, exposed as
# the `timeout` parameter (seconds, clamped 60..374).
#
# What is verifiable HERE is the wire contract: the parameter is accepted and the
# rename still works with an explicit value. The expiry itself is NOT reproducible on
# demand (it needs a wedged EDT), so it is pinned by the unit test that drives the
# deadline through the IRenameAction seam — see RenameMetadataObjectToolTest.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_explicit_timeout_is_accepted_and_preview_still_works():
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.Calc",
        "newName": "Compute",
        "timeout": 374,  # upper boundary of the accepted 60..374 range
    })
    assert_ok(r, "preview rename with an explicit timeout")
    assert_contains(r.text, "action: preview", "an explicit timeout must not change the preview contract")
    assert_no_diff("a preview (confirm=false) must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_out_of_range_timeout_is_clamped_not_rejected():
    # Preserve the clamp contract at both ends, including the old hour-long ceiling.
    for timeout in (1, 600, 3600):
        r = rename_call({
            "projectName": PROJECT,
            "objectFqn": "CommonModule.Calc",
            "newName": "Compute",
            "timeout": timeout,
        })
        assert_ok(r, "an out-of-range timeout must be clamped, not rejected")
        assert_contains(r.text, "action: preview", "a clamped timeout must preserve the preview contract")
    original = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": ["CommonModule.Calc"]})
    assert_ok(original, "the preview must retain the original module in the model")
    guide = call("get_tool_guide", {"toolName": "rename_metadata_object"})
    assert_ok(guide, "rename guide")
    assert_contains(guide.text, "clamped to 60..374", "publish the transport-safe clamp range")
    assert_contains(guide.text, "prompt capped at 55s", "publish consent's separate allowance")
    assert_no_diff("previews must not change the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Negative matrix — whole-call errors (server sets isError) + error quality
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_nonexistent_object_errors_and_is_actionable():
    bad = "Catalog.NoSuchCatalog_e2e"
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": bad,
        "newName": "Whatever",
        "confirm": True,  # even with confirm, an unresolved object must error, not mutate
    })
    err = assert_error(r, "rename of a non-existent object")
    # MetadataRenameService.notFoundMessage: "Object not found: <fqn>. Check the FQN format ..."
    # Names the bad value AND is actionable (states the accepted address shapes).
    assert_error_quality(err, names=[bad], suggests=["not found", "format"],
                         ctx="non-existent object names value + states FQN format")
    assert_no_diff("a rejected rename must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_unknown_type_token_is_named_not_reported_as_a_missing_object():
    for bad, token in (("NotAType.Whatever", "NotAType"), ("НеТип.Чтото", "НеТип")):
        r = rename_call({
            "projectName": PROJECT,
            "objectFqn": bad,
            "newName": "Whatever",
            "confirm": True,
        })
        err = assert_error(r, "rename with an unknown type token")
        assert_error_quality(err, names=[bad], suggests=["metadata type"],
                             ctx="unknown type token names the value and the accepted type names")
        assert_contains(err, f"Unknown metadata type '{token}'", "the reason names the bad type token")
        assert_not_contains(err, "Object not found", "an unknown TYPE is not a missing object")
    assert_no_diff("a rejected rename must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_malformed_fqn_without_dot_errors():
    # No "Type.Name" separator -> resolveTarget returns null -> "Object not found".
    bad = "JustAName"
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": bad,
        "newName": "Whatever",
    })
    err = assert_error(r, "malformed FQN (no dot)")
    assert_error_quality(err, names=[bad], suggests=["not found", "format"],
                         ctx="malformed FQN names value + states the expected format")
    assert_no_diff("a rejected rename must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_module_method_address_points_at_the_bsl_rename_route():
    # A BSL method is no metadata object: the refusal names the code route instead.
    for bad in ("CommonModule.Calc.Add", "CommonModule.Calc.Method.Add"):
        r = rename_call({
            "projectName": PROJECT,
            "objectFqn": bad,
            "newName": "Sum",
            "confirm": True,
        })
        err = assert_error(r, "rename of a module method address")
        assert_error_quality(err, names=[bad],
                             suggests=["A BSL method is renamed in the code instead",
                                       "get_method_call_hierarchy", "search_in_code",
                                       "write_module_source mode=replaceAll in each module"],
                             ctx="a method address points at the BSL rename route")
    assert_no_diff("a rejected rename must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_nonexistent_child_attribute_errors():
    # Top-level resolves but the nested Attribute does not -> resolveTarget returns null
    # -> "Object not found" (naming the owner's member kinds).
    bad = "Catalog.Catalog.Attribute.NoSuchAttr_e2e"
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": bad,
        "newName": "Whatever",
        "confirm": True,
    })
    err = assert_error(r, "rename of a non-existent child attribute")
    assert_error_quality(err, names=[bad], suggests=["not found"],
                         ctx="non-existent child attribute names the full FQN")
    assert_no_diff("a rejected rename must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_nonexistent_project_errors_and_names_value():
    bogus = "NoSuchProject_zzz_e2e"
    r = rename_call({
        "projectName": bogus,
        "objectFqn": "Catalog.Catalog",
        "newName": "Goods",
        "confirm": True,
    })
    err = assert_error(r, "non-existent project")
    # ProjectContext.exists() == false -> "Project not found: <name>".
    assert_error_quality(err, names=[bogus], suggests=["not found"],
                         ctx="non-existent project names the bad value")
    # AUDIT: "Project not found: <name>" names the bad project but offers no next step
    # (e.g. "use list_projects to see available projects"). Names-but-not-actionable.
    # Fix-card: append a list_projects discovery hint to MetadataRenameService.rename.
    assert_no_diff("a rejected rename must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_missing_projectname_errors():
    r = rename_call({
        # projectName omitted on purpose
        "objectFqn": "Catalog.Catalog",
        "newName": "Goods",
        "confirm": True,
    })
    err = assert_error(r, "missing required projectName")
    # JsonUtils.requireArgument -> "projectName is required" (+ a verbatim usage hint).
    # The usage hint contains apostrophes which the JSON channel HTML-escapes, so we
    # only assert on the delimiter-free "is required" suggestion.
    assert_error_quality(err, names=["projectName"], suggests=["is required"],
                         ctx="missing projectName names the param")
    assert_no_diff("a rejected rename must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_missing_objectfqn_errors():
    r = rename_call({
        "projectName": PROJECT,
        # objectFqn omitted on purpose
        "newName": "Goods",
        "confirm": True,
    })
    err = assert_error(r, "missing required objectFqn")
    assert_error_quality(err, names=["objectFqn"], suggests=["is required"],
                         ctx="missing objectFqn names the param")
    assert_no_diff("a rejected rename must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_missing_newname_errors():
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "Catalog.Catalog",
        # newName omitted on purpose
        "confirm": True,
    })
    err = assert_error(r, "missing required newName")
    assert_error_quality(err, names=["newName"], suggests=["is required"],
                         ctx="missing newName names the param")
    assert_no_diff("a rejected rename must not change the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Managed-form ELEMENTS (issue #381)
#
# A form-element FQN is dispatched to its own branch BEFORE the mdclass path and
# renamed through EDT's OWN form refactoring, so the two-phase contract, the '#'
# indices and the confirm gate are the same ones the tests above pin. What is NOT
# the same is the cascade: it is scoped to the form (its model plus its module),
# which is exactly what the module test below measures rather than assumes.
#
# Fixture: Catalog.Catalog has form "ItemForm" carrying fields Code / Description /
# Attribute, a Decoration1, and the designer's own children (CodeExtendedTooltip,
# CodeContextMenu, ...) that no rename may touch directly.
# ──────────────────────────────────────────────────────────────────────────────

_FORM = "src/Catalogs/Catalog/Forms/ItemForm/Form.form"
# The module tools address a module RELATIVE TO src/, while read_disk / poll_disk_* address
# it relative to the PROJECT. Passing the project-relative path to write_module_source is not
# an error - it silently writes src/src/... beside the real tree - so the two spellings are
# named apart here rather than derived from one another.
_FORM_MODULE_SRC_REL = module_file("Catalogs/Catalog/Forms/ItemForm/Module.bsl", "Catalog.Catalog.Form.ItemForm", "Module")


def _form_fqn(kind, name):
    return "Catalog.Catalog.Form.ItemForm.%s.%s" % (kind, name)


def _seed_form_attribute(attr):
    r = call("create_metadata", {"projectName": PROJECT, "fqn": _form_fqn("Attribute", attr)})
    assert_ok(r, "seed form attribute " + attr)
    # The seed lands BETWEEN _settle_before_rename and the rename, so a settle that expires
    # here undoes the precondition just as surely as never having one.
    settle_or_fail("the rename this seed precedes")


def _seed_form_group(grp):
    r = call("create_metadata", {"projectName": PROJECT, "fqn": _form_fqn("Group", grp)})
    assert_ok(r, "seed form group " + grp)
    settle_or_fail("the rename this seed precedes")


def _await_preview_change_point(object_fqn, new_name, marker, timeout=90):
    """Poll the (side-effect-free) rename PREVIEW until its text contains `marker`.

    `marker` should identify the SPECIFIC change point being waited for (the rendered source
    line, say), never just its type tag: a tag is shared by unrelated change points and would
    let the gate open on one of those instead.

    Fails with the last preview attached rather than skipping: a preview without the change
    point means the cascade would not have covered it, and that is the thing under test.
    """
    deadline = time.time() + timeout
    last = ""
    while time.time() < deadline:
        r = rename_call({
            "projectName": PROJECT, "objectFqn": object_fqn, "newName": new_name})
        assert_ok(r, "preview the rename while waiting for the %s change point" % marker)
        last = r.text
        if marker in last:
            return last
        time.sleep(3)
    raise AssertionError(
        "the preview never listed a %s change point within %ss, so the cascade under test "
        "was never planned; last preview:\n%s" % (marker, timeout, last))


def _form_item_titles(name):
    """The (languageKey, text) pairs of a form ITEM's <title> entries on disk; [] when untitled."""
    root = ET.fromstring(read_disk(_FORM))
    for item in root.iter("items"):
        child = item.find("name")
        if child is not None and child.text == name:
            return [(t.findtext("key"), t.findtext("value")) for t in item.findall("title")]
    raise AssertionError("form item %s is not in %s" % (name, _FORM))


def _form_module_source():
    """ItemForm's module, read through read_module_source.

    NB that tool reads the exported FILE (BslModuleText.readFileLines on the IFile), so this is
    disk truth reached over the wire - not the model. Anything asserting a change that a write has
    to export must therefore POLL; see _poll_form_module_contains.
    """
    r = call("read_module_source", {
        "projectName": PROJECT, **module_address(_FORM_MODULE_SRC_REL)})
    assert_ok(r, "read the form module back")
    return r.text


def _poll_form_module_contains(substr, timeout=30, ctx=""):
    """Poll the form module until it contains substr; returns the module text that satisfied it.

    A rename exports the .form and the module SEPARATELY, so seeing the renamed element in
    Form.form says nothing about whether Module.bsl has been written yet. Reading it once right
    after would fail on export ordering alone - a flake that looks exactly like a missing cascade.
    """
    deadline = time.time() + timeout
    last = ""
    while time.time() < deadline:
        last = _form_module_source()
        if substr in last:
            return last
        time.sleep(1)
    raise AssertionError("the form module never came to contain %r within %ss [%s]; it holds:\n%s"
                         % (substr, timeout, ctx, last))


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_form_element_preview_lists_change_points_and_does_not_mutate():
    # The preview half of the two-phase contract on a FORM target: same YAML action, same
    # "Change Points" table, same confirm instruction - and nothing written.
    _seed_form_attribute("RNPreviewAttr")
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": _form_fqn("Attribute", "RNPreviewAttr"),
        "newName": "RNPreviewAttrRenamed",
    })
    assert_ok(r, "preview a form-attribute rename")
    assert_contains(r.text, "action: preview", "a form preview must emit the preview action")
    assert_contains(r.text, "Change Points", "a form preview must render the change-points table")
    assert_contains(r.text, "confirm=true", "a form preview must instruct how to execute")
    # The heading and the footer are emitted UNCONDITIONALLY, so asserting them alone would also
    # pass on a preview that found nothing to change - the exact shape a broken form branch would
    # produce. The count and the rename row are what say the refactoring really resolved a target.
    assert "totalChanges: 0" not in r.text, \
        "a form preview that found no change point has not previewed anything: %r" % r.text
    assert_contains(r.text, "RNPreviewAttrRenamed",
                    "the change-points table must name what the rename would produce")
    assert_contains(read_disk(_FORM), "RNPreviewAttr",
                    "the seeded attribute must still be there under its OLD name")
    assert_not_contains(read_disk(_FORM), "RNPreviewAttrRenamed",
                        "a preview must not write the new name into the form")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_confirm_renames_a_form_attribute_and_the_form_on_disk_follows():
    _settle_before_rename()  # executes a real rename - see the helper
    _seed_form_attribute("RNAttr")
    poll_disk_contains(_FORM, "<name>RNAttr</name>", ctx="the seeded attribute must be on disk")
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": _form_fqn("Attribute", "RNAttr"),
        "newName": "RNAttrRenamed",
        "confirm": True,
    })
    assert_ok(r, "rename a form attribute (confirm)")
    assert_contains(r.text, "action: executed", "confirm must execute")
    poll_disk_contains(_FORM, "<name>RNAttrRenamed</name>",
                       ctx="the new attribute name must land in the form's .form on disk")
    poll_disk_lacks(_FORM, "<name>RNAttr</name>",
                    ctx="the old attribute name must be gone from the .form")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_form_rename_immediately_after_module_write_updates_reference():
    """The native refactoring must build the just-written module before collecting references."""
    group = "RNImmediateGroup"
    renamed = group + "Renamed"
    _seed_form_group(group)
    source = ("&НаКлиенте\nПроцедура ImmediateRenameProbe()\n\tЭлементы."
              + group + ".Видимость = Ложь;\nКонецПроцедуры\n")
    written = call("write_module_source", {
        "projectName": PROJECT, **module_address(_FORM_MODULE_SRC_REL),
        "mode": "create", "source": source,
    })
    assert_ok(written, "write the reference immediately before rename")
    result = rename_call({
        "projectName": PROJECT, "objectFqn": _form_fqn("Group", group),
        "newName": renamed, "confirm": True,
    })
    assert_ok(result, "rename immediately after the write, without a settle or preview")
    assert_contains(result.text, "action: executed")
    poll_disk_contains(_FORM, "<name>" + renamed + "</name>")
    poll_disk_lacks(_FORM, "<name>" + group + "</name>")
    poll_disk_contains("src/" + _FORM_MODULE_SRC_REL,
                       "Элементы." + renamed + ".Видимость")
    poll_disk_lacks("src/" + _FORM_MODULE_SRC_REL, "Элементы." + group + ".")
    module = _form_module_source()
    assert_contains(module, "Элементы." + renamed + ".Видимость")
    assert_not_contains(module, "Элементы." + group + ".")
    details = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": ["Catalog.Catalog.Form.ItemForm"], "full": True,
    })
    assert_ok(details, "read back the renamed form element")
    assert_contains(details.text, "Form Structure")
    assert_contains(details.text, renamed)


def _seed_module(name, source):
    """A common module with the given source, written without waiting for its checks."""
    module = module_file("CommonModules/%s/Module.bsl" % name, "CommonModule." + name, "Module")
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "CommonModule." + name}),
              "create the common module " + name)
    assert_ok(call("write_module_source", {
        "projectName": PROJECT, **module_address(module), "mode": "create", "source": source, "awaitMarkers": False,
    }), "write the module " + name)
    return "src/CommonModules/%s/Module.bsl" % name


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_rename_immediately_after_another_rename_rewrites_the_callers():
    """#1617: the first rename rewrites the caller modules and Eclipse skips their automatic build, so the second
    rename must build them itself before it collects its callers. No pause between the calls, several rounds:
    without the build a round is missed only now and then."""
    module, module_next = "E2EЦены1617", "E2EПрайс1617"
    catalog, catalog_next = "E2EКлиенты1617", "E2EClients1617"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog." + catalog}), "create the catalog")
    _seed_module(module, "Функция Пересчитать() Экспорт\n\tВозврат 1;\nКонецФункции\n")
    russian = _seed_module("E2EЗапуск1617", (
        "Процедура Прямо() Экспорт\n\t{m}.Пересчитать();\nКонецПроцедуры\n\n"
        "Процедура Клиент() Экспорт\n\tА = Справочники.{c}.ПустаяСсылка();\nКонецПроцедуры\n\n"
        "Процедура СПараметром({m}) Экспорт\n\t{m}.Пересчитать();\nКонецПроцедуры\n").format(m=module, c=catalog))
    english = _seed_module("E2ERun1617", (
        "Procedure Direct() Export\n\t{m}.Пересчитать();\n\tA = Catalogs.{c}.EmptyRef();\nEndProcedure\n"
    ).format(m=module, c=catalog))
    parameter = "Процедура СПараметром(%s) Экспорт\n\t%s.Пересчитать();" % (module, module)
    settle_or_fail("the renames this setup precedes")

    for attempt in range(4):
        ctx = "round %d" % (attempt + 1)
        kind = "Справочник." if attempt % 2 else "Catalog."
        first = rename_call({"projectName": PROJECT, "objectFqn": kind + catalog, "newName": catalog_next,
                             "confirm": True, "awaitMarkers": False})
        assert_ok(first, "rename the catalog, " + ctx)
        kind = "ОбщийМодуль." if attempt % 2 else "CommonModule."
        second = rename_call({"projectName": PROJECT, "objectFqn": kind + module, "newName": module_next,
                              "confirm": True})
        assert_ok(second, "rename the module right after the catalog, " + ctx)
        assert_contains(second.text, "# Rename Completed", ctx)
        poll_disk_contains(russian, "Прямо() Экспорт\n\t%s.Пересчитать();" % module_next, ctx=ctx)
        poll_disk_contains(russian, "Справочники.%s.ПустаяСсылка()" % catalog_next, ctx=ctx)
        poll_disk_contains(russian, parameter, ctx="a parameter of the same name is not a reference, " + ctx)
        poll_disk_contains(english, "\t%s.Пересчитать();\n\tA = Catalogs.%s.EmptyRef();"
                           % (module_next, catalog_next), ctx=ctx)
        module, module_next = module_next, module
        catalog, catalog_next = catalog_next, catalog


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_rename_immediately_after_create_metadata_rewrites_the_caller():
    """#1617: a caller written just before, with another object created in between."""
    _seed_module("E2EPrices1617", "Function Recalculate() Export\n\tReturn 1;\nEndFunction\n")
    caller = _seed_module("E2ECaller1617", "Procedure Run() Export\n\tE2EPrices1617.Recalculate();\nEndProcedure\n")
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.E2EOther1617"}),
              "create an unrelated object right before the rename")
    renamed = rename_call({"projectName": PROJECT, "objectFqn": "CommonModule.E2EPrices1617",
                           "newName": "E2ETariffs1617", "confirm": True})
    assert_ok(renamed, "rename right after create_metadata")
    poll_disk_contains(caller, "\tE2ETariffs1617.Recalculate();")
    poll_disk_lacks(caller, "E2EPrices1617")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_confirm_renames_a_form_group_and_the_module_reference_follows():
    """The CASCADE, measured rather than assumed: a form-module reference to the element
    must be rewritten by the rename.

    This is the whole reason the branch calls EDT's own form refactoring instead of writing
    the name itself - a plain name write would leave the module's reference pointing at
    nothing, which is worse than refusing the rename. The probe is planted and READ BACK
    before the rename, so a module that never made it into the model fails the test here
    instead of turning the cascade assertion vacuous.
    """
    grp = "RNProbeGroup"
    _seed_form_group(grp)
    probe = (
        "&НаКлиенте\n"
        "Процедура E2ERenameProbe()\n"
        "\tЭлементы." + grp
        + ".Видимость = "
        "Ложь;\n"
        "КонецПроцедуры\n"
    )
    w = call("write_module_source", {
        "projectName": PROJECT, **module_address(_FORM_MODULE_SRC_REL),
        "mode": "create", "source": probe,
    })
    assert_ok(w, "plant a module reference to the group")
    settle_or_fail("the cascade rename this setup precedes")
    _poll_form_module_contains(grp, ctx="setup: the planted reference must be in the module")
    # GATE, not a sleep: a module written seconds ago may not be in EDT's index yet, and a
    # rename that runs first simply finds no BSL reference to rewrite. The preview is the
    # observable that says the cascade WILL include the module, so poll it until it does.
    # The marker is the PLANTED LINE as the preview's code context renders it - not the
    # change-point TYPE tag `bslRef`, which several unrelated native changes also carry and
    # which would therefore let the gate open on something else entirely.
    _await_preview_change_point(_form_fqn("Group", grp), "RNProbeGroupRenamed",
                                "Элементы." + grp)

    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": _form_fqn("Group", grp),
        "newName": "RNProbeGroupRenamed",
        "confirm": True,
    })
    assert_ok(r, "rename the group (confirm)")
    poll_disk_contains(_FORM, "<name>RNProbeGroupRenamed</name>",
                       ctx="the renamed group must land in the .form")
    # Polled, and polled SEPARATELY from the .form: the two are exported independently, so the
    # form landing proves nothing about the module. read_module_source is a file read behind the
    # wire (see _form_module_source), which is why a single read here would be an export-ordering
    # race dressed up as a cascade assertion.
    module = _poll_form_module_contains(
        "RNProbeGroupRenamed",
        ctx="the module reference must follow the rename - this is the cascade")
    assert ("%s." % grp) not in module.replace("RNProbeGroupRenamed", ""), \
        "no reference to the OLD group name may survive in the module: %r" % module


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_renaming_a_form_element_also_refreshes_its_derived_title():
    """A form rename is NOT a name-only edit, and the guide says so because of this test.

    EDT's form refactoring also refreshes the element's derived title: an untitled group renamed
    to `RNTitleGroupRenamed` comes back titled "Rn title group renamed". That is EDT's behaviour,
    not something this branch asks for - but the guide claimed "only this identifier changes", and
    an unpinned doc claim is how that sentence survived being false. Pinning it here means the day
    EDT stops doing it, the sentence gets revisited instead of quietly rotting.
    """
    _settle_before_rename()  # executes a real rename - see the helper
    grp = "RNTitleGroup"
    _seed_form_group(grp)
    before = _form_item_titles(grp)
    assert before == [], "the seeded group must start untitled, got %r" % (before,)

    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": _form_fqn("Group", grp),
        "newName": grp + "Renamed",
        "confirm": True,
    })
    assert_ok(r, "rename the untitled group (confirm)")
    poll_disk_contains(_FORM, "<name>%sRenamed</name>" % grp,
                       ctx="the renamed group must land in the .form")
    after = _form_item_titles(grp + "Renamed")
    assert after, ("EDT is documented to derive a title on a form rename; the renamed group "
                   "carries none, so the guide's claim needs revisiting: %r" % (after,))
    # Not merely "a title appeared": it must be derived from the NEW name. A title carrying the
    # old name, an empty value or arbitrary text would satisfy a non-emptiness check while making
    # the documented behaviour something else entirely. EDT's exact casing is not pinned here -
    # over-fitting its word-splitting would turn a cosmetic change upstream into a red test.
    values = [text for _, text in after if text]
    assert values, "the derived title must carry a value, got %r" % (after,)
    assert any("renamed" in text.lower() for text in values), \
        ("the title must be derived from the NEW name (it should read like 'Rn title group "
         "renamed'), got %r" % (values,))


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_form_handler_address_is_refused_with_the_rebind_path():
    # A handler FQN names an EVENT BINDING; its leaf is the event name, which the platform
    # owns. Refusing it as "not found" would send an agent hunting for an element that is
    # right there, so the refusal has to name the operation the caller actually wants.
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "Catalog.Catalog.Form.ItemForm.Handler.OnOpen",
        "newName": "OnOpened",
        "confirm": True,
    })
    err = assert_error(r, "renaming a form event handler")
    assert_error_quality(err, names=["handler"], suggests=["modify_metadata", "procedure"],
                         ctx="a handler address is refused with the rebind path")
    assert_no_diff("a refused rename must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_bare_column_address_is_refused_with_the_owner_shape():
    # A column belongs to a collection form ATTRIBUTE, so a bare Column.X addresses nothing.
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": _form_fqn("Column", "RNBareColumn"),
        "newName": "RNBareColumnRenamed",
        "confirm": True,
    })
    err = assert_error(r, "renaming through a bare column address")
    # The suggestion has to be a phrase the OLD generic "Object not found: <fqn>. Check the FQN
    # format ..." could never carry: that message quotes the FQN back, so asserting on the word
    # "Column" alone passed against the very defect this test is named for (measured by pinning
    # the stand to the pre-fix jar).
    assert_error_quality(err, names=["RNBareColumn"],
                         suggests=["belongs to a collection form attribute"],
                         ctx="a bare column address is refused with the owner-bearing shape")
    assert_no_diff("a refused rename must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_designer_owned_child_is_refused_and_points_at_its_owner():
    # CodeExtendedTooltip IS addressable (an ExtendedTooltip is a Decoration), which is
    # precisely why the refusal cannot be made by address - it is made by the resolved
    # element's ECLASS. The fixture carries it, so nothing is seeded here.
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": _form_fqn("Decoration", "CodeExtendedTooltip"),
        "newName": "RenamedTooltip",
        "confirm": True,
    })
    err = assert_error(r, "renaming a designer-owned extended tooltip")
    assert_error_quality(err, names=["CodeExtendedTooltip", "ExtendedTooltip"],
                         suggests=["OWNING"],
                         ctx="a designer-owned child is refused and points at its owner")
    assert_no_diff("a refused rename must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_a_name_a_sibling_already_bears_is_refused():
    _seed_form_attribute("RNDupA")
    _seed_form_attribute("RNDupB")
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": _form_fqn("Attribute", "RNDupA"),
        "newName": "RNDupB",
        "confirm": True,
    })
    err = assert_error(r, "renaming onto a taken sibling name")
    assert_error_quality(err, names=["RNDupB"], suggests=["already exists"],
                         ctx="a duplicate form-element name is refused")
    assert_contains(read_disk(_FORM), "RNDupA",
                    "the refused rename must leave the original name in place")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_a_missing_form_element_is_reported_as_such():
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": _form_fqn("Field", "RNNoSuchField_e2e"),
        "newName": "Whatever",
        "confirm": True,
    })
    err = assert_error(r, "renaming a form element that does not exist")
    # "Form element not found", not the mdclass path's "Object not found": the FQN did reach the
    # form branch and the branch is what failed to resolve it. Asserting on the bare words "not
    # found" would be satisfied by the old code, which never reached a form at all.
    assert_error_quality(err, names=[], suggests=["Form element not found"],
                         ctx="a missing form element is reported by the FORM branch")
    assert_no_diff("a refused rename must not change the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# newName must be a legal 1C identifier - ONE rule, both branches
#
# The verdict is the platform's own predicate (StringUtils.isValidName), applied
# before anything is resolved, so the mdclass path and the form path answer alike.
# Without it a rename to "Bad.Name" SUCCEEDS: the write lands, but the result is
# addressable by no FQN (the dot is the FQN separator) and the cascade rewrites the
# module into something that no longer parses - with the old name already gone.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_a_dotted_new_name_is_refused_on_the_mdclass_path():
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": "CommonModule.Calc",
        "newName": "Bad.Name",
        "confirm": True,
    })
    err = assert_error(r, "renaming a module to a dotted name")
    assert_error_quality(err, names=["Bad.Name"], suggests=["letters, digits and underscores"],
                         ctx="a dotted new name names the bad value and states the rule")
    assert_contains(_commonmodule_names("Calc"), "Calc",
                    "the module must keep its original name")
    assert_no_diff("a refused rename must not change the project on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_a_dotted_new_name_is_refused_on_the_form_path_too():
    # Same rule, other branch: one point of judgment, so the form path cannot drift.
    _seed_form_attribute("RNBadNameAttr")
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": _form_fqn("Attribute", "RNBadNameAttr"),
        "newName": "Bad.Name",
        "confirm": True,
    })
    err = assert_error(r, "renaming a form attribute to a dotted name")
    assert_error_quality(err, names=["Bad.Name"], suggests=["letters, digits and underscores"],
                         ctx="the form branch refuses the same illegal name")
    assert_contains(read_disk(_FORM), "RNBadNameAttr",
                    "the attribute must keep its original name")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_a_cyrillic_new_name_is_accepted():
    _settle_before_rename()  # executes a real rename - see the helper
    # The other half: the rule must not become a blanket refusal. A Cyrillic name is legal
    # 1C, and a hand-written ASCII rule would have passed every assertion above while
    # rejecting half the configurations in the country.
    _seed_form_attribute("RNCyrillicAttr")
    new_name = "РеквизитE2E"
    r = rename_call({
        "projectName": PROJECT,
        "objectFqn": _form_fqn("Attribute", "RNCyrillicAttr"),
        "newName": new_name,
        "confirm": True,
    })
    assert_ok(r, "rename a form attribute to a Cyrillic name")
    poll_disk_contains(_FORM, "<name>%s</name>" % new_name,
                       ctx="a Cyrillic name is a legal 1C name and must land on disk")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_palette_color_rename_preserves_the_object():
    old, new = "McpE2ePalette", "McpE2ePaletteRenamed"
    created = call("create_metadata", {"projectName": PROJECT, "fqn": "PaletteColor." + old})
    assert_ok(created, "seed the palette color to rename")
    assert_contains(read_disk("src/PaletteColors/{0}/{0}.mdo".format(old)),
                    "<name>" + old + "</name>", "seed is exported before rename")
    _settle_before_rename()
    before = tree_snapshot()
    preview = rename_call({"projectName": PROJECT, "objectFqn": "PaletteColor." + old, "newName": new})
    assert_ok(preview, "preview palette rename")
    assert_contains(preview.text, "preview", "rename is previewed")
    assert_tree_unchanged(before, "rename preview preserves the palette color")
    renamed = rename_call({"projectName": PROJECT, "objectFqn": "PaletteColor." + old,
                           "newName": new, "confirm": True})
    assert_ok(renamed, "rename palette color through the shared resolver")
    poll_disk_contains("src/PaletteColors/{0}/{0}.mdo".format(new), "<name>" + new + "</name>",
                       ctx="renamed palette object is exported")
    poll_disk_path_gone("src/PaletteColors/{0}/{0}.mdo".format(old), ctx="old palette file is removed")
    poll_disk_contains("src/Configuration/Configuration.mdo",
                       "<paletteColors>PaletteColor." + new + "</paletteColors>", ctx="new reference is exported")
    poll_disk_lacks("src/Configuration/Configuration.mdo",
                    "<paletteColors>PaletteColor." + old + "</paletteColors>", ctx="old reference is removed")
    details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": ["PaletteColor." + new]})
    assert_ok(details, "read back the renamed palette object")
    assert_contains(details.text, "PaletteColor: " + new, "new Name resolves")
    assert_contains(details.text, "| Color | RGB(0, 0, 0) |", "rename preserves the stored color")
    listed = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": "PaletteColors"})
    assert_ok(listed, "read back palette collection after rename")
    assert_contains(listed.text, "| " + new + " |", "new Name appears in the model")
    assert_not_contains(listed.text, "| " + old + " |", "old Name is gone from the model")


# ──────────────────────────────────────────────────────────────────────────────
# Markers after a confirm (#1067 part C): markersIncomplete / newMarkerCount / "New markers"
# and "Handlers named after the old name"
# ──────────────────────────────────────────────────────────────────────────────

_MARKER_SEVERITIES = ("BLOCKER", "CRITICAL", "MAJOR", "MINOR", "TRIVIAL")


def _fm_get(markdown, key):
    """One scalar of the executed answer's front matter, or None when the key is absent."""
    head = markdown.split("\n---\n", 1)[0]
    prefix = key + ": "
    for line in head.splitlines():
        if line.startswith(prefix):
            return line[len(prefix):].strip()
    return None


def _new_marker_rows(text):
    """The rows of the "New markers" table: dicts of severity, check, location, line, message."""
    rows = []
    for line in text.split("## Validation", 1)[-1].splitlines():
        cells = split_markdown_row(line)
        if len(cells) == 5 and cells[0] in _MARKER_SEVERITIES:
            rows.append({"severity": cells[0], "check": cells[1], "location": cells[2],
                         "line": cells[3], "message": cells[4]})
    return rows


def _require_complete(text, what):
    """Only validationPending (EDT validation did not finish in the budget) may skip; anything else fails."""
    incomplete = _fm_get(text, "markersIncomplete")
    if incomplete is None:
        raise AssertionError("%s: the executed answer carries no markersIncomplete:\n%s" % (what, text[:800]))
    if incomplete == "true":
        reason = _fm_get(text, "markersIncompleteReason")
        if reason == "validationPending":
            # Only a timeout may skip; an observation that failed or could not be made is a failure.
            raise E2ESkip("%s: EDT validation did not finish within the budget (%s)" % (what, reason))
        raise AssertionError("%s: unexpected incomplete report (%s):\n%s" % (what, reason, text[:800]))


def _project_errors_text(module_fqn=None):
    args = {"projectName": PROJECT}
    if module_fqn is not None:
        args["modules"] = [{"fqn": module_fqn}]
    r = call("get_project_errors", args)
    assert_ok(r, "get_project_errors")
    return r.text


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_confirm_reports_the_marker_the_renamed_object_gets():
    # Why not "skip a reference and expect the marker on the old name": measured on a live EDT, a
    # BSL module that merely references the renamed object (even one EDT itself rewrote) is NOT
    # re-validated after a rename - the marker shows up only once something re-validates it
    # (revalidate_objects, clean_project) - so no wait could see it. EDT does validate the renamed
    # object itself at once: "Ref" is a standard attribute name, so the renamed attribute is invalid.
    _settle_before_rename()  # executes a real rename - see the helper
    before = _project_errors_text()
    r = rename_call({"projectName": PROJECT, "objectFqn": "Catalog.Catalog.Attribute.Attribute",
                     "newName": "Ref", "confirm": True})
    assert_ok(r, "rename the attribute to a reserved standard-attribute name")
    assert_contains(r.text, "action: executed", "the rename applied")
    _require_complete(r.text, "reserved attribute name")
    count = int(_fm_get(r.text, "newMarkerCount"))
    assert count >= 1, "the renamed attribute must give a new marker:\n" + r.text[:1200]
    assert_contains(r.text, "## Validation", "the answer carries the validation section")
    rows = [row for row in _new_marker_rows(r.text) if row["location"].startswith("Catalog.Catalog")]
    assert rows, "a new marker must be located on the renamed attribute's catalog:\n" + r.text[:1600]
    assert_contains(rows[0]["message"], "Ref", "the marker names the reserved attribute name")
    # Anti-cheat: the marker really stands in EDT, not only in the report, and was not there before.
    errors = _project_errors_text()
    assert_contains(errors, rows[0]["message"][:40], "get_project_errors must confirm the reported marker")
    assert_not_contains(before, rows[0]["message"][:40], "the marker must be new, not a pre-existing one")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_confirm_old_markers_of_a_renamed_module_are_not_new():
    _settle_before_rename()  # executes a real rename - see the helper
    old_module = "CommonModule.Error Module"
    before = _project_errors_text("CommonModule.Error")
    assert_not_contains(before, "# No Errors Found", "fixture precondition: CommonModule.Error carries markers")
    r = rename_call({"projectName": PROJECT, "objectFqn": "CommonModule.Error",
                     "newName": "ErrorMoved", "confirm": True})
    assert_ok(r, "rename the module that already carries markers")
    assert_contains(r.text, "action: executed", "the rename applied")
    _require_complete(r.text, "renamed module with old markers")
    # EDT does not carry a renamed module's markers to its new path until the module is revalidated (seen on the
    # stand, 2026-12-02: get_project_errors on the new path is empty right after the rename): they stay on the OLD
    # path meanwhile. The diff therefore compares both snapshots on the path after the rename, so the module's old
    # markers must not be reported as new wherever EDT keeps them at the moment, and a row never shows the old
    # path. The positive reader check is parked (.devtool card).
    new_module = "CommonModule.ErrorMoved Module"
    count = int(_fm_get(r.text, "newMarkerCount"))
    rows = _new_marker_rows(r.text)
    assert len(rows) == min(count, 20), \
        "the table lists the new markers (capped at 20): %d vs %d" % (len(rows), count)
    for row in rows:
        assert row["location"] != old_module, \
            "a new-marker row shows the module after the rename, never the old one: %r" % (row,)
        assert ".bsl" not in row["location"], "a module is named by its pair, never by a path: %r" % (row,)
        if row["location"] == new_module:
            # The same marker (same message) that Error had is the OLD marker, whichever path EDT has it on.
            assert row["message"] not in before, \
                "a marker the module already had before the rename must not be reported as new: %r" % (row,)


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_confirm_form_field_rename_lists_handlers_named_after_the_old_name():
    attr, fld, proc = "EHAttr", "EHField", "EHFieldOnChange"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": _form_fqn("Attribute", attr)}),
              "seed form attribute")
    settle_or_fail("the field seed")
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": _form_fqn("Field", fld),
                                       "properties": [{"name": "dataPath", "value": attr}]}),
              "seed the field")
    settle_or_fail("the handler seed")
    assert_ok(call("create_metadata", {"projectName": PROJECT,
                                       "fqn": _form_fqn("Field", fld) + ".Handler.OnChange",
                                       "properties": [{"name": "procedure", "value": proc}]}),
              "bind the OnChange handler")
    assert_ok(call("write_module_source", {
        "projectName": PROJECT, **module_address(_FORM_MODULE_SRC_REL), "mode": "create",
        "source": "&НаКлиенте\nПроцедура " + proc + "(Элемент)\nКонецПроцедуры\n"}),
        "write the handler procedure")
    _settle_before_rename()
    errors = call("get_project_errors", {"projectName": PROJECT, "objects": ["Catalog.Catalog.Form.ItemForm"]})
    assert_ok(errors, "form markers before the rename")
    assert_not_contains(errors.text, "form-legacy-check-event-handler",
                        "fixture precondition: the handler is bound to an existing procedure")
    r = rename_call({"projectName": PROJECT, "objectFqn": _form_fqn("Field", fld),
                     "newName": fld + "Renamed", "confirm": True})
    assert_ok(r, "rename the field")
    assert_contains(r.text, "action: executed", "the rename applied")
    assert_contains(r.text, "## Handlers named after the old name", "the stale handler is reported")
    assert_contains(r.text, proc, "the procedure that still carries the old name is listed")
    # EDT leaves the binding alone, and so must we: the report changed nothing.
    poll_disk_contains(_FORM, "<name>" + proc + "</name>", ctx="the binding stays on the old procedure")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_confirm_clean_attribute_rename_has_a_consistent_marker_report():
    _settle_before_rename()  # executes a real rename - see the helper
    r = rename_call({"projectName": PROJECT, "objectFqn": "Catalog.Catalog.Attribute.Attribute",
                     "newName": "AttributeMarked", "confirm": True})
    assert_ok(r, "rename the attribute")
    assert_contains(r.text, "action: executed", "the rename applied")
    _require_complete(r.text, "attribute rename")
    count = int(_fm_get(r.text, "newMarkerCount"))
    rows = _new_marker_rows(r.text)
    assert len(rows) == min(count, 20), "the table lists the new markers (capped at 20): %d vs %d" % (len(rows), count)
    assert_not_contains(r.text, "markerCount:", "a rename reports only the new markers, not a full list")
    if rows:
        errors = _project_errors_text()
        for row in rows[:3]:
            assert_contains(errors, row["message"][:40], "a reported new marker must stand in get_project_errors")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_confirm_await_markers_false_skips_the_report():
    _settle_before_rename()  # executes a real rename - see the helper
    r = rename_call({"projectName": PROJECT, "objectFqn": "Catalog.Catalog.Attribute.Attribute",
                     "newName": "AttributeSkipped", "confirm": True, "awaitMarkers": False})
    assert_ok(r, "rename with awaitMarkers=false")
    assert_contains(r.text, "action: executed", "the rename applied")
    assert _fm_get(r.text, "markersSkipped") == "true", "skipped must be said in the front matter:\n" + r.text[:600]
    assert _fm_get(r.text, "newMarkerCount") is None, "nothing was read, so there is no count"
    assert_not_contains(r.text, "New markers", "no table without a read")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_preview_ignores_await_markers():
    before = tree_snapshot()
    r = rename_call({"projectName": PROJECT, "objectFqn": "Catalog.Catalog.Attribute.Attribute",
                     "newName": "AttributePreview", "awaitMarkers": True})
    assert_ok(r, "preview with awaitMarkers=true")
    assert_contains(r.text, "action: preview", "still a preview")
    for key in ("markersIncomplete", "newMarkerCount", "markersSkipped", "## Validation"):
        assert_not_contains(r.text, key, "a preview carries no marker report (" + key + ")")
    assert_tree_unchanged(before, "preview must not change the project")
