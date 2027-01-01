"""How an answer is taken apart: what counts as a difference and what does not."""

from __future__ import annotations

import json
import base64
import unittest

from scanner import compare
from scanner.answer import Reader


def result(text: str | None = None, structured: object = None, **more: object) -> dict:
    out: dict = {"content": [{"type": "text", "text": text}] if text is not None else [], **more}
    if structured is not None:
        out["structuredContent"] = structured
    return out


def codes(old: dict, new: dict, form: str = "", reader: Reader | None = None, **more: object) -> list[str]:
    """What the comparison says about two answers of one probe."""
    r = reader or Reader()
    sides = [compare.merge([{"tool": "t", "outcome": "ok", **r.read(side, form, **more)}] * 2) for side in (old, new)]  # type: ignore[arg-type]
    return [c["code"] for c in compare.answers(*sides)[0]]


TABLE = "# Objects\n\n**Total:** 2\n\n| Name | Kind |\n|---|---|\n| A | x |\n| B | y |\n"


class Hidden(unittest.TestCase):
    """Two answers that differ must never give the same facts and wording."""

    def test_a_failure_that_loses_its_flag_is_told(self) -> None:
        said = {"success": False, "error": "Project not found: X"}
        for form in ("", "unordered", "page"):
            for name, structured in (("with a payload that says so", said), ("text alone", None)):
                with self.subTest(name, form=form):
                    old = result("Project not found: X", structured=structured, isError=True)
                    self.assertEqual(codes(old, result("Project not found: X", structured=structured), form), ["part-missing"])
                    self.assertEqual(codes(old, old, form), [])

    def test_a_json_value_keeps_its_type(self) -> None:
        for old, new in ((True, "true"), (2, "2"), (None, "null")):
            with self.subTest(old=old):
                self.assertNotEqual(codes(result(structured={"open": old}), result(structured={"open": new})), [])

    def test_the_fields_of_an_unordered_record_stay_together(self) -> None:
        old = {"problems": [{"checkId": "a", "line": 3}, {"checkId": "b", "line": 8}]}
        swapped = {"problems": [{"checkId": "a", "line": 8}, {"checkId": "b", "line": 3}]}
        reordered = {"problems": [{"checkId": "b", "line": 8}, {"checkId": "a", "line": 3}]}
        self.assertNotEqual(codes(result(structured=old), result(structured=swapped), "unordered"), [])
        self.assertEqual(codes(result(structured=old), result(structured=reordered), "unordered"), [], "records in another order")

    def test_a_record_of_an_unordered_answer_takes_a_new_field_and_any_order_of_what_it_holds(self) -> None:
        old = {"problems": [{"checkId": "a", "line": 3}, {"checkId": "b", "line": 8}]}
        wider = {"problems": [{"checkId": "a", "line": 3, "newField": 1}, {"checkId": "b", "line": 8}]}
        self.assertEqual(codes(result(structured=old), result(structured=wider), "unordered"), [], "a new field")
        nested = {"rows": [{"children": [{"id": "a"}, {"id": "b"}]}]}
        turned = {"rows": [{"children": [{"id": "b"}, {"id": "a"}]}]}
        self.assertEqual(codes(result(structured=nested), result(structured=turned), "unordered"), [], "nested records in another order")

    def test_a_record_of_an_unordered_answer_is_compared_whole(self) -> None:
        rows = lambda lines: {"problems": [{"fqn": f, "checkId": c, "line": n} for f, c, n in lines]}  # noqa: E731
        moved = (rows([("A", "a", 3), ("A", "b", 8), ("B", "a", 8), ("B", "b", 3)]), rows([("A", "a", 8), ("A", "b", 3), ("B", "a", 3), ("B", "b", 8)]))
        said = lambda one, two: {"problems": [{"checkId": "a", "message": f"Error {one}"}, {"checkId": "b", "message": f"Error {two}"}]}  # noqa: E731
        family = lambda first, second: {"rows": [{"id": "p", "children": first}, {"id": "q", "children": second}]}  # noqa: E731
        for name, old, new in (
            ("three fields that pair alike", *moved),
            ("a message moved to another record", said(3, 8), said(8, 3)),
            ("a nested record moved to another parent", family([{"id": "a"}], [{"id": "b"}]), family([{"id": "b"}], [{"id": "a"}])),
        ):
            with self.subTest(name):
                self.assertNotEqual(codes(result(structured=old), result(structured=new), "unordered"), [])
        reworded = {"problems": [{"checkId": "a", "message": "Failed with Error 3"}, {"checkId": "b", "message": "Error 8"}]}
        self.assertEqual(codes(result(structured=said(3, 8)), result(structured=reworded), "unordered"), [], "a sentence reworded")
        grown = family([{"id": "a", "since": 2}], [{"id": "b"}])
        self.assertEqual(codes(result(structured=family([{"id": "a"}], [{"id": "b"}])), result(structured=grown), "unordered"), [], "a nested record gained a field")

    def test_a_text_copy_in_another_order_of_an_unordered_answer_is_a_copy(self) -> None:
        records = {"rows": [{"id": "a"}, {"id": "b"}]}
        copy = result(json.dumps(records), structured=records)
        self.assertEqual(codes(copy, result(json.dumps({"rows": [{"id": "b"}, {"id": "a"}]}), structured=records), "unordered"), [])

    def test_a_text_copy_keeps_the_borders_of_its_records(self) -> None:
        structured = {"rows": [{"a": 1}, {"b": 2, "c": 3}]}
        copy = result(json.dumps(structured), structured=structured)
        self.assertNotEqual(codes(copy, result(json.dumps({"rows": [{"a": 1, "b": 2}, {"c": 3}]}), structured=structured)), [])

    def test_a_text_copy_in_another_order_of_an_unordered_answer_is_a_copy_with_its_sentences_too(self) -> None:
        said = {"problems": [{"checkId": "a", "message": "Error 3"}, {"checkId": "b", "message": "Error 8"}]}
        turned = {"problems": [{"checkId": "b", "message": "Error 8"}, {"checkId": "a", "message": "Error 3"}]}
        self.assertEqual(codes(result(json.dumps(said), structured=said), result(json.dumps(turned), structured=said), "unordered"), [])

    def test_a_record_that_only_gained_fields_is_no_change(self) -> None:
        for name, old, new in (
            ("a field another record already has", {"rows": [{"id": "a"}, {"id": "b", "x": 2}]}, {"rows": [{"id": "a", "x": 1}, {"id": "b", "x": 2}]}),
            ("two records alike, each wider in its own way",
             {"rows": [{"id": "a"}, {"id": "a", "children": [{"id": "b"}]}]},
             {"rows": [{"id": "a", "other": [{"id": "c"}]}, {"id": "a", "children": [{"id": "b"}], "newField": 1}]}),
            ("a first field of an empty object", {"rows": [{"id": "a", "nested": {}}]}, {"rows": [{"id": "a", "nested": {"new": 1}}]}),
        ):
            with self.subTest(name):
                self.assertEqual(codes(result(structured=old), result(structured=new), "unordered"), [])

    def test_a_value_more_in_a_field_a_record_had_is_a_change(self) -> None:
        for name, old, new in (
            ("a number more in a sentence", {"problems": [{"checkId": "a", "message": "Error 3"}]}, {"problems": [{"checkId": "a", "message": "Error 3 and 8"}]}),
            ("a line more of code", {"rows": [{"id": "a", "text": "```\nalpha\n```"}]}, {"rows": [{"id": "a", "text": "```\nalpha\nbeta\n```"}]}),
        ):
            with self.subTest(name):
                self.assertNotEqual(codes(result(structured=old), result(structured=new), "unordered"), [])
        siblings = lambda first: {"rows": [{"children": [first, {"id": "b", "x": 2}]}]}  # noqa: E731
        self.assertEqual(codes(result(structured=siblings({"id": "a"})), result(structured=siblings({"id": "a", "x": 1})), "unordered"), [],
                         "a nested record gained a field its sibling has")

    def test_a_text_copy_keeps_keys_that_read_alike(self) -> None:
        one, two = "0f6f8c3e-1111-4a2b-9c3d-000000000001", "0f6f8c3e-2222-4a2b-9c3d-000000000002"
        structured = {one: 1, two: 2}
        copy = result(json.dumps(structured), structured=structured)
        self.assertNotEqual(codes(copy, result(json.dumps({two: 2}), structured=structured)), [], "a key lost from the copy")
        self.assertEqual(codes(copy, result(json.dumps({two: 2, one: 1}), structured=structured)), [], "the same keys in another order")

    def test_a_text_copy_keeps_which_of_two_keys_that_read_alike_holds_a_value(self) -> None:
        one, two, three = (f"0f6f8c3e-{n}-4a2b-9c3d-000000000001" for n in ("1111", "2222", "3333"))
        both = lambda structured, text: result(json.dumps(text), structured=structured)  # noqa: E731
        for form in ("", "unordered", "page"):
            for name, shape in (("at the top", lambda ids: ids), ("in a row", lambda ids: {"rows": [ids, {"id": "b"}]})):
                was, swapped, other = shape({one: 1, two: 2}), shape({one: 2, two: 1}), shape({three: 1, one: 2})
                with self.subTest(name, form=form):
                    self.assertNotEqual(codes(both(was, was), both(was, swapped), form), [], "swapped in the copy alone")
                    self.assertNotEqual(codes(both(was, was), both(was, other), form), [], "other ids in the copy alone")
                    self.assertEqual(codes(both(was, was), both(other, other), form), [], "the ids of another run")
                    self.assertEqual(codes(both(was, swapped), both(was, swapped), form), [], "a text that never was a copy")
        rows = {"rows": [{one: 1, two: 2}, {"id": "b"}]}
        self.assertEqual(codes(both(rows, rows), both(rows, {"rows": rows["rows"][::-1]}), "unordered"), [], "the rows in another order")

    def test_an_object_is_no_array_in_a_text_copy_either(self) -> None:
        for old, new in (({}, []), ({"a": 1}, [["a", 1]]), ({"a": 1}, ["a", 1])):
            for form in ("", "unordered", "page"):
                with self.subTest(old=old, new=new, form=form):
                    was = result(json.dumps({"lifecycle": old}), structured={"lifecycle": old})
                    self.assertNotEqual(codes(was, result(json.dumps({"lifecycle": new}), structured={"lifecycle": old}), form), [], "in the copy alone")
                    self.assertNotEqual(codes(was, result(json.dumps({"lifecycle": new}), structured={"lifecycle": new}), form), [], "in both")

    def test_the_first_value_of_a_text_is_no_new_field(self) -> None:
        for key, old, new in (("message", "Error", "Error 8"), ("text", "Alpha\n```bsl\n```", "Alpha\n```bsl\nA = 1;\n```")):
            for name, shape in (("a record", lambda row: {"problems": [row]}), ("a nested record", lambda row: {"problems": [{"checkId": "b", "at": {"rows": [row]}}]})):
                for form in ("", "unordered"):
                    with self.subTest(name, key=key, form=form):
                        was, now = ({"checkId": "a", key: text} for text in (old, new))
                        self.assertEqual(codes(result(structured=shape(was)), result(structured=shape(now)), form), ["value-changed"])
                        self.assertEqual(codes(result(structured=shape({"checkId": "a"})), result(structured=shape(now)), form), [], "a new key")

    def test_a_text_inside_json_is_compared_whole(self) -> None:
        for name, old, new in (
            ("another word", {"text": "A = B;\nC = D;"}, {"text": "A = B;\nC = E;"}),
            ("a word more", {"text": "Alpha\nbeta"}, {"text": "Alpha\nbeta gamma"}),
            ("a first number", {"text": "Alpha\nbeta"}, {"text": "Alpha\nbeta 8"}),
            ("a first number in a sentence", {"message": "Error"}, {"message": "Error 8"}),
            ("two numbers of a sentence swapped", {"message": "Error 7 in line 2"}, {"message": "Error 2 in line 7"}),
            ("two lines of code swapped", {"text": "```\nA\nB\n```"}, {"text": "```\nB\nA\n```"}),
        ):
            for form in ("", "unordered", "page"):
                with self.subTest(name, form=form):
                    self.assertNotEqual(codes(result(structured={"id": 1, **old}), result(structured={"id": 1, **new}), form), [])
        reworded = [result(structured={"id": 1, "message": text}) for text in ("Error 7 in line 2", "Error 7 at line 2")]
        self.assertEqual(codes(*reworded), [], "a sentence reworded")

    def test_the_first_value_of_a_markdown_sentence_or_block_is_no_new_field(self) -> None:
        page = "# Module\n\n**File:** a\n\n{}\n\n| Name |\n|---|\n| A |\n"
        for name, old, new, code in (
            ("a first number", "Error found.", "Error found in 8.", "value-changed"),
            ("a number more", "Error found in 8.", "Error found in 8 of 9.", "value-changed"),
            ("two numbers swapped", "Error 7 in line 2.", "Error 2 in line 7.", "order-changed"),
            ("a first line of code", "```bsl\n```", "```bsl\nA = 1;\n```", "value-changed"),
            ("a line of code more", "```bsl\nA = 1;\n```", "```bsl\nA = 1;\nB = 2;\n```", "value-changed"),
            ("two lines of code swapped", "```bsl\nA = 1;\nB = 2;\n```", "```bsl\nB = 2;\nA = 1;\n```", "order-changed"),
            ("a line in another block", "```\nA\nB\n```\n```\nC\n```", "```\nA\n```\n```\nB\nC\n```", "value-changed"),
            ("a sentence where there was none", "", "Skipped 4 objects.", "value-changed"),
            ("a block of code where there was none", "", "```\nA\n```", "value-changed"),
        ):
            for form in ("", "unordered", "page"):
                with self.subTest(name, form=form):
                    self.assertEqual(codes(result(page.format(old)), result(page.format(new)), form), [code])
                    self.assertEqual(codes(result(page.format(old).partition("\n")[2]), result(page.format(new).partition("\n")[2]), form), [code], "above the first heading")

    def test_what_has_no_name_in_an_old_section_is_another_value_of_it(self) -> None:
        old = "# Summary\n\nFound 3 files.\n"
        for name, more in (
            ("an item without a label", "- New data"),
            ("a numbered item", "5. New data"),
            ("a row without columns", "| New | data |"),
            ("a sentence", "New data 5."),
            ("a block of code", "```\nNew data\n```"),
            ("an item without a label under one with a label", "- **File:** a\n    - New data"),
        ):
            for form in ("", "unordered", "page"):
                with self.subTest(name, form=form):
                    self.assertEqual(codes(result(old), result(f"{old}\n{more}\n"), form), ["value-changed"])
        for name, more, fields in (("an item with a label", "- **File:** a", 1), ("a heading and an item", "## Notes\n\n- New data", 1), ("a table", "| Name | Kind |\n|---|---|\n| A | x |", 5)):
            for form in ("", "unordered", "page"):
                with self.subTest(name, form=form):
                    sides = [compare.merge([{"tool": "t", "outcome": "ok", **Reader().read(result(text), form)}] * 2) for text in (old, f"{old}\n{more}\n")]
                    changes, count = compare.answers(*sides)
                    self.assertEqual((changes, count["fields_added"]), ([], fields))

    def test_a_new_heading_is_a_new_field_with_all_that_stands_under_it(self) -> None:
        for name, under in (("a sentence", "Uses `A.B` in 4 places."), ("code", "```bsl\nA = 1;\n```"), ("both", "See 5.\n\n```bsl\nA = 1;\n```")):
            for form in ("", "unordered", "page"):
                with self.subTest(name, form=form):
                    sides = [compare.merge([{"tool": "t", "outcome": "ok", **Reader().read(result(text), form)}] * 2) for text in (TABLE, f"{TABLE}\n## Notes\n\n{under}\n")]
                    changes, more = compare.answers(*sides)
                    self.assertEqual((changes, more["fields_added"]), ([], 1))
        self.assertEqual(codes(result(TABLE), result(TABLE.replace("# Objects", "# Items"))), ["part-missing"], "another title is an old one less")
        numbered = "# Item 1\n\nReady.\n"
        self.assertEqual(codes(result(numbered), result(numbered.replace("1", "2"))), ["value-changed"], "a number in a title")
        self.assertEqual(codes(result(numbered), result(numbered + "\n# Item 2\n\nReady.\n")), ["value-changed"], "one more of the same")

    def test_an_apostrophe_is_no_quote(self) -> None:
        for old, new in (("Can't find 'Foo'.", "Can't find 'Bar'."), ("Doesn't exist: 'A', isn't 'B'.", "Doesn't exist: 'C', isn't 'B'."), ("Can't read 5 of 'Foo'.", "Can't read 6 of 'Foo'."),
                         ("The modules' owner is 'Foo'.", "The modules' owner is 'Bar'."), ("Found 'Foo's' in 'A'.", "Found 'Bar's' in 'A'."), ("Found 'the owner's name'.", "Found 'the owner's age'.")):
            with self.subTest(old=old):
                self.assertEqual(codes(result(f"# T\n\n{old}\n"), result(f"# T\n\n{new}\n")), ["value-changed"])
                self.assertEqual(codes(result(structured={"error": old}), result(structured={"error": new})), ["value-changed"])
        self.assertEqual(codes(result("# T\n\nCan't find 'Foo'.\n"), result("# T\n\nCannot find 'Foo'.\n")), [], "other words around the same value")

    def test_the_level_of_a_heading_counts(self) -> None:
        text = "# R\n\n## A\n\n`a`\n\n{} B\n\n`b`\n"
        for form in ("", "prose", "unordered"):
            with self.subTest(form=form):
                self.assertEqual(codes(result(text.format("##")), result(text.format("###")), form), ["value-changed"])
        self.assertEqual(codes(result(text.format("##")), result(text.format("##") + "\n### C\n\n`c`\n")), [], "a new one of another level")

    def test_a_cell_in_a_column_the_base_does_not_always_have_is_a_value(self) -> None:
        def table(header: list[str], *rows: list[str]) -> dict:
            lines = ["| " + " | ".join(header) + " |", "|" + "---|" * len(header)] + ["| " + " | ".join(row) + " |" for row in rows]
            return result("# T\n\n" + "\n".join(lines) + "\n")
        old = compare.merge([{"tool": "t", "outcome": "ok", **Reader().read(side)} for side in (table(["a", "b"], ["1", "2"]), table(["a"], ["1"]))])
        for rows in ([["1", "3"]], [["1", "2"], ["4", "7"]]):
            with self.subTest(rows=rows):
                new = compare.merge([{"tool": "t", "outcome": "ok", **Reader().read(table(["a", "b"], *rows))}] * 2)
                self.assertIn("value-changed", [c["code"] for c in compare.answers(old, new)[0]])
                self.assertNotIn("order-changed", [c["code"] for c in compare.answers(old, new)[0]])

    def test_the_address_and_the_type_of_a_text_resource_count(self) -> None:
        def resource(uri: str = "embedded://a.md", mime: str = "text/markdown") -> dict:
            return {"content": [{"type": "resource", "resource": {"uri": uri, "mimeType": mime, "text": "# T\n\nx `1`\n"}}]}
        self.assertEqual(codes(resource(), resource()), [])
        self.assertEqual(codes(resource(), resource(mime="text/plain")), ["value-changed"])
        self.assertEqual(codes(resource(), resource(uri="embedded://b.yaml")), ["value-changed"])
        self.assertNotEqual(codes(resource(), result("# T\n\nx `1`\n")), [], "a resource that became a text part")

    def test_the_language_of_a_code_block_counts(self) -> None:
        block = "# T\n\n```{}\nx = 1\n```\n"
        self.assertEqual(codes(result(block.format("bsl")), result(block.format("text"))), ["value-changed"])
        self.assertEqual(codes(result(block.format("bsl")), result(block.format("bsl").replace("```", "~~~"))), [], "another fence")

    def test_a_list_keeps_the_number_it_starts_at(self) -> None:
        for marker in (".", ")"):
            with self.subTest(marker=marker):
                one = f"# T\n\n1{marker} Alpha\n2{marker} Beta\n"
                self.assertNotEqual(codes(result(one), result(one.replace(f"1{marker}", f"5{marker}").replace(f"2{marker}", f"6{marker}"))), [])

    def test_the_path_and_the_type_of_a_json_value_are_unambiguous(self) -> None:
        for name, old, new in (
            ("a string that looks typed", {"open": True}, {"open": "\0true"}),
            ("an empty object and a string", {"lifecycle": {}}, {"lifecycle": "{}"}),
            ("a nested key and a dotted key", {"lifecycle": {"phase": "ready"}}, {"lifecycle.phase": "ready"}),
            ("an array and a bracketed key", {"rows": []}, {"rows[]": 0}),
        ):
            with self.subTest(name):
                self.assertNotEqual(codes(result(structured=old), result(structured=new)), [])

    def test_the_text_copy_counts_when_its_type_differs(self) -> None:
        same = result('{"open": true}', structured={"open": True})
        self.assertNotEqual(codes(same, result('{"open": 1}', structured={"open": True})), [])
        self.assertEqual(codes(same, same), [])

    def test_a_text_copy_is_compared_as_it_was_sent(self) -> None:
        said = lambda occurrence, n=1, message="Error 3": {"events": [{"occurrenceId": occurrence, "n": n, "message": message}]}  # noqa: E731
        made_up = "0f9b7a52-1111-4222-8333-0123456789ab"
        old, varies = result(json.dumps(said("a")), structured=said("a")), {"varies": frozenset({"occurrenceId"})}
        for name, copied, structured in (
            ("a value that varies", said("b"), said("a")),
            ("the type of a value that varies", said("1"), said(1)),
            ("a made-up id", said(made_up), said(made_up.replace("0f9b", "1f9b"))),
            ("a type", said("a", True), said("a", 1)),
            ("a word of a message", said("a", message="Failure 3"), said("a")),
        ):
            for form in ("", "unordered", "page"):
                with self.subTest(name, form=form):
                    self.assertEqual(codes(old, result(json.dumps(copied), structured=structured), form, **varies), ["value-changed"])
        for form in ("", "unordered", "page"):
            for occurrence in ("b", 2, made_up):
                with self.subTest("the same in both", form=form, occurrence=occurrence):
                    self.assertEqual(codes(old, result(json.dumps(said(occurrence)), structured=said(occurrence)), form, **varies), [])

    def test_a_number_is_read_whole(self) -> None:
        for old, new in (("1e-5", "1e+5"), (".5", "5"), ("+5", "5")):
            with self.subTest(old=old):
                self.assertNotEqual(codes(result(structured={"error": f"Value {old} is invalid"}), result(structured={"error": f"Value {new} is invalid"})), [])

    def test_a_column_counts_without_rows_and_cells_keep_their_borders(self) -> None:
        self.assertNotEqual(codes(result("# T\n\n| Name | Kind |\n|---|---|\n"), result("# T\n\n| Name |\n|---|\n")), [])
        a, b, c = "x", "x \\| x", "x \\| x \\| x"
        rows = lambda pairs: "# T\n\n| P | Q |\n|---|---|\n" + "".join(f"| {p} | {q} |\n" for p, q in pairs)
        self.assertNotEqual(codes(result(rows([(a, b), (b, c), (c, a)])), result(rows([(a, c), (b, a), (c, b)])), "unordered"), [])

    def test_the_nesting_of_a_bullet_counts(self) -> None:
        old = "# Form\n\n- Group (type: FormGroup, id: 1)\n  - Field (type: FormField, id: 2)\n"
        self.assertNotEqual(codes(result(old), result(old.replace("  - Field", "- Field"))), [])
        labelled = "# Form\n\n1) **Name:** Group\n   1) **Name:** Field\n"
        self.assertNotEqual(codes(result(labelled), result(labelled.replace("   1)", "1)"))), [], "a labelled item with 1)")
        self.assertEqual(codes(result(old), result(old)), [])

    def test_the_sign_of_a_number_counts(self) -> None:
        old = "# Check\n\nIndex -5 is outside the range.\n"
        self.assertNotEqual(codes(result(old), result(old.replace("-5", "5"))), [])
        self.assertNotEqual(codes(result(structured={"error": "Index -5 is outside"}), result(structured={"error": "Index 5 is outside"})), [])


class Values(unittest.TestCase):
    def test_the_same_answer_is_no_change(self) -> None:
        self.assertEqual(codes(result(TABLE), result(TABLE)), [])

    def test_a_cell_a_row_a_column_and_an_order(self) -> None:
        self.assertEqual(codes(result(TABLE), result(TABLE.replace("| x |", "| z |"))), ["value-changed"])
        self.assertEqual(codes(result(TABLE), result(TABLE.replace("| B | y |\n", ""))), ["value-changed"])
        self.assertEqual(codes(result(TABLE), result(TABLE.replace("| B | y |\n", "| B | y |\n| B | y |\n"))), ["value-changed"], "a repeated row")
        self.assertEqual(codes(result(TABLE), result("# Objects\n\n**Total:** 2\n\n| Name |\n|---|\n| A |\n| B |\n")), ["part-missing"])
        self.assertEqual(codes(result(TABLE), result(TABLE.replace("| A | x |\n| B | y |", "| B | y |\n| A | x |"))), ["order-changed"])
        self.assertEqual(codes(result(TABLE), result(TABLE.replace("| A | x |\n| B | y |", "| A | y |\n| B | x |"))), ["order-changed"], "values swapped between rows")

    def test_a_new_column_or_field_is_for_information(self) -> None:
        wider = TABLE.replace("| Name | Kind |\n|---|---|\n| A | x |\n| B | y |", "| Name | Kind | Id |\n|---|---|---|\n| A | x | 1 |\n| B | y | 2 |")
        self.assertEqual(codes(result(TABLE), result(wider)), [])
        self.assertEqual(codes(result(structured={"a": 1}), result(structured={"a": 1, "b": 2})), [])

    def test_json_by_its_keys(self) -> None:
        old = {"rows": [{"name": "A", "n": 1}], "ok": True}
        self.assertEqual(codes(result(structured=old), result(structured={"ok": True, "rows": [{"n": 1, "name": "A"}]})), [], "the order of keys")
        self.assertEqual(codes(result(structured=old), result(structured={"rows": [{"name": "A", "n": 2}], "ok": True})), ["value-changed"])
        self.assertEqual(codes(result(structured=old), result(structured={"rows": [{"name": "A"}], "ok": True})), ["part-missing"])
        self.assertEqual(codes(result(structured={"rows": []}), result(structured={"rows": [{"name": "A"}]})), ["value-changed"], "an empty list that got a row")
        self.assertEqual(codes(result(structured={"ok": True}), result(structured={"ok": 1})), ["value-changed"], "true is not 1")
        rows = lambda *names: result(structured={"rows": [{"name": name} for name in names]})  # noqa: E731
        self.assertEqual(codes(rows("A", "B"), rows("B", "A")), ["order-changed"])
        self.assertEqual(codes(rows("A", "B"), rows("B", "A"), "unordered"), [])
        self.assertEqual(codes(rows("A", "B"), rows("A"), "unordered"), ["value-changed"], "a row less")
        self.assertEqual(codes(rows("A"), rows("A", "A"), "unordered"), ["value-changed"], "a repeated row")

    def test_a_new_field_of_json_is_counted_once_at_any_depth(self) -> None:
        old = {"rows": [{"id": "a", "nested": {}}, {"id": "b", "nested": {}}]}
        new = {"rows": [{"id": "a", "nested": {"x": 1}}, {"id": "b", "nested": {"x": 2}}], "since": 1}
        for form in ("", "unordered", "page"):
            sides = [compare.merge([{"tool": "t", "outcome": "ok", **Reader().read(result(structured=side), form)}] * 2) for side in (old, new)]
            changes, more = compare.answers(*sides)
            self.assertEqual((changes, more["fields_added"]), ([], 2), form)

    def test_code_and_front_matter(self) -> None:
        old = "---\nfqn: CommonModule.A\nstartLine: 1\n---\n```bsl\nA = 1;\nB = 2;\n```\n"
        self.assertEqual(codes(result(old), result(old.replace("B = 2;", "B = 3;"))), ["value-changed"])
        self.assertEqual(codes(result(old), result(old.replace("startLine: 1\n", ""))), ["part-missing"])
        self.assertEqual(codes(result(old), result(old.replace("A = 1;\nB = 2;", "B = 2;\nA = 1;"))), ["order-changed"])

    def test_a_picture_by_its_bytes(self) -> None:
        picture = lambda body: {"content": [{"type": "image", "mimeType": "image/png", "data": base64.b64encode(body).decode()}]}  # noqa: E731
        self.assertEqual(codes(picture(b"one"), picture(b"one")), [])
        self.assertEqual(codes(picture(b"one"), picture(b"two")), ["value-changed"])


class Texts(unittest.TestCase):
    def test_a_reworded_sentence_is_for_information_but_its_values_are_not(self) -> None:
        old = "Searched `CommonModule.A` in 3 modules.\n" + TABLE
        self.assertEqual(codes(result(old), result(old.replace("Searched", "Looked through"))), [])
        self.assertEqual(codes(result(old), result(old.replace("3 modules", "2 modules"))), ["value-changed"])
        self.assertEqual(codes(result(old), result(old.replace("CommonModule.A", "CommonModule.B"))), ["value-changed"])

    def test_a_java_exception_in_a_message_is_a_value(self) -> None:
        refused = lambda text: result(structured={"success": False, "error": text}, isError=True)  # noqa: E731
        self.assertEqual(codes(refused("No such project: X"), refused("There is no project X")), [])
        self.assertEqual(codes(refused("No such project: X"), refused("NullPointerException")), ["value-changed"])

    def test_a_line_break_inside_a_paragraph_is_told_not_hidden(self) -> None:
        # Lines are compared one by one: telling which lines render as one paragraph takes a Markdown parser, and a
        # reader that guesses hides real changes. A reflowed paragraph is therefore told as a change.
        old = "# Event: QERR\n\n**Meaning:** a query ended with an error.\n**Kept:** 3 days\n"
        self.assertNotEqual(codes(result(old), result(old.replace("**Meaning:** a", "**Meaning:**\na"))), [])
        self.assertNotEqual(codes(result(old), result(old.replace("ended with an", "ended with\nan"))), [])
        self.assertEqual(codes(result(old), result(old.replace("3 days", "5 days"))), ["value-changed"], "the value still counts")
        self.assertEqual(codes(result("- `A`\n- `B`\n"), result("- `A`\n- `C`\n")), ["value-changed"], "a bullet starts its own line")

    def test_a_hard_line_break_is_kept(self) -> None:
        for end in ("  ", "\\"):
            with self.subTest(end=end):
                old = f"Found `A`{end}\nand `B`\n"
                self.assertEqual(codes(result(old), result(f"Found `A`{end}\nand `C`\n")), ["value-changed"])
                self.assertNotEqual(Reader().read(result(old))["facts"], Reader().read(result("Found `A` and `B`\n"))["facts"])

    def test_lines_of_indented_code_are_never_joined(self) -> None:
        old = "# Source\n\n    // comment\n    Return 1;\n"
        self.assertEqual(codes(result(old), result("# Source\n\n    // comment Return 1;\n")), ["value-changed"])
        self.assertEqual(codes(result(old), result(old)), [])

    def test_a_line_that_may_start_a_block_keeps_its_line_break(self) -> None:
        for name, old, new in (
            ("code indented by a space and a tab", "# Source\n\n \t// comment\n \tReturn 1;\n", "# Source\n\n \t// comment Return 1;\n"),
            ("a table without outer pipes", "# Objects\n\nName | Kind\n--- | ---\nA | x\nB | y\n", "# Objects\n\nName | Kind\n--- | ---\nA | x\n"),
            ("a list with parenthesized numbers", "# Items\n\n1) Alpha\n2) Beta\n", "# Items\n\n1) Alpha 2) Beta\n"),
            ("link reference definitions", "# S\n\n[one]: /1\n[two]: /2\n", "# S\n\n[one]: /1 [two]: /2\n"),
            ("an HTML block", "# S\n\n<pre>\n// comment\nReturn 1;\n</pre>\n", "# S\n\n<pre>\n// comment Return 1;\n</pre>\n"),
            ("a Setext heading with a pipe", "# S\n\nCount 2 | Ready\n---\n", "# S\n\nCount 3 | Ready\n---\n"),
        ):
            with self.subTest(name):
                self.assertNotEqual(codes(result(old), result(new)), [])

    def test_a_blank_line_between_blocks_is_no_change(self) -> None:
        for name, old, new in (
            ("two sentences", "# Summary\nFound 1.\nDone.\n", "# Summary\nFound 1.\n\nDone.\n"),
            ("an indented heading", "# Summary\nReady.\n  ## Items\n**Count:** 2\n", "# Summary\nReady.\n\n  ## Items\n\n**Count:** 2\n"),
        ):
            with self.subTest(name):
                self.assertEqual(codes(result(old), result(new)), [])

    def test_a_blank_line_after_a_table_is_no_change(self) -> None:
        table = "| Name |\n|---|\n| A |\n"
        self.assertEqual(codes(result(table + "- `B`\n"), result(table + "\n- `B`\n")), [])
        self.assertEqual(codes(result(table + "Done.\n"), result(table + "\nDone.\n")), [])

    def test_an_answer_of_one_sentence_is_compared_whole(self) -> None:
        self.assertEqual(codes(result("No breakpoints."), result("Nothing found.")), ["value-changed"])

    def test_documentation_is_compared_by_its_headings_and_names(self) -> None:
        guide = "# tool\n\nLong text about `x`.\n\n| Parameter | Description |\n|---|---|\n| fqn | the object |\n"
        self.assertEqual(codes(result(guide), result(guide.replace("Long text about `x`", "Another `y`").replace("the object", "one object")), "prose"), [])
        self.assertEqual(codes(result(guide), result(guide.replace("| fqn |", "| name |")), "prose"), ["value-changed"])
        self.assertEqual(codes(result("Took 17 ms in X"), result("Took 18 ms in X"), "prose"), [], "a text of one sentence and no heading")

    def test_a_table_may_leave_out_its_outer_pipes(self) -> None:
        table = "# T\n\nName | Kind\n--- | ---\nA | {}\nB | {}\n"
        for form in ("", "unordered"):
            with self.subTest(form=form):
                self.assertEqual(codes(result(table.format("x", "y")), result(table.format("y", "x")), form), ["order-changed"] if form == "" else ["value-changed"])
                self.assertIn("part-missing", codes(result(table.format("x", "y")), result("# T\n\nName\n---\nA\nB\n"), form))
                self.assertEqual(codes(result(table.format("x", "y")), result(table.format("x", "y")), form), [])
                self.assertEqual(codes(result("# T\n\nN | K |\n--- | --- |\nA | 1 |\n"), result("# T\n\n| N | K |\n| --- | --- |\n| A | 1 |\n"), form), [], "a pipe at one end only")
                mixed = "# T\n\n| Name | Kind |\n|---|---|\nA | {}\nB | y\n"
                self.assertEqual(codes(result(mixed.format("x")), result(mixed.format("z")), form), ["value-changed"], "rows without pipes under titles with them")
        for name, old, new in (("a sentence over a rule", "# T\n\nUse a | b here\n---\n", "# T\n\nUse a | b there\n---\n"),
                               ("a heading over a rule", "# T\n\n## Mode a|b\n---\n", "# T\n\n## Mode a|b\n\n---\n"),
                               ("a list item over a rule", "# T\n\n- **Type:** a | b\n\n---\n", "# T\n\n- **Type:** a | b\n---\n"),
                               ("two lines with as many cells and no delimiter row", "# T\n\nA | b\nC | d\n", "# T\n\nA | b\nC | e\n"),
                               ("a list item over a delimiter row", "# T\n\n- a | b\n--- | ---\n", "# T\n\n- a | b\n\n--- | ---\n"),
                               ("a quote over a delimiter row", "# T\n\n> a | b\n--- | ---\n", "# T\n\n> a | b\n\n--- | ---\n"),
                               ("a line with a pipe under a row with pipes and no delimiter row", "# T\n\n| A | x |\nUse a | b here\n", "# T\n\n| A | x |\n\nUse a | b here\n"),
                               ("a heading after the table", "# T\n\nN | K\n--- | ---\nA | 1\n## x | y\n", "# T\n\nN | K\n--- | ---\nA | 1\n\n## x | y\n")):
            with self.subTest(name):
                self.assertEqual(codes(result(old), result(new)), [], "no table")

    def test_a_row_may_leave_out_its_last_pipe_only(self) -> None:
        table = "# T\n\n| Parameter | Description |\n|---|---|\n| {} | text\n"
        for form in ("", "unordered", "prose"):
            with self.subTest(form=form):
                self.assertEqual(codes(result(table.format("oldName")), result(table.format("newName")), form), ["value-changed"])
                self.assertEqual(codes(result(table.format("A")), result(table.format("A").replace("text\n", "text |\n")), form), [])
                self.assertEqual(codes(result(table.format("A").replace("text\n", "b \\|\n")), result(table.format("A").replace("text\n", "b \\| |\n")), form), [], "a cell that ends with an escaped pipe")
                self.assertEqual(codes(result(table.format("A")), result(table.format("A").replace("Description |", "Description")), form), [], "titles without their last pipe")

    def test_a_colon_of_a_labelled_value_counts(self) -> None:
        for old, new in (("**Drive:** C:", "**Drive:** C"), ("**Delimiter:** :", "**Delimiter:**"), ("**Drive:** :C", "**Drive:** C"), ("**Drive** :: C", "**Drive** : C")):
            with self.subTest(old=old):
                self.assertEqual(codes(result(f"# T\n\n{old}\n"), result(f"# T\n\n{new}\n")), ["value-changed"])
        for old in ("**Drive**: C", "**Drive** : C", "**Drive:**C"):
            with self.subTest(old=old):
                self.assertEqual(codes(result(f"# T\n\n{old}\n"), result("# T\n\n**Drive:** C\n")), [], "the colon of the label")
        self.assertEqual(codes(result("# T\n\n**At 12:30** : C\n"), result("# T\n\n**At 12:30**: C\n")), [], "a colon inside the name is not the colon of the label")

    def test_a_heading_indented_by_up_to_three_spaces_is_a_heading(self) -> None:
        text = "# Summary\n\n  ## Objects\n\nFound 2.\n"
        for form in ("", "unordered", "prose"):
            with self.subTest(form=form):
                self.assertEqual(codes(result(text), result(text.replace("Objects", "Items")), form), ["part-missing"])
                self.assertEqual(codes(result(text), result(text.replace("## Objects", "### Objects")), form), ["value-changed"])
        for line in ("  #tag of one", "    # code of one"):
            with self.subTest(line):
                self.assertEqual(codes(result(f"# T\n\n{line}\n"), result(f"# T\n\n{line.replace('one', 'two')}\n")), [], "no heading")

    def test_a_row_of_dashes_below_the_delimiter_is_a_row(self) -> None:
        for table in ("# T\n\n| N | K |\n|---|---|\n| A | x |\n| --- | --- |\n| B | y |\n", "# T\n\nN | K\n--- | ---\nA | x\n--- | ---\nB | y\n"):
            with self.subTest(table=table):
                self.assertNotEqual(codes(result(table), result(table.replace("x |\n| --- | --- |\n", "x |\n").replace("x\n--- | ---\n", "x\n"))), [])
        table = "# T\n\n| N | K |\n{}\n| A | x |\n"
        self.assertEqual(codes(result(table.format("|---|---|")), result(table.format("| :--- | ---: |"))), [], "the delimiter row is no row")

    def test_the_spaces_that_end_a_line_of_code_count(self) -> None:
        block = "# T\n\n```bsl\ns = \"Alpha{}\n|Beta\";\n```\n"
        self.assertEqual(codes(result(block.format("  ")), result(block.format(""))), ["value-changed"])


class Noise(unittest.TestCase):
    """Only what one build is known to answer in two ways is let through, and nothing next to it."""

    def test_the_place_the_scan_ran_in(self) -> None:
        reader = lambda n: Reader([(f"/tmp/release-scan-{n}", "<box>")])  # noqa: E731
        one, two = (compare.merge([{"tool": "t", "outcome": "ok", **reader(n).read(result(f"**File:** /tmp/release-scan-{n}/ws/a.txt"))}] * 2) for n in (1, 2))
        self.assertEqual(compare.answers(one, two)[0], [])

    def test_an_id_edt_made_up_but_not_an_id_of_the_fixture(self) -> None:
        mine, a, b = "8a3c1d5e-0000-4000-8000-000000000011", "e3e62988-1ecc-4656-aece-3ca50b868136", "d5a20b19-1c41-4e4d-ad54-e15a43a7ba25"
        reader = Reader(known=frozenset({mine}))
        self.assertEqual(codes(result(f"**Id:** {a}"), result(f"**Id:** {b}"), reader=reader), [])
        self.assertEqual(codes(result(f"**Id:** {mine}"), result(f"**Id:** {b}"), reader=reader), ["value-changed"])

    def test_rows_without_an_order(self) -> None:
        swapped = TABLE.replace("| A | x |\n| B | y |", "| B | y |\n| A | x |")
        self.assertEqual(codes(result(TABLE), result(swapped), "unordered"), [])
        mixed = TABLE.replace("| A | x |\n| B | y |", "| A | y |\n| B | x |")
        self.assertEqual(codes(result(TABLE), result(mixed), "unordered"), ["value-changed"], "the cells of a row belong together")
        inside = lambda text: result(structured={"report": text})  # noqa: E731
        self.assertEqual(codes(inside(TABLE), inside(swapped), "unordered"), [], "a table inside JSON")
        self.assertEqual(codes(inside(TABLE), inside(mixed), "unordered"), ["value-changed"], "a table inside JSON")
        self.assertEqual(codes(inside(TABLE), inside(swapped)), ["order-changed"], "a table inside JSON")

    def test_a_page_of_such_rows(self) -> None:
        other = TABLE.replace("| A | x |", "| C | z |")
        self.assertEqual(codes(result(TABLE), result(other), "page"), [])
        self.assertEqual(codes(result(TABLE), result(TABLE.replace("| B | y |\n", "")), "page"), ["value-changed"])
        page = lambda *rows: result(structured={"rows": list(rows), "total": 9})  # noqa: E731
        old = page({"id": 1, "text": "a"}, {"id": 2, "text": None})
        self.assertEqual(codes(old, page({"id": 3, "text": "c\nd"}, {"id": 4, "text": "e"}), "page"), [], "other rows")
        self.assertEqual(codes(old, page({"id": 1, "text": "a"}), "page"), ["value-changed"], "a row less")
        self.assertEqual(codes(old, page({"id": 1}, {"id": 2}), "page"), ["part-missing"], "a column less")

    def test_a_column_that_varies_must_still_be_there(self) -> None:
        old, new = "| id | n |\n|---|---|\n| aaa | 1 |\n", "| id | n |\n|---|---|\n| bbb | 1 |\n"
        varies = frozenset({"id"})
        self.assertEqual(codes(result(old), result(new), varies=varies), [])
        self.assertEqual(codes(result(old), result("| n |\n|---|\n| 1 |\n"), varies=varies), ["part-missing"])


if __name__ == "__main__":
    unittest.main()
