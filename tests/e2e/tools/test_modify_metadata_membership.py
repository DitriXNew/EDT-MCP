"""
e2e tests for modify_metadata's generic `content[]` payload on the three membership-list kinds it
gained in #174 v2 (beyond the v1 CommonAttribute owners - those live in
test_modify_metadata_common_attribute.py):

  * ExchangePlan.content     - which objects a node exchanges; each entry carries an `autoRecord`
                               (Allow / Deny) change-registration flag.
                               content=[{op?:'add'|'remove', metadata:'Catalog.X', autoRecord?:'Allow'|'Deny'}]
  * Catalog.owners           - the objects a subordinate catalog belongs to (plain refs, no flag).
                               content=[{op?:'add'|'remove', metadata:'Catalog.Owner'}]
  * Document.registerRecords - the registers a document posts движения to (plain refs, no flag).
                               content=[{op?:'add'|'remove', metadata:'InformationRegister.Reg'}]

ONE generic `content[]` param dispatched by the resolved FQN's kind (the author's "generic content[]"
intent). Adding is idempotent; removing detaches by FQN. Each change goes through a BM write
transaction and force-exports the top object's `.mdo`. The success payload carries the same
`content` counts object {added, updated, removed} + action="modified" as the v1 CommonAttribute path.

  * FunctionalOption.content - a plain `properties` list reference (not the `content[]` payload, which
                               a functional option does not take): it also takes a NESTED subsystem by
                               its whole chain (#1053).

reset: kind="write-metadata" -> reset_fixture()+reset_model() after each test.

FIXTURE NOTE: the shipped TestConfiguration has NO ExchangePlan, no subordinate Catalog and no
Document with a register, so each test CREATES the objects it needs via create_metadata in its own
setup (with a UNIQUE name per test - a created top object is not guaranteed to be reverted before the
next test, like the StyleItem / DynamicList e2e tests). Because the setup legitimately dirties the
tree, the negative "nothing written" assertions snapshot the tree AFTER the setup
(tree_snapshot / assert_tree_unchanged) rather than assert_no_diff; the wrong-target rejections that
need no seeding of the container use the fixture Catalog.Catalog directly and assert_no_diff.
"""

from harness import (
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_no_diff,
    assert_tree_unchanged,
    tree_snapshot,
    poll_diff_contains,
    poll_disk_contains,
    poll_disk_lacks,
    read_disk,
    wait_for_project_ready,
    e2e_test,
    PROJECT,
)


def _details_text(fqn):
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
    assert_ok(r, "get_metadata_details for " + fqn)
    return r.text


def _create_ok(fqn, ctx):
    """Seed a metadata object and wait for the derived-data rebuild to settle (a dependent create /
    modify would otherwise hit the BUILDING write-guard)."""
    r = call("create_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(r, ctx)
    wait_for_project_ready()
    return r


def _content_counts(r, ctx):
    """The success payload's {added, updated, removed} counts (the same shape as the v1 path)."""
    assert r.structured is not None, "%s: JSON tool must return structuredContent: %r" % (ctx, r.raw)
    assert r.structured.get("action") == "modified", "%s: must report modified: %r" % (ctx, r.structured)
    return r.structured.get("content") or {}


# ══════════════════════════════════════════════════════════════════════════════
# ExchangePlan.content — a wrapper list with a per-entry autoRecord (Allow / Deny)
# ══════════════════════════════════════════════════════════════════════════════

# get_metadata_details renders a non-empty content list as an `Object | AutoRecord` table (#908);
# an empty list renders no table at all.
_XP_CONTENT_HEADER = "| Object | AutoRecord |"


# The .mdo folder / file that owns an ExchangePlan's content list.
def _plan_mdo(plan):
    return "src/ExchangePlans/%s/%s.mdo" % (plan, plan)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_exchange_plan_content_add_idempotent_update_remove():
    # Seed an ExchangePlan (the node) + a Catalog it will exchange (a valid content member).
    plan, member = "E2EXPContent", "E2EXPMemberCat"
    plan_fqn = "ExchangePlan." + plan
    member_fqn = "Catalog." + member
    _create_ok(member_fqn, "seed the exchanged catalog")
    _create_ok(plan_fqn, "seed the exchange plan")

    # Precondition (anti-cheat): the plan starts with an EMPTY content list, so a no-op FAILS the diff.
    assert _XP_CONTENT_HEADER not in _details_text(plan_fqn), \
        "the fresh exchange plan must start with no content"

    # (1) ADD with autoRecord=Allow.
    add = call("modify_metadata", {
        "projectName": PROJECT, "fqn": plan_fqn,
        "content": [{"op": "add", "metadata": member_fqn, "autoRecord": "Allow"}],
    })
    assert_ok(add, "add the catalog to the exchange plan content")
    counts = _content_counts(add, "exchange-plan add")
    assert counts.get("added") == 1, "exactly one member must be added: %r" % (add.structured,)
    assert counts.get("updated") == 0 and counts.get("removed") == 0, \
        "a fresh add must not update / remove: %r" % (add.structured,)
    # ON-DISK: the member FQN lands in the plan's content block, with the Allow auto-record flag.
    poll_diff_contains(member_fqn, ctx="the exchanged member FQN must land in the content on disk")
    poll_diff_contains("<autoRecord>Allow</autoRecord>",
                       ctx="the autoRecord=Allow flag must serialize for the added member")
    # MODEL read-back: the plan's Content table now lists the member with its flag (issue #908).
    assert_contains(_details_text(plan_fqn), "| %s | Allow |" % member_fqn,
                    "the model read-back must show the new member and its autoRecord")

    # (2) IDEMPOTENT re-add with a DIFFERENT autoRecord -> UPDATE (not add), no duplicate row.
    upd = call("modify_metadata", {
        "projectName": PROJECT, "fqn": plan_fqn,
        "content": [{"op": "add", "metadata": member_fqn, "autoRecord": "Deny"}],
    })
    assert_ok(upd, "re-add the same member with a different autoRecord (idempotent)")
    ucounts = _content_counts(upd, "exchange-plan re-add")
    assert ucounts.get("added") == 0 and ucounts.get("updated") == 1, \
        "a re-add of a listed member must UPDATE (not add) its autoRecord: %r" % (upd.structured,)
    # 'Deny' is the AutoRegistrationChanges EMF default, so flipping Allow->Deny writes NO
    # <autoRecord> element (EMF omits a default value) -> the Allow flag DISAPPEARS from disk.
    poll_disk_lacks(_plan_mdo(plan), "<autoRecord>Allow</autoRecord>",
                    ctx="updating to the default autoRecord=Deny drops the Allow flag from the .mdo")
    # No duplicate ROW: exactly one content item references the member on disk (a robust XML-tag
    # count). The added==0 count above already proves the re-add created no new item; this pins it
    # on disk, and the read-back shows the one row with its new flag.
    assert read_disk(_plan_mdo(plan)).count("<mdObject>%s</mdObject>" % member_fqn) == 1, \
        "the idempotent re-add must NOT duplicate the member on disk"
    updated = _details_text(plan_fqn)
    assert_contains(updated, "| %s | Deny |" % member_fqn,
                    "the model read-back must show the updated autoRecord")
    assert updated.count("| %s |" % member_fqn) == 1, \
        "the read-back must list the member once: %r" % updated

    # (3) REMOVE -> the member is detached from the content.
    rem = call("modify_metadata", {
        "projectName": PROJECT, "fqn": plan_fqn,
        "content": [{"op": "remove", "metadata": member_fqn}],
    })
    assert_ok(rem, "remove the member from the exchange plan content")
    rcounts = _content_counts(rem, "exchange-plan remove")
    assert rcounts.get("removed") == 1, "exactly one member must be removed: %r" % (rem.structured,)
    assert rcounts.get("added") == 0 and rcounts.get("updated") == 0, \
        "a pure remove must not add / update: %r" % (rem.structured,)
    poll_disk_lacks(_plan_mdo(plan), member_fqn,
                    ctx="the detached member must be gone from the exchange plan .mdo")
    assert _XP_CONTENT_HEADER not in _details_text(plan_fqn), \
        "the model read-back must show the content item removed"


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_exchange_plan_content_russian_token():
    # The TYPE token is bilingual: 'ПланОбмена' (= ExchangePlan) and 'Справочник' (= Catalog)
    # resolve the same node + member; only the token is bilingual, the Name is never translated.
    plan, member = "E2EXPRu", "E2EXPRuCat"
    plan_fqn = "ExchangePlan." + plan
    _create_ok("Catalog." + member, "seed the exchanged catalog")
    _create_ok(plan_fqn, "seed the exchange plan")

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "ПланОбмена." + plan,
        "content": [{"op": "add",
                     "metadata": "Справочник." + member,
                     "autoRecord": "Allow"}],
    })
    assert_ok(r, "add a member addressed by the Russian type tokens")
    assert _content_counts(r, "exchange-plan RU add").get("added") == 1, \
        "the bilingual tokens must resolve the same node/member and add it: %r" % (r.structured,)
    poll_diff_contains("Catalog." + member,
                       ctx="the Russian-token member must serialize to the canonical Catalog FQN")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_exchange_plan_content_reject_non_member_kind():
    # A CommonModule is not a data-bearing object - it cannot be a member of an exchange plan's
    # content (only Catalog / Document / InformationRegister / Constant / BusinessProcess & co. are
    # valid content, mirroring EDT's own content picker). The reject must name the bad FQN and NOT
    # write anything. The exchange plan is seeded; the reject is a kind failure so nothing is added
    # on top of the seeding.
    plan = "E2EXPContentBad"
    plan_fqn = "ExchangePlan." + plan
    not_member = "CommonModule.OK"      # a fixture common module - not a valid content member
    _create_ok(plan_fqn, "seed the exchange plan")
    before = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": plan_fqn,
        "content": [{"op": "add", "metadata": not_member}],
    })
    e = assert_error(r, "add an object that is not a valid exchange plan content member")
    assert_error_quality(e, names=[not_member], suggests=["exchange plan"],
                         ctx="a non-content-member is rejected with the object named + an exchange plan hint")
    assert_tree_unchanged(before, "a rejected non-member add must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_content_payload_on_non_dispatch_kind_is_error():
    # A content payload aimed at an FQN kind that has NO membership list (an InformationRegister is
    # neither a CommonAttribute nor an ExchangePlan/Catalog/Document) must be a clean, actionable
    # error - it must NOT silently fall through to the generic property path.
    reg = "E2ERegNoContent"
    reg_fqn = "InformationRegister." + reg
    _create_ok(reg_fqn, "seed a register that carries no content list")
    before = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": reg_fqn,
        "content": [{"op": "add", "metadata": reg_fqn}],
    })
    e = assert_error(r, "content payload aimed at a kind with no membership list")
    assert_error_quality(e, names=["content"],
                         suggests=["CommonAttribute", "ExchangePlan", "Catalog", "Document"],
                         ctx="a content payload lists the four kinds that accept it")
    assert_tree_unchanged(before, "a rejected content payload on the wrong kind must change nothing")


# ══════════════════════════════════════════════════════════════════════════════
# Catalog.owners — plain owner refs (a subordinate catalog belongs to its owners)
# ══════════════════════════════════════════════════════════════════════════════

def _catalog_mdo(cat):
    return "src/Catalogs/%s/%s.mdo" % (cat, cat)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_catalog_owners_add_idempotent_remove():
    # Seed the subordinate catalog + its owner catalog.
    sub, owner = "E2ESubCat", "E2EOwnerCat"
    sub_fqn = "Catalog." + sub
    owner_fqn = "Catalog." + owner
    _create_ok(owner_fqn, "seed the owner catalog")
    _create_ok(sub_fqn, "seed the subordinate catalog")

    # (1) ADD the owner.
    add = call("modify_metadata", {
        "projectName": PROJECT, "fqn": sub_fqn,
        "content": [{"op": "add", "metadata": owner_fqn}],
    })
    assert_ok(add, "attach the owner to the subordinate catalog")
    counts = _content_counts(add, "catalog owners add")
    assert counts.get("added") == 1, "exactly one owner must be added: %r" % (add.structured,)
    assert counts.get("removed") == 0 and counts.get("updated", 0) == 0, \
        "a fresh owner add must not remove / update: %r" % (add.structured,)
    # ON-DISK: the owner FQN lands in the subordinate catalog's <owners> block.
    poll_diff_contains("<owners>%s</owners>" % owner_fqn,
                       ctx="the owner FQN must land in the catalog's <owners> block on disk")

    # (2) IDEMPOTENT re-add (owners carry no flag) -> nothing added, no duplicate.
    again = call("modify_metadata", {
        "projectName": PROJECT, "fqn": sub_fqn,
        "content": [{"op": "add", "metadata": owner_fqn}],
    })
    assert_ok(again, "re-add the same owner (idempotent)")
    acounts = _content_counts(again, "catalog owners re-add")
    assert acounts.get("added") == 0 and acounts.get("removed") == 0 and acounts.get("updated", 0) == 0, \
        "a flagless re-add of a listed owner must be a pure no-op: %r" % (again.structured,)

    # (3) REMOVE -> the owner is detached.
    rem = call("modify_metadata", {
        "projectName": PROJECT, "fqn": sub_fqn,
        "content": [{"op": "remove", "metadata": owner_fqn}],
    })
    assert_ok(rem, "detach the owner from the subordinate catalog")
    rcounts = _content_counts(rem, "catalog owners remove")
    assert rcounts.get("removed") == 1, "exactly one owner must be removed: %r" % (rem.structured,)
    poll_disk_lacks(_catalog_mdo(sub), "<owners>%s</owners>" % owner_fqn,
                    ctx="the detached owner must be gone from the catalog .mdo")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_catalog_owners_russian_token():
    # 'Справочник' (= Catalog) type token resolves the same subordinate + owner.
    sub, owner = "E2ESubCatRu", "E2EOwnerCatRu"
    sub_fqn = "Catalog." + sub
    owner_fqn = "Catalog." + owner
    _create_ok(owner_fqn, "seed the owner catalog")
    _create_ok(sub_fqn, "seed the subordinate catalog")

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "Справочник." + sub,
        "content": [{"op": "add",
                     "metadata": "Справочник." + owner}],
    })
    assert_ok(r, "attach an owner addressed by the Russian type token")
    assert _content_counts(r, "catalog owners RU add").get("added") == 1, \
        "the Russian token must resolve the same owner and add it: %r" % (r.structured,)
    poll_diff_contains("<owners>%s</owners>" % owner_fqn,
                       ctx="the Russian-token owner must serialize to the canonical Catalog FQN")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_catalog_owners_reject_non_owner_kind():
    # A CommonModule cannot OWN a subordinate catalog (it is not a valid CatalogOwner). The reject
    # must name the bad FQN and NOT write anything. The subordinate catalog is seeded; the reject is a
    # resolution/kind failure so nothing is added on top of the seeding.
    sub = "E2ESubCatBad"
    sub_fqn = "Catalog." + sub
    not_owner = "CommonModule.OK"      # a fixture common module - not a CatalogOwner kind
    _create_ok(sub_fqn, "seed the subordinate catalog")
    before = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": sub_fqn,
        "content": [{"op": "add", "metadata": not_owner}],
    })
    e = assert_error(r, "attach an object that is not a valid catalog owner")
    assert_error_quality(e, names=[not_owner], suggests=["owner"],
                         ctx="a non-CatalogOwner is rejected with the object named + an owner hint")
    assert_tree_unchanged(before, "a rejected non-owner add must change nothing")


# ══════════════════════════════════════════════════════════════════════════════
# Document.registerRecords — plain register refs (a document posts движения to them)
# ══════════════════════════════════════════════════════════════════════════════

def _document_mdo(doc):
    return "src/Documents/%s/%s.mdo" % (doc, doc)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_document_register_records_add_idempotent_remove():
    # Seed the document + an InformationRegister it posts to.
    doc, reg = "E2ERecDoc", "E2ERecReg"
    doc_fqn = "Document." + doc
    reg_fqn = "InformationRegister." + reg
    _create_ok(reg_fqn, "seed the target register")
    _create_ok(doc_fqn, "seed the document")

    # (1) ADD the register record.
    add = call("modify_metadata", {
        "projectName": PROJECT, "fqn": doc_fqn,
        "content": [{"op": "add", "metadata": reg_fqn}],
    })
    assert_ok(add, "attach the register to the document's registerRecords")
    counts = _content_counts(add, "document registerRecords add")
    assert counts.get("added") == 1, "exactly one register must be added: %r" % (add.structured,)
    assert counts.get("removed") == 0 and counts.get("updated", 0) == 0, \
        "a fresh register add must not remove / update: %r" % (add.structured,)
    # ON-DISK: the register FQN lands in the document's <registerRecords> block.
    poll_diff_contains("<registerRecords>%s</registerRecords>" % reg_fqn,
                       ctx="the register FQN must land in the document's <registerRecords> block on disk")

    # (2) IDEMPOTENT re-add (flagless) -> nothing added, no duplicate.
    again = call("modify_metadata", {
        "projectName": PROJECT, "fqn": doc_fqn,
        "content": [{"op": "add", "metadata": reg_fqn}],
    })
    assert_ok(again, "re-add the same register (idempotent)")
    acounts = _content_counts(again, "document registerRecords re-add")
    assert acounts.get("added") == 0 and acounts.get("removed") == 0 and acounts.get("updated", 0) == 0, \
        "a flagless re-add of a listed register must be a pure no-op: %r" % (again.structured,)

    # (3) REMOVE -> the register record is detached.
    rem = call("modify_metadata", {
        "projectName": PROJECT, "fqn": doc_fqn,
        "content": [{"op": "remove", "metadata": reg_fqn}],
    })
    assert_ok(rem, "detach the register from the document's registerRecords")
    rcounts = _content_counts(rem, "document registerRecords remove")
    assert rcounts.get("removed") == 1, "exactly one register must be removed: %r" % (rem.structured,)
    poll_disk_lacks(_document_mdo(doc), "<registerRecords>%s</registerRecords>" % reg_fqn,
                    ctx="the detached register must be gone from the document .mdo")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_document_register_records_russian_token():
    # 'Документ' (= Document) + 'РегистрСведений' (= InformationRegister) type tokens resolve the
    # same document + register.
    doc, reg = "E2ERecDocRu", "E2ERecRegRu"
    doc_fqn = "Document." + doc
    reg_fqn = "InformationRegister." + reg
    _create_ok(reg_fqn, "seed the target register")
    _create_ok(doc_fqn, "seed the document")

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "Документ." + doc,
        "content": [{"op": "add",
                     "metadata": "РегистрСведений." + reg}],
    })
    assert_ok(r, "attach a register addressed by the Russian type tokens")
    assert _content_counts(r, "document registerRecords RU add").get("added") == 1, \
        "the Russian tokens must resolve the same register and add it: %r" % (r.structured,)
    poll_diff_contains("<registerRecords>%s</registerRecords>" % reg_fqn,
                       ctx="the Russian-token register must serialize to the canonical FQN")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_document_register_records_reject_non_register():
    # A Catalog is not a register - it cannot be a document's registerRecords target. The reject must
    # name the bad FQN and write nothing. The document is seeded; the reject is a kind failure so
    # nothing is added on top of the seeding.
    doc = "E2ERecDocBad"
    doc_fqn = "Document." + doc
    not_register = "Catalog.Catalog"       # a fixture catalog - not a register
    _create_ok(doc_fqn, "seed the document")
    before = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": doc_fqn,
        "content": [{"op": "add", "metadata": not_register}],
    })
    e = assert_error(r, "attach a non-register to the document's registerRecords")
    assert_error_quality(e, names=[not_register], suggests=["register"],
                         ctx="a non-register is rejected with the object named + a register hint")
    assert_tree_unchanged(before, "a rejected non-register add must change nothing")


# ══════════════════════════════════════════════════════════════════════════════
# Cross-kind negative — a content payload cannot be mixed with a generic properties change
# (the same policy the v1 CommonAttribute path enforces; no seeding needed - the fixture
#  Catalog.Catalog is a real Catalog and the mix is rejected up front)
# ══════════════════════════════════════════════════════════════════════════════

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_membership_content_mixed_with_properties_is_error():
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "content": [{"op": "add", "metadata": "Catalog.Catalog"}],
        "properties": [{"name": "comment", "value": "x"}],
    })
    e = assert_error(r, "a content payload mixed with a properties change")
    assert_error_quality(e, suggests=["cannot be combined", "separately"],
                         ctx="a content change cannot be combined with a generic properties change")
    assert_no_diff("a rejected mixed content+properties call must change nothing")


# ══════════════════════════════════════════════════════════════════════════════
# FunctionalOption.content - a nested subsystem by its whole chain (#1053)
# ══════════════════════════════════════════════════════════════════════════════

# The fixture's top-level subsystem; the tests create the nested one below it.
_FO_PARENT_SUBSYSTEM = "Subsystem"


def _fo_mdo(option):
    return "src/FunctionalOptions/%s/%s.mdo" % (option, option)


def _set_fo_content(option_fqn, members):
    return call("modify_metadata", {
        "projectName": PROJECT, "fqn": option_fqn,
        "properties": [{"name": "content", "value": members}],
    })


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_functional_option_content_takes_a_nested_subsystem_by_its_whole_chain():
    option, child = "E2E1053Option", "E2E1053Nested"
    option_fqn = "FunctionalOption." + option
    chain = "Subsystem.%s.Subsystem.%s" % (_FO_PARENT_SUBSYSTEM, child)
    _create_ok(chain, "seed the nested subsystem")
    _create_ok(option_fqn, "seed the functional option")

    # Precondition (anti-cheat): the option starts without the subsystem, so a no-op FAILS below.
    assert chain not in _details_text(option_fqn), "the fresh option must not hold the subsystem"

    r = _set_fo_content(option_fqn, [chain])
    assert_ok(r, "a nested subsystem in the functional option's content, by its whole chain")

    # DISK: the option's own .mdo stores the nested reference with its parent in it; the bare
    # 'Subsystem.<child>' would also match a top-level subsystem, so the doubled token is what proves it.
    stored = poll_disk_contains(_fo_mdo(option), "Subsystem.%s.Subsystem.%s" % (_FO_PARENT_SUBSYSTEM, child),
                                ctx="the nested subsystem reaches the option's .mdo by its chain")
    assert stored.count(child) == 1, "the option must hold the subsystem exactly once:\n%s" % stored[:1500]
    # MODEL read-back: the whole chain, not the bare name or a name without its parent.
    read_back = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [option_fqn], "full": True})
    assert_ok(read_back, "read the functional option back")
    assignable = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [option_fqn],
                                               "assignable": True})
    assert_ok(assignable)
    assert_contains(assignable.text, '| content | MANY_REFERENCE | ["' + chain + '"] |')
    assert '| content | MANY_REFERENCE | ["Subsystem.' + child + '"] |' not in assignable.text
    # The chain must sit on the 'content' row itself, not merely somewhere in the text.
    content_rows = [ln for ln in read_back.text.splitlines() if "content" in ln.lower() and chain in ln]
    assert content_rows, "the 'content' row must name the nested subsystem by its whole chain:\n%s" % \
        read_back.text[:2000]


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_functional_option_content_refuses_a_short_nested_subsystem_name_with_its_chain():
    option, child = "E2E1053ShortOpt", "E2E1053Short"
    option_fqn = "FunctionalOption." + option
    chain = "Subsystem.%s.Subsystem.%s" % (_FO_PARENT_SUBSYSTEM, child)
    _create_ok(chain, "seed the nested subsystem")
    _create_ok(option_fqn, "seed the functional option")
    before = tree_snapshot()

    r = _set_fo_content(option_fqn, ["Subsystem." + child])

    e = assert_error(r, "a bare nested-subsystem name is not guessed")
    assert_error_quality(e, names=["Subsystem." + child, "content"], suggests=[chain, "whole chain"],
                         ctx="the refusal names the full FQN of the nested subsystem")
    assert_tree_unchanged(before, "a refused short name must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_functional_option_content_refuses_a_missing_nested_chain():
    option = "E2E1053MissingOpt"
    option_fqn = "FunctionalOption." + option
    missing = "Subsystem.%s.Subsystem.E2E1053NoSuch" % _FO_PARENT_SUBSYSTEM
    _create_ok(option_fqn, "seed the functional option")
    before = tree_snapshot()

    r = _set_fo_content(option_fqn, [missing])

    e = assert_error(r, "a nested chain that names no subsystem")
    assert_error_quality(e, names=[missing, "content"], suggests=["was not found", "FQN"],
                         ctx="the refusal names the unresolved chain")
    assert_tree_unchanged(before, "a refused chain must change nothing")
