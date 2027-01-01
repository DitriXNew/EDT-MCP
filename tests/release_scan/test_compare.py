"""What two observations are told to differ by: the contract, the outcomes, and what two attempts agree on."""

from __future__ import annotations

import copy
import unittest

import scan
from scanner import compare, publish
from scanner.answer import Reader


def tool(properties: dict, required: tuple = (), **more: object) -> dict:
    return {"name": "t", "description": "what it does", "inputSchema": {"type": "object", "properties": properties, "required": list(required)}, **more}


def contract(old: dict, new: dict) -> list[tuple]:
    changes, _ = compare.contract(compare.sealed({"t": old}), compare.sealed({"t": new}))
    return sorted((c["code"], c.get("parameter", "")) for c in changes)


TEXT, NUMBER = {"type": "string"}, {"type": "integer"}


class Contract(unittest.TestCase):
    def test_a_tool_that_is_gone_and_one_that_came(self) -> None:
        changes, more = compare.contract(compare.sealed({"a": tool({})}), compare.sealed({"b": tool({})}))
        self.assertEqual([{k: v for k, v in c.items() if k != "mark"} for c in changes], [{"tool": "a", "code": "tool-removed"}])
        self.assertEqual(more["tools_added"], 1)

    def test_what_a_caller_of_the_old_build_can_notice(self) -> None:
        for old, new, want in [
            (tool({"a": TEXT}), tool({}), [("parameter-removed", "a")]),
            (tool({}), tool({"a": TEXT}, ("a",)), [("required-parameter-added", "a")]),
            (tool({"a": TEXT}), tool({"a": TEXT}, ("a",)), [("parameter-became-required", "a")]),
            (tool({"a": TEXT}), tool({"a": NUMBER}), [("type-removed", "a")]),
            (tool({"a": {"type": ["string", "null"]}}), tool({"a": TEXT}), [("type-removed", "a")]),
            (tool({"a": {}}), tool({"a": TEXT}), [("type-removed", "a")]),
            (tool({"a": {"anyOf": [TEXT, NUMBER]}}), tool({"a": NUMBER}), [("type-removed", "a")]),
            (tool({"a": {**TEXT, "enum": ["x", "y"]}}), tool({"a": {**TEXT, "enum": ["x", "z"]}}), [("enum-value-removed", "a")]),
            (tool({"a": TEXT}), tool({"a": {**TEXT, "enum": ["x"]}}), [("enum-introduced", "a")]),
            (tool({"a": {**NUMBER, "maximum": 1000}}), tool({"a": {**NUMBER, "maximum": 100}}), [("limit-tightened", "a")]),
            (tool({"a": NUMBER}), tool({"a": {**NUMBER, "minimum": 1}}), [("limit-tightened", "a")]),
            (tool({"a": {**TEXT, "pattern": "a+"}}), tool({"a": {**TEXT, "pattern": "b+"}}), [("pattern-changed", "a")]),
            (tool({"a": {**NUMBER, "default": 100}}), tool({"a": {**NUMBER, "default": 10}}), [("default-changed", "a")]),
            (tool({"a": {"type": "array", "items": TEXT}}), tool({"a": {"type": "array", "items": NUMBER}}), [("type-removed", "a")]),
            (tool({"a": {"type": "object", "properties": {"b": TEXT, "c": TEXT}}}), tool({"a": {"type": "object", "properties": {"b": TEXT}}}), [("field-removed", "a")]),
            (tool({"a": {"type": "object", "properties": {"b": TEXT}}}), tool({"a": {"type": "object", "properties": {"b": TEXT}, "required": ["b"]}}), [("field-became-required", "a")]),
            (tool({}, outputSchema={"type": "object", "properties": {"a": TEXT}}), tool({}), [("output-schema-removed", "")]),
            (tool({}, outputSchema={"type": "object", "properties": {"a": TEXT}}), tool({}, outputSchema={"type": "object", "properties": {"a": NUMBER}}), [("output-schema-changed", "")]),
            (tool({}, outputSchema={"type": "object", "required": ["a"], "properties": {"a": TEXT}}), tool({}, outputSchema={"type": "object", "properties": {"a": TEXT}}), [("output-schema-changed", "")]),
            (tool({}, outputSchema={"type": "object", "properties": {"a": {**TEXT, "enum": ["x", "y"]}}}), tool({}, outputSchema={"type": "object", "properties": {"a": {**TEXT, "enum": ["x", "z"]}}}), [("output-schema-changed", "")]),
            (tool({}, outputSchema={"type": "object", "allOf": [{"properties": {"e": {"enum": ["x", "y"]}}}]}), tool({}, outputSchema={"type": "object", "allOf": [{"properties": {"e": {"enum": ["x", "z"]}}}]}), [("output-schema-changed", "")]),
            (tool({}, outputSchema={"type": "object", "allOf": [{"const": {"enum": ["x", "y"]}}]}), tool({}, outputSchema={"type": "object", "allOf": [{"const": {"enum": ["y", "x"]}}]}), [("output-schema-changed", "")]),
            (tool({}, outputSchema={"type": "object", "allOf": [{"properties": {"description": TEXT, "k": TEXT}}]}), tool({}, outputSchema={"type": "object", "allOf": [{"properties": {"k": TEXT}}]}), [("output-schema-changed", "")]),
            (tool({}, outputSchema={"type": "object", "$defs": {"title": TEXT}}), tool({}, outputSchema={"type": "object", "$defs": {"title": NUMBER}}), [("output-schema-changed", "")]),
            (tool({}, annotations={"readOnlyHint": True}), tool({}, annotations={"readOnlyHint": False}), [("annotations-changed", "")]),
        ]:
            with self.subTest(want=want, new=new):
                self.assertEqual(contract(old, new), want)
        closed = copy.deepcopy(tool({"a": TEXT}))
        closed["inputSchema"]["additionalProperties"] = False
        self.assertEqual(contract(tool({"a": TEXT}), closed), [("unknown-fields-refused", "")])

    def test_what_only_widens_is_for_information(self) -> None:
        for old, new, count in [
            (tool({}), tool({"a": TEXT}), "parameters_added"),
            (tool({"a": NUMBER}), tool({"a": {"type": "number"}}), None),
            (tool({"a": TEXT}, ("a",)), tool({"a": TEXT}), None),
            (tool({"a": {**TEXT, "enum": ["x"]}}), tool({"a": {**TEXT, "enum": ["y", "x"]}}), None),
            (tool({"a": {**NUMBER, "maximum": 10}}), tool({"a": {**NUMBER, "maximum": 100}}), None),
            (tool({"a": TEXT}), tool({"a": {**TEXT, "description": "text"}}), None),
            (tool({"a": {**TEXT, "description": "one"}}), tool({"a": {**TEXT, "description": "two"}}), "descriptions_changed"),
            (tool({}), tool({}, outputSchema={"type": "object"}), "output_schemas_added"),
            (tool({}, outputSchema={"type": "object", "properties": {"a": {**TEXT, "enum": ["help", "modify", "read"]}}}), tool({}, outputSchema={"type": "object", "properties": {"a": {**TEXT, "enum": ["read", "help", "modify"]}}}), None),
            (tool({}, outputSchema={"type": "object", "properties": {"a": {"type": ["string", "null"]}}}), tool({}, outputSchema={"type": "object", "properties": {"a": {"type": ["null", "string"]}}}), None),
            (tool({}, outputSchema={"type": "object", "properties": {"a": {**TEXT, "enum": ["x", "y"]}}}), tool({}, outputSchema={"type": "object", "properties": {"a": {**TEXT, "enum": ["y", "x"]}, "b": TEXT}}), "output_fields_added"),
            (tool({}, outputSchema={"type": "object", "allOf": [{"properties": {"e": {"enum": ["x", "y"]}}}]}), tool({}, outputSchema={"type": "object", "allOf": [{"properties": {"e": {"enum": ["y", "x"]}}}]}), None),
            (tool({}, outputSchema={"type": "object", "$defs": {"d": {"type": ["string", "null"]}}}), tool({}, outputSchema={"type": "object", "$defs": {"d": {"type": ["null", "string"]}}}), None),
            (tool({}, outputSchema={"type": "array", "items": [{"type": ["string", "null"]}]}), tool({}, outputSchema={"type": "array", "items": [{"type": ["null", "string"]}]}), None),
            (tool({}, outputSchema={"type": "object", "allOf": [{"properties": {"e": {**TEXT, "description": "one"}}}]}), tool({}, outputSchema={"type": "object", "allOf": [{"properties": {"e": {**TEXT, "description": "two"}}}]}), None),
            (tool({}, outputSchema={"type": "object", "$defs": {"d": {**TEXT, "title": "one"}}}), tool({}, outputSchema={"type": "object", "$defs": {"d": {**TEXT, "title": "two"}}}), None),
            (tool({}, outputSchema={"type": "array", "items": [{**TEXT, "description": "one"}]}), tool({}, outputSchema={"type": "array", "items": [{**TEXT, "description": "two"}]}), None),
            (tool({}, outputSchema={"type": "object", "allOf": [{**TEXT, "examples": ["one"], "$comment": "one", "$id": "one", "$schema": "one"}]}), tool({}, outputSchema={"type": "object", "allOf": [{**TEXT, "examples": ["two"], "$comment": "two", "$id": "two", "$schema": "two"}]}), None),
            (tool({}, outputSchema={"type": "object", "properties": {}}), tool({}, outputSchema={"type": "object", "properties": {"a": TEXT}}), "output_fields_added"),
        ]:
            with self.subTest(new=new):
                changes, more = compare.contract(compare.sealed({"t": old}), compare.sealed({"t": new}))
                self.assertEqual(changes, [])
                self.assertEqual({k for k, v in more.items() if v}, {count} if count else set())

    def test_a_sealed_contract_holds_no_text_of_the_server(self) -> None:
        secret = "CANARY /home/user/secret"
        entry = tool({"a": {**TEXT, "description": secret, "enum": [secret], "default": secret, "pattern": secret, secret: secret}, secret: TEXT}, (secret,),
                     annotations={"title": secret, "readOnlyHint": True}, outputSchema={"title": secret, "properties": {"a": {"const": secret}}})
        entry["description"] = secret
        self.assertNotIn("CANARY", repr(compare.sealed({"t": entry, secret: entry})))


def probe(outcome: str = "ok", facts: tuple = (("p", "1"),), **more: object) -> dict:
    return {"tool": "t", "outcome": outcome, "facts": [list(f) for f in facts], "wording": "", "wrote": False, "log": [], **more}


def seen(probes: dict | None = None, stop: str = "", at: str = "", tools: dict | None = None) -> dict:
    out = {"tools": compare.sealed(tools or {"t": tool({"a": TEXT})}), "steps": {}, "probes": {i: compare.merge([p, p]) for i, p in (probes or {"one": probe(), "two": probe()}).items()}}
    return {**out, "complete": False, "stop": stop, "at": at, "tool": "t" if at else ""} if stop else {**out, "complete": True}


def judged(base: dict, first: dict, second: dict) -> tuple[list, list, list]:
    """(lasting, not compared, failure) as (code, probe or parameter) pairs."""
    pair = lambda rows: sorted((r["code"], r.get("probe") or r.get("parameter") or "") for r in rows)  # noqa: E731
    found, not_compared, failure = scan.confirm(scan.differences(base, first), scan.differences(base, second), first, second)
    for r in found["rows"] + not_compared + failure:
        publish.row(r)  # every code that can come out may be published
    return pair(found["rows"]), pair(not_compared), pair(failure)


class Outcomes(unittest.TestCase):
    def test_each_way_of_not_answering_has_a_name(self) -> None:
        for outcome, code in [("refused", "now-refused"), ("no-answer", "no-answer"), ("malformed", "malformed"), ("protocol-error", "protocol-error"), ("schema-violation", "schema-violation"), ("skipped", "skipped")]:
            with self.subTest(outcome=outcome):
                rows = scan.differences(seen(), seen({"one": probe(outcome, ()), "two": probe()}))["rows"]
                self.assertEqual([(r["code"], r["probe"]) for r in rows], [(code, "one")])
        rows = scan.differences(seen({"one": probe("refused")}), seen({"one": probe()}))["rows"]
        self.assertEqual([r["code"] for r in rows], ["now-answers"], "a refusal that is gone is a change too")

    def test_a_probe_a_build_cannot_be_asked_is_counted_not_reported(self) -> None:
        found = scan.differences(seen(), seen({"one": probe("not-offered", ()), "two": probe()}))
        self.assertEqual((found["rows"], found["counts"]["probes_not_offered"]), ([], 1))

    def test_a_write_and_an_error_entry_behind_the_same_answer(self) -> None:
        rows = scan.differences(seen(), seen({"one": probe(wrote=True), "two": probe(log=["d1"])}))["rows"]
        self.assertEqual([(r["code"], r["probe"]) for r in rows], [("project-files-changed", "one"), ("error-logged", "two")])
        self.assertEqual(scan.differences(seen({"one": probe(log=["d1"])}), seen({"one": probe(log=["d1"])}))["rows"], [], "the baseline logs it too")

    def test_what_one_build_answers_in_two_ways_is_not_compared(self) -> None:
        both = compare.merge([probe(facts=(("p", "1"), ("q", "1"))), probe(facts=(("p", "1"), ("q", "2")))])
        steady = compare.merge([probe(facts=(("p", "1"), ("q", "1")))] * 2)
        other = compare.merge([probe(facts=(("p", "1"), ("q", "3")))] * 2)
        changes, more = compare.answers(both, other)
        self.assertEqual((changes, more["unstable_places"]), ([], 1))
        other = compare.merge([probe(facts=(("p", "2"), ("q", "3")))] * 2)
        self.assertEqual([c["code"] for c in compare.answers(both, other)[0]], ["value-changed"], "the stable part still counts")
        self.assertEqual([c["code"] for c in compare.answers(steady, both)[0]], ["unstable"], "the baseline gave one answer")
        moved = compare.merge([probe(facts=(("p", "1"), ("p", "2"))), probe(facts=(("p", "2"), ("p", "1")))])
        self.assertEqual([c["code"] for c in compare.answers(compare.merge([probe(facts=(("p", "1"), ("p", "2")))] * 2), moved)[0]], ["unstable"])
        self.assertEqual(compare.answers(moved, moved)[0], [])
        self.assertEqual(compare.merge([probe(), probe("refused")])["outcome"], "unstable")

    def test_json_one_build_answers_in_two_ways_is_compared_where_it_repeats(self) -> None:
        build = lambda *turns: compare.merge([{**probe(facts=()), **Reader().read({"structuredContent": {"rows": rows}})} for rows in turns])  # noqa: E731
        row = lambda name, line, time=0: {"name": name, "line": line, "time": time}  # noqa: E731
        codes = lambda old, new: [c["code"] for c in compare.answers(old, new)[0]]  # noqa: E731
        a, b, other = row("A", 1), row("B", 2), row("B", 3)
        steady, moved, late = build([a, b], [a, b]), build([a, b], [b, a]), build([a, b], [a, row("B", 2, 1)])
        crossed = build([a, b], [row("A", 2), row("B", 1)])
        for name, base in (("the order", moved), ("a value", late), ("the pairs", crossed)):
            with self.subTest(name):
                self.assertEqual(codes(base, base), [])
                self.assertEqual(codes(base, steady), [], "one of its two answers")
                self.assertEqual(codes(steady, base), ["unstable"], "the baseline gave one answer")
                self.assertEqual(codes(base, build([a, other], [a, other])), ["value-changed"], "the rest still counts")
        self.assertEqual(codes(moved, build([row("A", 2), row("B", 1)], [row("A", 2), row("B", 1)])), ["value-changed"], "another order is no other row")


    def test_a_sentence_one_build_words_with_another_value_each_time_is_compared_where_it_repeats(self) -> None:
        build = lambda *texts: compare.merge([{**probe(facts=()), **Reader().read({"content": [{"type": "text", "text": f"# T\n\n{text}\n"}]})} for text in texts])  # noqa: E731
        codes = lambda old, new: [c["code"] for c in compare.answers(old, new)[0]]  # noqa: E731
        both, moved = build("Took 17 ms.", "Took 18 ms."), build("Took 17 ms of 18.", "Took 18 ms of 17.")
        for base in (both, moved):
            self.assertEqual(codes(base, base), [])
        self.assertEqual(codes(both, build("Took 19 ms.", "Took 20 ms.")), [], "another value there")
        self.assertIn("value-changed", codes(moved, build("Took 19 ms.", "Took 20 ms.")), "only the order of the two values was seen to change")
        self.assertEqual(codes(both, build("Took 19 ms: NullPointerException.", "Took 20 ms: NullPointerException.")), ["value-changed"], "the rest still counts")
        self.assertEqual(codes(both, build("Took 19 ms.\nDone.", "Took 20 ms.\nDone.")), ["value-changed"], "one more sentence")
        self.assertEqual(codes(build("Took 17 ms.", "Took 17 ms."), both), ["unstable"], "the baseline gave one answer")
        rows = lambda time, *names: f"Took {time} ms.\n\n| Name |\n|---|\n" + "".join(f"| {name} |\n" for name in names)  # noqa: E731
        base = build(rows(17, "A", "B"), rows(18, "B", "A"))
        self.assertEqual(codes(base, build(rows(18, "B", "A"), rows(18, "B", "A"))), [], "one of its two answers, with another value and in another order")
        self.assertEqual(codes(base, build(rows(18, "B", "C"), rows(18, "B", "C"))), ["value-changed"], "another row")


class Marks(unittest.TestCase):
    """What one build does not repeat is left out where it stands, and all around it is compared as ever."""

    def build(self, *answers: object, form: str = "") -> dict:
        sent = lambda one: {"content": [{"type": "text", "text": one}]} if isinstance(one, str) else {"structuredContent": one}  # noqa: E731
        return compare.merge([{**probe(facts=()), **Reader().read(sent(one), form)} for one in answers])

    def check(self, base: tuple, same: tuple, others: dict, forms: tuple = ("", "unordered", "page")) -> None:
        """base: the two answers of the old build. same: pairs the new one may give. others: {name: a pair it may not}"""
        for form in forms:
            old = self.build(*base, form=form)
            for pair in (base, base[::-1], *([one, one] for one in base), *same):
                with self.subTest("no change", form=form, answers=pair):
                    self.assertEqual(compare.answers(old, self.build(*pair, form=form))[0], [])
            for name, pair in others.items():
                with self.subTest(name, form=form):
                    marks = [{change["mark"] for change in compare.answers(old, self.build(*turns, form=form))[0] if change["code"] != "unstable"} for turns in (pair, pair[::-1], (pair[0], pair[0]), (pair[1], pair[1]))]
                    self.assertTrue(set.intersection(*marks), f"told in another way in another attempt: {marks}")

    def test_a_sentence_that_varies_leaves_its_neighbours(self) -> None:
        page = lambda ms, found="Found 2 files.", more="": f"# Summary\n\nTook {ms} ms.\n{found}\n{more}"  # noqa: E731
        both = lambda *more: (page(17, *more), page(18, *more))  # noqa: E731
        self.check(both(), ((page(19), page(20)), (page(21), page(21))), {
            "another number": both("Found 3 files."),
            "a number less": both("Found files."),
            "a neighbour less": both(""),
            "a neighbour more": both("Found 2 files.\nSkipped 1 file."),
            "a block of code": both("Found 2 files.", "```\nA\n```\n"),
            "an item": both("Found 2 files.", "- New data\n"),
        })

    def test_an_item_or_a_label_that_varies_leaves_its_neighbours(self) -> None:
        page = lambda time, name="x", item="Ready": f"# Job\n\n- **Time:** {time}\n- **Name:** {name}\n- {item}\n- At {time}\n"  # noqa: E731
        both = lambda *more: (page(17, *more), page(18, *more))  # noqa: E731
        self.check(both(), ((page(19), page(20)),), {"another label": both("y"), "another item": both("x", "Failed")})

    def test_a_table_whose_rows_change_places_leaves_the_other_one(self) -> None:
        rows = lambda title, *pairs: f"# {title}\n\n| Name | N |\n|---|---|\n" + "".join(f"| {a} | {b} |\n" for a, b in pairs) + "\n"  # noqa: E731
        a, b, swapped = ("A", 1), ("B", 2), (("A", 2), ("B", 1))
        both = lambda second, first=(a, b): (rows("One", *first) + rows("Two", *second), rows("One", *first[::-1]) + rows("Two", *second))  # noqa: E731
        others = {"another pair in the table that keeps its order": both(swapped), "another pair in the table that does not": both((a, b), swapped), "a row less": both((a,)), "a row more": both((a, b, b))}
        self.check(both((a, b)), (), others, ("", "unordered"))
        self.check(both((a, b)), (), {"another order in the table that keeps it": both((b, a))}, ("",))

    def test_a_list_whose_rows_change_places_leaves_the_other_one(self) -> None:
        row = lambda name, n: {"name": name, "n": n}  # noqa: E731
        a, b, swapped = row("A", 1), row("B", 2), [row("A", 2), row("B", 1)]
        both = lambda second, first=(a, b): ({"one": [*first], "two": second}, {"one": [*first[::-1]], "two": second})  # noqa: E731
        self.check(both([a, b]), (), {"another pair in the list that keeps its order": both(swapped), "another pair in the list that does not": both([a, b], tuple(swapped))}, ("", "unordered"))
        self.check(both([a, b]), (), {"another order in the list that keeps it": both([b, a])}, ("",))

    def test_rows_whose_values_change_places_keep_the_borders_in_them(self) -> None:
        def both(n: tuple = (1, 2), message: str = "Error", names: str = "xy") -> tuple:
            row = lambda i, line: {"id": i, "line": line, "message": message, "children": [{"name": name, "n": m} for name, m in zip(names, n)]}  # noqa: E731
            return {"rows": [row(1, 5), row(2, 6)]}, {"rows": [row(1, 6), row(2, 5)]}
        self.check(both(), (), {"values of a nested list swapped": both((2, 1)), "a first number": both(message="Error 8"), "another name": both(names="xz"), "a nested record less": both((1,))}, ("", "unordered"))
        base, other = (self.build(*({"rows": [{"id": i, "line": line} for i, line in rows]} for rows in pair)) for pair in ((((1, 5), (2, 6)), ((1, 6), (2, 5))), (((1, 5), (2, 7)), ((1, 7), (2, 5)))))
        self.assertEqual([change["code"] for change in compare.answers(base, other)[0]], ["value-changed"], "a value none of the rows had")

    def test_a_list_of_another_length_each_time_keeps_the_rows_that_repeat(self) -> None:
        rows = lambda *pairs: {"rows": [{"id": i, "n": n} for i, n in pairs]}  # noqa: E731
        a, b, late = (1, 5), (2, 6), (3, 7)
        self.check((rows(a, b), rows(a, b, late)), ((rows(a, b, (9, 9)), rows(a, b)),), {"a row less": (rows(a), rows(a, late)), "another value": (rows(a, (2, 8)), rows(a, (2, 8), late))}, ("", "unordered"))
        self.check((rows(a, b), rows(a, b, late)), (), {"another order": (rows(b, a), rows(b, a, late))}, ("",))

    def test_a_sentence_of_another_number_of_values_each_time_leaves_its_neighbours(self) -> None:
        page = lambda numbers, found=2, more="": f"# Summary\n\nTook {numbers} ms.\nFound {found} files.\n{more}"  # noqa: E731
        both = lambda *more: (page("17", *more), page("17 18", *more))  # noqa: E731
        self.check(both(), ((page("19"), page("20 21 22")),), {"another number next to it": both(3), "a sentence more": both(2, "Skipped 1 file."), "the same words once more": both(2, "Took 5 ms.")})

    def test_values_that_change_places_are_still_those_values(self) -> None:
        said = lambda name, *values: f"# T\n\n{name}: {', '.join(f'`{value}`' for value in values)}.\n"  # noqa: E731
        code = lambda *lines: "# T\n\n" + "\n".join(["```", *lines, "```"]) + "\n"  # noqa: E731
        inside = lambda *lines: {"t": "\n".join(["```", *lines, "```"])}  # noqa: E731
        message = lambda *values: {"message": f"Deleted {', '.join(f'`{value}`' for value in values)}"}  # noqa: E731
        twice = lambda one: (one, one)  # noqa: E731
        for name, form, others in (
                ("a sentence", lambda *v: said("Modules", *v), {"no values and other words": twice(said("No modules", "Z"))}),
                ("a sentence with one that stays", lambda *v: said("In `Foo`", *v), {"another one there": twice(said("In `Bar`", "A", "B"))}),
                ("a message in JSON", message, {"another number of them": twice(message("everything"))}),
                ("a block of code", code, {"a line in place of two": twice(code("DROP")), "a line more": twice(code("A", "B", "DROP"))}),
                ("a block of code in JSON", inside, {"a line in place of two": twice(inside("C"))})):
            with self.subTest(name):
                self.check((form("A", "B"), form("B", "A")), (), {"other values": (form("X", "Y"), form("Y", "X")), "one other value": (form("A", "C"), form("C", "A")), "one of them twice": twice(form("A", "A")), **others})
        self.check((said("Modules", "A", "B", 5), said("Modules", "B", "A", 6)), (twice(said("Modules", "B", "A", 7)),), {"other values next to one that differs": twice(said("Modules", "X", "Y", 7))})
        self.check((code("A"), code("A", "B")), (), {"another line": twice(code("C")), "another line on top": twice(code("A", "C"))})

    def test_values_that_change_rows_are_still_those_values(self) -> None:
        rows = lambda *lines: {"rows": [{"id": i, "name": f"n{i}", "line": line} for i, line in enumerate(lines)]}  # noqa: E731
        self.check((rows(5, 6, 7), rows(6, 5, 8)), ((rows(6, 5, 9), rows(5, 6, 9)),), {"other lines": (rows(1, 2, 3), rows(1, 2, 3)), "one of them": (rows(5, 1, 2), rows(5, 1, 2))}, ("", "unordered"))

    def test_what_changes_places_leaves_the_order_of_the_others(self) -> None:
        lines = lambda form, end="": lambda order: "# T\n\n" + "".join(form.format(i) for i in order) + end  # noqa: E731
        twice = lambda one: (one, one)  # noqa: E731
        for name, form in (("numbers", lambda order: {"rows": [int(i) for i in order]}), ("records", lambda order: {"rows": [{"n": i} for i in order]}), ("items", lines("- item {}\n")), ("sentences", lines("Read `{}`.\n")),
                           ("lines of code", lambda order: "\n".join(["# T", "```", *order, "```"])), ("values of a sentence", lambda order: "# T\n\nIds " + ", ".join(f"`{i}`" for i in order)),
                           ("rows of a table", lambda order: "# T\n\n| N |\n|---|\n" + "".join(f"| {i} |\n" for i in order))):
            with self.subTest(name):
                self.check((form("1234"), form("2134")), (), {"the two others changed places": (form("1243"), form("2143")), "one of them stands first": (form("3124"), form("3214")), "all": twice(form("4321"))}, ("",))
                self.check((form("1234"), form("3124")), (twice(form("1324")),), {"two that one row passed": twice(form("2134")), "the last one": twice(form("4123"))}, ("",))
        told = [compare.answers(self.build([1, 2, 3, 4], [2, 1, 3, 4]), self.build(turn, turn))[0] for turn in ([1, 2, 4, 3], [2, 1, 4, 3], [4, 1, 2, 3])]
        self.assertEqual([[change["code"] for change in one] for one in told], [["order-changed"]] * 3)
        self.assertEqual((told[0] == told[1], told[0] == told[2]), (True, False), "the mark names those that changed places")
        self.assertEqual([change["code"] for change in compare.answers(self.build([1, 2, 3, 4], [2, 1, 3, 4]), self.build([1, 2, 3, 4], [1, 2, 4, 3]))[0]], ["unstable"], "two orders where the old build gave one")

    def test_a_part_that_changes_places_or_is_not_always_there_leaves_the_order_of_the_others(self) -> None:
        part = {"a": "`A` here.", "b": "`B` there.", "c": "```\nc\n```", "t": "| N |\n|---|\n| 1 |", "i": "- item"}
        text = lambda order: "\n\n".join(part[one] for one in order)  # noqa: E731
        twice = lambda order: (text(order), text(order))  # noqa: E731
        for name, base, same, others in (("a sentence more", ("ac", "acb"), ("bac", "abc"), ("ca", "bca", "cab")), ("a block more", ("ab", "acb"), ("cab",), ("ba", "cba")), ("a table that changes places", ("tabc", "atbc"), (), ("tacb", "abct")),
                                         ("a sentence that passes a block", ("acbi", "cabi"), (), ("abci", "acib"))):
            with self.subTest(name):
                self.check(tuple(map(text, base)), tuple(map(twice, same)), {order: twice(order) for order in others}, ("",))
        self.assertEqual([change["code"] for change in compare.answers(self.build(text("actb"), text("catb")), self.build(text("actb"), text("atcb")))[0]], ["unstable"], "two orders where the old build gave one")

    def test_values_that_change_rows_together_stay_together(self) -> None:
        records = lambda *pairs: {"rows": [{"id": i, "f": f"f{i}", "g": f"g{i}", "h": f"h{i}", "a": a, "b": b} for i, (a, b) in enumerate(pairs)]}  # noqa: E731
        table = lambda *pairs: "| id | f | g | h | a | b |\n|---|---|---|---|---|---|\n" + "".join(f"| {i} | f{i} | g{i} | h{i} | {a} | {b} |\n" for i, (a, b) in enumerate(pairs))  # noqa: E731
        twice = lambda one: (one, one)  # noqa: E731
        for name, rows in (("records", records), ("a table", table)):
            with self.subTest(name):
                self.check((rows("xp", "yq"), rows("yq", "xp")), (), {"other pairs": twice(rows("xq", "yp")), "other pairs in another order each time": (rows("xq", "yp"), rows("yp", "xq"))}, ("", "unordered"))
                self.check((rows("xp", "yq", "zr"), rows("yq", "zr", "xp")), (twice(rows("zr", "xp", "yq")),), {"two of three": twice(rows("xp", "yr", "zq"))}, ("", "unordered"))
        codes = [change["code"] for change in compare.answers(self.build(records("xp", "yq"), records("yq", "xp")), self.build(records("xp", "yq"), records("yp", "xq")))[0]]
        self.assertEqual(codes, ["unstable"], "only one of its two answers holds them together")

    def test_a_row_on_top_has_a_mark_of_its_own_next_to_one_that_is_another_each_time(self) -> None:
        for name, base, form in (("a list of values", (["t1"], ["t2"]), lambda new: ["t3", new]), ("with one that stays", (["t1", "a"], ["t2", "a"]), lambda new: ["t3", "a", new]),
                                 ("a list of records and values", ([{"v": 1}, "t1"], [{"v": 1}, "t2"]), lambda new: [{"v": 1}, "t3", {"name": new}]), ("items", ("- t1", "- t2"), lambda new: f"- t3\n- {new}")):
            with self.subTest(name):
                one, other, again = (compare.answers(self.build(*base), self.build(form(new), form(new)))[0] for new in "BCB")
                self.assertEqual(([change["code"] for change in one], one), (["value-changed"], again))
                self.assertNotEqual(one, other)

    def test_what_is_not_always_there_is_what_was_there(self) -> None:
        page = lambda *more: "# T\n\nHead.\n\n" + "\n".join(more) + "\n"  # noqa: E731
        code = lambda line: f"```\n{line}\n```\n"  # noqa: E731
        table = lambda *cells: "| Name |\n|---|\n" + "".join(f"| {cell} |\n" for cell in cells)  # noqa: E731
        twice = lambda one: (one, one)  # noqa: E731
        for name, once, other in (("a block of code", code("alpha"), code("zzz")), ("a sentence", "Took 17 ms.", "Took 99 ms."), ("a label", "**Late:** yes", "**Late:** no"), ("an item", "- one", "- two"),
                                  ("a table", table("A"), table("B"))):
            with self.subTest(name):
                self.check((page(once), page()), (), {"another one": twice(page(other)), "one more": twice(page(once, "", other))}, ("", "unordered"))
        self.check((page(code("alpha"), code("k")), page(code("k"))), (), {"another block next to the steady one": twice(page(code("k"), code("zzz")))})
        self.check(({"a": 1, "w": "x"}, {"a": 1}), (), {"another value of a member": twice({"a": 1, "w": "other"}), "a member that came and one that went": twice({"b": 1, "w": "x"})})
        self.check(({"a": 1, "w": {"b": 1, "c": [1, 2]}}, {"a": 1}), (twice({"a": 1, "w": {"b": 1, "c": [1, 2], "d": 3}}),), {"another value in a member": twice({"a": 1, "w": {"b": 1, "c": [1, 3]}})}, ("", "unordered"))
        self.check(([{"a": 1, "w": 5}], [{"a": 1}]), (), {"another value in a row": twice([{"a": 1, "w": 999}])}, ("", "unordered"))
        one = self.build({"a": 1, "w": 5}, {"a": 1})
        self.assertEqual([change["code"] for change in compare.answers(one, self.build({"a": 1, "w": 6}, {"a": 1}))[0]], ["value-changed"], "it is not always there in the new build either")

    def test_another_order_each_time_is_another_difference(self) -> None:
        table = lambda *names: "# T\n\n| Name |\n|---|\n" + "".join(f"| {name} |\n" for name in names)  # noqa: E731
        for name, form in (("numbers", lambda *i: {"rows": [*i]}), ("records", lambda *i: {"rows": [{"id": n} for n in i]}), ("records with a new field", lambda *i: {"rows": [{"id": n, **({} if i == (1, 2, 3, 4) else {"new": 1})} for n in i]}),
                           ("rows of a table", table), ("lines of code", lambda *i: "\n".join(["# T", "```", *map(str, i), "```"])), ("values of a sentence", lambda *i: "# T\n\nModules " + ", ".join(map(str, i)))):
            with self.subTest(name):
                base = form(1, 2, 3, 4)
                told = [[(change["code"], change["mark"]) for change in compare.answers(self.build(base, base), self.build(turn, turn))[0]] for turn in (form(2, 1, 3, 4), form(1, 2, 4, 3), form(4, 3, 2, 1), form(2, 1, 3, 4))]
                self.assertEqual([[code for code, _ in one] for one in told], [["order-changed"]] * 4)
                self.assertEqual((len({one[0][1] for one in told}), told[0]), (3, told[3]))
        rows = lambda *lines: {"rows": [{"id": i, "name": f"n{i}", "line": line} for i, line in enumerate(lines)]}  # noqa: E731
        base, one, other = (self.build(*(rows(*lines) for lines in pair)) for pair in (((5, 6), (6, 5)), ((5, 7), (5, 7)), ((5, 8), (5, 8))))
        self.assertNotEqual(*(compare.answers(base, new)[0] for new in (one, other)), "another value where the lines change rows")

    def test_an_order_that_differs_in_the_second_attempt_is_not_confirmed(self) -> None:
        rows = lambda *i: self.build({"rows": [*i]}, {"rows": [*i]})  # noqa: E731
        whole = lambda one: {**seen(), "probes": {"one": one}}  # noqa: E731
        base = whole(rows(1, 2, 3, 4))
        self.assertEqual(judged(base, whole(rows(2, 1, 3, 4)), whole(rows(1, 2, 4, 3))), ([], [("different-each-time", "one")], []))
        self.assertEqual(judged(base, whole(rows(2, 1, 3, 4)), whole(rows(2, 1, 3, 4))), ([("order-changed", "one")], [], []))


class Attempts(unittest.TestCase):
    """The attempts are never merged into one status: only the same fact in both is a finding."""

    BROKEN = {"one": probe(facts=(("p", "2"),)), "two": probe()}

    def test_the_same_difference_twice(self) -> None:
        self.assertEqual(judged(seen(), seen(self.BROKEN), seen(self.BROKEN)), ([("value-changed", "one")], [], []))

    def test_a_difference_that_went_away(self) -> None:
        self.assertEqual(judged(seen(), seen(self.BROKEN), seen()), ([], [("not-repeated", "one")], []))
        self.assertEqual(judged(seen(), seen(), seen(self.BROKEN)), ([], [("not-repeated", "one")], []))

    def test_another_difference_each_time(self) -> None:
        other = {"one": probe(facts=(("p", "3"),)), "two": probe()}
        self.assertEqual(judged(seen(), seen(self.BROKEN), seen(other)), ([], [("different-each-time", "one")], []))

    def test_a_difference_the_second_attempt_did_not_reach(self) -> None:
        cut = seen({"two": probe()}, "server-down", "one")
        self.assertEqual(judged(seen(), seen(self.BROKEN), cut), ([], [("not-reached", "one"), ("server-down", "one"), ("server-unstable", "")], []))

    def test_a_server_that_goes_down_at_the_same_call_twice(self) -> None:
        cut = seen({}, "server-down", "one")
        cut["probes"] = {}
        self.assertEqual(judged(seen(), cut, cut), ([], [("not-reached", "")], [("server-down", "one")]))

    def test_a_fixture_that_does_not_load_twice_and_a_budget_that_ends_twice(self) -> None:
        for code, failure in (("fixture-not-loaded", [("fixture-not-loaded", "one")]), ("time-budget", []), ("scanner-failed", []), ("not-our-server", [])):
            cut = seen({"two": probe()}, code, "one")
            self.assertEqual(judged(seen(), cut, cut)[2], failure, code)
            self.assertEqual({c for c, _ in judged(seen(), cut, cut)[1]}, {"not-reached"} if failure else {"not-reached", code})

    def test_a_server_that_goes_down_in_two_places(self) -> None:
        one, two = seen({"two": probe()}, "server-down", "one"), seen({"one": probe()}, "no-answer", "two")
        lasting, open_, failure = judged(seen(), one, two)
        self.assertEqual((lasting, failure), ([], []))
        self.assertEqual(open_, [("no-answer", "two"), ("not-reached", ""), ("server-down", "one")])

    def test_the_contract_is_confirmed_too(self) -> None:
        less = seen(tools={"t": tool({})})
        self.assertEqual(judged(seen(), less, less)[0], [("parameter-removed", "a")])
        self.assertEqual(judged(seen(), less, seen())[:2], ([], [("not-repeated", "a")]))

    def test_an_output_schema_that_lists_an_enum_in_another_order_each_time_is_confirmed(self) -> None:
        schema = lambda *fields, order=("x", "y"): seen(tools={"t": tool({}, outputSchema={"type": "object", "properties": {"e": {**TEXT, "enum": list(order)}, **{f: TEXT for f in fields}}})})  # noqa: E731
        self.assertEqual(judged(schema("a"), schema(), schema(order=("y", "x")))[0], [("output-schema-changed", "")])

    def test_a_contract_that_changes_in_another_way_each_time_is_not_confirmed(self) -> None:
        bound = lambda most: seen(tools={"t": tool({"a": {**NUMBER, "maximum": most}})})  # noqa: E731
        self.assertEqual(judged(bound(100), bound(10), bound(20))[:2], ([], [("different-each-time", "a")]))
        self.assertEqual(judged(bound(100), bound(10), bound(10))[0], [("limit-tightened", "a")])

    def test_two_attempts_cut_short_confirm_no_answer_difference(self) -> None:
        one, two = seen(self.BROKEN, "server-down", "three"), seen(self.BROKEN, "server-down", "three")
        lasting, open_, failure = judged(seen(), one, two)
        self.assertEqual((lasting, failure), ([], [("server-down", "three")]))
        self.assertIn(("not-reached", "one"), open_)


if __name__ == "__main__":
    unittest.main()
