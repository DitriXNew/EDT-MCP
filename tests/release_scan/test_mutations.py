"""Random answers, in JSON and in Markdown, with one change each: what a client can notice is told, what is for information
or noise is not.

A build that does not repeat all of its answer is no excuse: next to a value, an order or a number of rows that differ from
turn to turn every change is told as ever, and nothing else is.

A failure names the seed of its case, and case(seed) or markdown_case(seed) builds it again:

    python -c "import test_mutations; print(test_mutations.case(17))"
"""

from __future__ import annotations

import copy
import gc
import itertools
import json
import pickle
import random
import unittest
from collections import Counter
from collections.abc import Callable

from scanner import compare
from scanner.answer import Reader

VARIES = "occurrenceId"
NAMES = ("id", "name", "line", "state", "text", "items", "rows", "message", VARIES)
MINE = "8a3c1d5e-0000-4000-8000-000000000011"
NO_CODE = "Alpha\n```bsl\n```"
SAID = (None, "true", "null", "{}", "[]", "", "Alpha", MINE, NO_CODE)


# ─────────────────────────────── an answer ─────────────────────────────────

def new_id(r: random.Random) -> str:
    """An id EDT made up: a new one in every run, so two of them read alike."""
    return "-".join(f"{r.getrandbits(4 * n):0{n}x}" for n in (8, 4, 4, 4, 12))


def scalar(r: random.Random, name: str = "") -> object:
    if name == "message":
        return f"Error {r.randrange(9)} in line {r.randrange(9)}" if r.random() < 0.75 else "Error"
    return r.choice((lambda: r.randrange(4), lambda: r.random() < 0.5, lambda: r.randrange(9) / 2, lambda: f"{r.randrange(4)}", lambda: f"Alpha {r.randrange(9)}",
                     lambda: code(r), lambda: f"```bsl\n{code(r)}\n```", *(lambda said=said: said for said in SAID)))()


def code(r: random.Random) -> str:
    return "\n".join(f"{r.choice('ABC')} = {r.choice(('C', 'D', '1', '2'))};" for _ in range(r.randrange(2, 4)))


def value(r: random.Random, depth: int, name: str = "") -> object:
    kind = r.random()
    if name in ("message", VARIES) or depth <= 0 or kind < 0.5:
        return scalar(r, name)
    if kind < 0.7:
        return record(r, depth - 1)
    return [record(r, depth - 1) if r.random() < 0.9 else scalar(r) for _ in range(r.randrange(4))]


def record(r: random.Random, depth: int) -> dict:
    if r.random() < 0.1:
        return {}
    out = {name: value(r, depth, name) for name in r.sample(NAMES, r.randrange(1, 4))}
    if r.random() < 0.15:
        out |= {new_id(r): scalar(r) for _ in range(2)}
    return out


def answer(r: random.Random) -> dict:
    """Records with much in common: equal ones, and ones that hold all another one holds."""
    rows = [record(r, 2) for _ in range(r.randrange(2, 4))]
    twin = r.choice(rows)
    rows += [copy.deepcopy(twin), {**copy.deepcopy(twin), **record(r, 1)}]
    r.shuffle(rows)
    return {"problems": rows, "head": record(r, 1), "foot": record(r, 1), "empty": {}, "ids": {new_id(r): scalar(r) for _ in range(2)}, VARIES: scalar(r), **record(r, 2)}


def plain(tree: object, ordered: bool, same_run: bool, page: bool, name: str = "") -> str:
    """The answer with all that says nothing taken away, for a change that changed nothing to be left out. In one run a
    made-up id is a name like any other, and what varies is a value. A page tells the number of its rows and their columns."""
    if name == VARIES and not same_run:
        return ""
    if isinstance(tree, dict):
        members = [f"{json.dumps('<id>' if is_new(key) and not same_run else key)}: {plain(member, ordered, same_run, page, key)}" for key, member in tree.items()]
        return "{" + ", ".join(sorted(members)) + "}"
    if isinstance(tree, list) and page:
        return f"{len(tree)} rows of {sorted({column.rstrip('[]') for row in tree for column in columns(row)})}"
    if isinstance(tree, list):
        members = [plain(member, ordered, same_run, page) for member in tree]
        return "[" + ", ".join(members if ordered else sorted(members)) + "]"
    return json.dumps(tree)


def columns(row: object, at: str = "") -> set[str]:
    members = [(f"{at}.{'<id>' if is_new(key) else key}", "" if key == VARIES else member) for key, member in row.items()] if isinstance(row, dict) else [
        (at + "[]", member) for member in row] if isinstance(row, list) else []
    return {at}.union(*(columns(member, place) for place, member in members))


def is_new(key: str) -> bool:
    return key.count("-") == 4


def shuffled(r: random.Random, tree: object) -> object:
    if isinstance(tree, dict):
        return {key: shuffled(r, member) for key, member in tree.items()}
    return r.sample([shuffled(r, member) for member in tree], len(tree)) if isinstance(tree, list) else tree


def places(tree: object, page: bool = False) -> list[tuple]:
    """(holder, key or index) of every value that is compared: none under a key that varies, none in a row of a page."""
    out: list[tuple] = []
    for key, member in tree.items() if isinstance(tree, dict) else enumerate(tree) if isinstance(tree, list) and not page else ():
        if key != VARIES:
            out += [(tree, key), *places(member, page)]
    return out


def clone(tree: object) -> object:
    return pickle.loads(pickle.dumps(tree))  # as copy.deepcopy(), several times as fast


def held(tree: object, kind: type, page: bool = False) -> list:
    return [node for node in (tree, *(holder[key] for holder, key in places(tree, page))) if type(node) is kind]


# ─────────────────────────────── the changes ───────────────────────────────
# Each takes an answer and changes it in place. IndexError: this answer has nothing to change that way.

def change_a_value(r: random.Random, tree: dict, page: bool) -> None:
    holder, key = r.choice([(h, k) for h, k in places(tree, page) if not isinstance(h[k], (dict, list))])
    holder[key] = scalar(r, str(key))


def change_a_type(r: random.Random, tree: dict, page: bool) -> None:
    holder, key = r.choice([(h, k) for h, k in places(tree, page) if k != "message"])
    was = holder[key]
    if isinstance(was, str):
        try:
            holder[key] = json.loads(was)
        except ValueError:
            holder[key] = [was]
    else:
        holder[key] = int(was) if isinstance(was, bool) else bool(was) if was in (0, 1) and r.random() < 0.5 else json.dumps(was)


def an_empty_object_as_something_else(r: random.Random, tree: dict, page: bool) -> None:
    holder, key = r.choice([(h, k) for h, k in places(tree, page) if h[k] == {}])
    holder[key] = r.choice(("{}", []))


def an_object_as_the_list_of_its_pairs(r: random.Random, tree: dict, page: bool) -> None:
    holder, key = r.choice([(h, k) for h, k in places(tree, page) if isinstance(h[k], dict)])
    holder[key] = [[name, member] for name, member in holder[key].items()]


def lose_a_key(r: random.Random, tree: dict, page: bool) -> None:
    holder = r.choice([o for o in held(tree, dict, page) if o])
    del holder[r.choice(list(holder))]


def lose_a_key_that_reads_like_another(r: random.Random, tree: dict, page: bool) -> None:
    holder, key = r.choice([(o, k) for o in held(tree, dict, page) for k in o if is_new(k)])
    del holder[key]


def move_a_field(r: random.Random, tree: dict, page: bool) -> None:
    one, two = r.sample([o for o in held(tree, dict, page) if o is not tree], 2)
    key = r.choice([k for k in one if k not in two and not any(node is two for node in held(one[k], dict))])
    two[key] = one.pop(key)


def swap_two_values(r: random.Random, tree: dict, page: bool) -> None:
    one, two = r.sample(held(tree, dict, page), 2)
    key = r.choice([k for k in one if k in two and k != VARIES and not any(node in (one, two) for o in (one, two) for node in held(o[k], dict))])
    one[key], two[key] = two[key], one[key]


def swap_two_values_of_made_up_ids(r: random.Random, tree: dict, page: bool) -> None:
    holder = r.choice([o for o in held(tree, dict) if sum(map(is_new, o)) > 1])
    one, two = r.sample([k for k in holder if is_new(k)], 2)
    holder[one], holder[two] = holder[two], holder[one]


def the_first_number_of_a_message(r: random.Random, tree: dict, page: bool) -> None:
    holder, key = r.choice([(h, k) for h, k in places(tree, page) if h[k] == "Error"])
    holder[key] += f" {r.randrange(9)}"


def the_first_line_of_code(r: random.Random, tree: dict, page: bool) -> None:
    holder, key = r.choice([(h, k) for h, k in places(tree, page) if h[k] == NO_CODE])
    holder[key] = f"Alpha\n```bsl\n{code(r)}\n```"


def add_a_word(r: random.Random, tree: dict, page: bool) -> None:
    holder, key = r.choice([(h, k) for h, k in places(tree, page) if isinstance(h[k], str) and k != "message"])  # in a message it is only another wording
    holder[key] += " more"


def add_a_number(r: random.Random, tree: dict, page: bool) -> None:
    holder, key = r.choice([(h, k) for h, k in places(tree, page) if isinstance(h[k], str)])
    holder[key] += " and 8"


def add_a_line_of_code(r: random.Random, tree: dict, page: bool) -> None:
    holder, key = r.choice([(h, k) for h, k in places(tree, page) if isinstance(h[k], str) and "\n" in h[k]])
    lines = holder[key].split("\n")
    lines.insert(r.randrange(1, len(lines)), code(r).split("\n")[0])
    holder[key] = "\n".join(lines)


def lose_a_row(r: random.Random, tree: dict, page: bool) -> None:
    rows = r.choice([rows for rows in held(tree, list, page) if rows])
    del rows[r.randrange(len(rows))]


def add_a_row(r: random.Random, tree: dict, page: bool) -> None:
    rows = r.choice(held(tree, list, page))
    rows.insert(r.randrange(len(rows) + 1), r.choice([record(r, 1), *copy.deepcopy(rows)]))


def lose_a_column(r: random.Random, tree: dict, page: bool) -> None:
    rows = r.choice([rows for rows in held(tree, list, page) if any(isinstance(row, dict) and row for row in rows)])
    key = r.choice([k for row in rows if isinstance(row, dict) for k in row if not is_new(k)])
    for row in rows:
        if isinstance(row, dict):
            row.pop(key, None)


def reorder(r: random.Random, tree: dict, page: bool) -> None:
    r.shuffle(r.choice([rows for rows in held(tree, list) if len(rows) > 1]))


def add_a_key(r: random.Random, tree: dict, page: bool) -> None:
    for _ in range(r.randrange(1, 4)):
        holder = r.choice(held(tree, dict))
        holder[r.choice([name for name in (*NAMES, "since", new_id(r)) if name not in holder])] = value(r, 1)


def add_a_key_to_one_of_equal_records(r: random.Random, tree: dict, page: bool) -> None:
    row = r.choice([row for rows in held(tree, list) for row in rows if isinstance(row, dict) and rows.count(row) > 1])
    row[r.choice([name for name in (*NAMES, "since") if name not in row])] = value(r, 1)


def change_what_varies(r: random.Random, tree: dict, page: bool) -> None:
    for holder in held(tree, dict):
        if VARIES in holder:
            holder[VARIES] = value(r, 1)


def ids_of_another_run(r: random.Random, tree: dict, page: bool) -> None:
    for holder in held(tree, dict):
        for key in [k for k in holder if is_new(k)]:
            holder[new_id(r)] = holder.pop(key)


def other_rows(r: random.Random, tree: dict, page: bool) -> None:
    for holder, key in places(tree["problems"]):
        if not isinstance(holder[key], (dict, list)):
            holder[key] = scalar(r)


def something_else_that_varies(r: random.Random, tree: dict, page: bool) -> None:
    holder = r.choice([o for o in held(tree, dict) if VARIES in o])
    holder[VARIES] = r.choice([said for said in ("Alpha", 1, True, None) if said != holder[VARIES]])


ALL = ("", "unordered", "page")
# (change, forms, of the text copy alone)
TOLD = [(change, ALL, alone) for alone in (False, True) for change in (
    change_a_value, change_a_type, an_empty_object_as_something_else, an_object_as_the_list_of_its_pairs, lose_a_key, lose_a_key_that_reads_like_another, move_a_field, swap_two_values,
    the_first_number_of_a_message, the_first_line_of_code, add_a_word, add_a_number, add_a_line_of_code, lose_a_row, add_a_row, lose_a_column)] + [
        (reorder, ("",), False), (reorder, ("",), True), (swap_two_values_of_made_up_ids, ALL, True), (something_else_that_varies, ALL, True)]
UNTOLD = [(add_a_key, ALL, False), (add_a_key_to_one_of_equal_records, ALL, False), (change_what_varies, ALL, False), (ids_of_another_run, ALL, False),
          (swap_two_values_of_made_up_ids, ALL, False), (reorder, ("unordered",), False), (reorder, ("unordered",), True), (other_rows, ("page",), False)]
KINDS = [(told, change, form, alone, copied) for told, kinds in ((True, TOLD), (False, UNTOLD)) for change, forms, alone in kinds for form in forms
         for copied in ((True,) if alone else (False, True))]
CASES = 11 * len(KINDS)


def jobs(r: random.Random) -> list[dict]:
    """The rows breath() acts on: what stands in them besides a line and a time is as steady as the rest."""
    numbered = r.random() < 0.5  # all or none, for a first number to be the first one in all the rows
    rows = [{"id": i, "message": f"Error {r.randrange(9)}" if numbered else "Error", "children": [{"name": name, "n": n} for name, n in zip("xyz", r.sample(range(9), 3))]} for i in range(3)]
    return [{**row, "nested": record(r, 1)} for row in rows]


def the_values_of_two_nested_rows_swapped(r: random.Random, tree: dict, _: bool) -> None:
    one, other = r.sample(r.choice(tree["jobs"])["children"], 2)
    one["n"], other["n"] = other["n"], one["n"]


def the_first_number_of_a_row(r: random.Random, tree: dict, _: bool) -> None:
    r.choice([row for row in tree["jobs"] if row["message"] == "Error"])["message"] = f"Error {r.randrange(9)}"


# What breath() puts into an answer in another way each time. A change of it stands under this name until then.
BREATH = "breath"
SWAYING = {"lines": (100, 101), "marks": ("p", "q"), "names": ("A", "B"), "code": ("alpha", "beta"), "late": {"n": 1, "in": {"m": 2}}, "steps": (1, 2, 3, 4), "stamps": (), "wanted": "Foo"}


def other_values_of_those_that_change_places(r: random.Random, tree: dict, _: bool) -> None:
    tree[BREATH] = {"names": r.choice((("X", "Y"), ("A", "Y"), ("A", "A"), ("Z",), ("A", "B", "C")))}


def other_lines_of_code_of_those_that_change_places(r: random.Random, tree: dict, _: bool) -> None:
    tree[BREATH] = {"code": r.choice((("gamma",), ("alpha", "gamma"), ("alpha", "alpha"), ("alpha", "beta", "gamma")))}


def other_values_of_those_that_change_rows(r: random.Random, tree: dict, _: bool) -> None:
    tree[BREATH] = {"lines": r.choice(((7, 8), (107, 108)))}


def another_value_of_what_is_not_always_there(r: random.Random, tree: dict, _: bool) -> None:
    tree[BREATH] = {"late": r.choice(({"n": 9, "in": {"m": 2}}, {"n": 1, "in": {"m": 9}}, {"n": 1, "in": {}}, "1"))}


def other_pairs_of_values_that_change_rows_together(r: random.Random, tree: dict, _: bool) -> None:
    tree[BREATH] = {"marks": ("q", "p")}


def another_order_of_those_that_keep_it(r: random.Random, tree: dict, _: bool) -> None:
    tree[BREATH] = {"steps": r.choice(((1, 2, 4, 3), (3, 1, 2, 4), (4, 3, 1, 2)))}


def a_value_more_next_to_one_that_is_another_each_time(r: random.Random, tree: dict, _: bool) -> None:
    tree[BREATH] = {"stamps": (f"stamp {r.randrange(9)}",)}


def another_value_in_quotes_after_an_apostrophe(r: random.Random, tree: dict, _: bool) -> None:
    tree[BREATH] = {"wanted": f"Item{r.randrange(9)}"}


# A copy next to a change tells nothing more. What stands in a row of a page is not compared.
BREATHING = [kind for kind in KINDS if kind[3] or not kind[4]] + [(True, change, form, False, False) for change, forms in (
    (the_values_of_two_nested_rows_swapped, ALL[:2]), (the_first_number_of_a_row, ALL[:2]), (other_values_of_those_that_change_rows, ALL[:2]), (other_values_of_those_that_change_places, ALL),
    (other_lines_of_code_of_those_that_change_places, ALL), (another_value_of_what_is_not_always_there, ALL), (other_pairs_of_values_that_change_rows_together, ALL[:2]), (another_order_of_those_that_keep_it, ("",)),
    (a_value_more_next_to_one_that_is_another_each_time, ALL), (another_value_in_quotes_after_an_apostrophe, ALL)) for form in forms for _ in range(4)]


def breathing_answer(r: random.Random) -> dict:
    kept = {key: member for key, member in answer(r).items() if key in ("problems", "head", "empty", "ids", VARIES)}
    return {**kept, "jobs": jobs(r), "log": [{"at": i, "text": scalar(r, "message")} for i in range(2)], "queue": [{"id": i, "rows": [{"n": n} for n in r.sample(range(9), 2)]} for i in range(2)]}


def breath(r: random.Random, tree: dict, n: int) -> dict:
    """An answer of a build that gives another one in every turn: rows, values of a sentence and lines of code in another order,
    two lines that changed rows, each with its mark, next to a third one, a time, and a row and a member more. n: which of its
    two answers it is."""
    tree = clone(tree)
    own = {**SWAYING, **tree.pop(BREATH, {})}
    rows = tree.get("jobs")
    if isinstance(rows, list) and rows:
        for i, row in enumerate(rows):
            if isinstance(row, dict) and row.get("id") in (0, 1):
                row["line"], row["mark"] = own["lines"][(row["id"] + n) % 2], own["marks"][(row["id"] + n) % 2]
            if isinstance(row, dict) and row.get("id") == 2:
                row["time"], row["line"] = f"{r.random()}", r.random()
    if isinstance(tree.get("queue"), list):
        tree["queue"] = tree["queue"][::-1] if n else tree["queue"]
    if n and isinstance(tree.get("log"), list):
        tree["log"].append({"at": "end"})
    names, lines = (own[key][::-1 if n else 1] for key in ("names", "code"))
    tree["modules"] = {"message": f"Modules: {', '.join(f'`{name}`' for name in names)}.", "source": "\n".join(["```bsl", *lines, "```"])}
    tree["wanted"] = {"message": f"Can't find '{own['wanted']}', took {r.random()}"}
    tree["steps"] = [{1: 2, 2: 1}.get(step, step) if n else step for step in own["steps"]]
    tree["stamps"] = [f"{r.random()}", *own["stamps"]]
    return tree if n else {**tree, "late": own["late"]}


TURNS = ((0, 1), (1, 0), (0, 0), (1, 1))


def hidden(old: dict, new: dict, page: bool) -> bool:
    """Whether the change is one of those that breath() makes itself: another order of the queue, a row more in the log."""
    only = [key for key in old.keys() | new.keys() if key not in new or key not in old or json.dumps(old[key]) != json.dumps(new[key])]
    if len(only) != 1 or not isinstance(new.get(only[0]), list):
        return False
    was, now = (list(map(json.dumps, side[only[0]])) for side in (old, new))
    left = iter(now)
    return sorted(was) == sorted(now) if only == ["queue"] else only == ["log"] and (page or all(row in left for row in was))


def case(seed: int, breathing: bool = False) -> dict:
    """{told: whether it must be, change, form, varies, sides: the two results}; breathing: `turns` in place of sides, two
    results of the old build and of the new one, and those of its second attempt"""
    kinds = BREATHING if breathing else KINDS
    told, change, form, alone, copied = kinds[seed % len(kinds)]
    r, ordered, page = random.Random(seed), form != "unordered", form == "page" and not alone
    for attempt in range(1000):
        if attempt % 5 == 0:
            old = breathing_answer(r) if breathing else answer(r)
            before = told and plain(old, ordered, alone, page)
        new = clone(old)
        try:
            change(r, new, page)
        except (IndexError, ValueError):
            continue
        if told and plain(new, ordered, alone, page) == before:
            continue
        if breathing and told and hidden(old, new, page):
            continue
        if not ordered and r.random() < 0.5:
            new = shuffled(r, new)
        if told and not alone and r.random() < 0.3:  # new fields next to a change do not hide it
            for holder in r.sample(held(new, dict), 2):
                holder["since"] = scalar(r)
        written_ = lambda side, text: {"structuredContent": side, "content": [{"type": "text", "text": json.dumps(text)}] if copied else []}  # noqa: E731
        one = {"told": told, "change": change.__name__ + (" in the copy alone" if alone else ""), "form": form, "copied": copied}
        pairs = ((old, old), (old if alone else new, new))
        if not breathing:
            return {**one, "sides": [written_(*pair) for pair in pairs]}
        turns, seen = [], TURNS[:3] if "late" in new.get(BREATH, ()) else TURNS  # what is not there is not another value
        for pair, which in zip((*pairs, pairs[1]), ((0, 1), r.choice(seen), r.choice(seen))):
            now = [r.getrandbits(32) for _ in which]
            turns.append([written_(*(breath(random.Random(at), side, n) for side in pair)) for at, n in zip(now, which)])
        return {**one, "turns": turns}
    raise AssertionError(f"seed {seed}: no answer to change with {change.__name__}")


# ─────────────────────────────── a Markdown answer ─────────────────────────
# A list of sections: {"title", "bullets", "labels": {name: value}, "said": [[words, values]], "columns", "rows", "code": [lines],
# "items": [text]}

LABELS, COLUMNS = ("File", "Kind", "Lines", "Owner", "Since"), ("Name", "Type", "Id", "Line")
WORDS = ("Found", "It was seen with", "Skipped", "Nothing to tell", "It can't be")


def named(r: random.Random) -> str:
    return r.choice((lambda: str(r.randrange(99)), lambda: f"`Module.{r.choice('ABCD')}`", lambda: f"'Item {r.choice('ABCD')}'"))()


def section(r: random.Random, title: str) -> dict:
    columns = list(r.sample(COLUMNS, r.randrange(0, 4)))
    return {"title": title, "bullets": r.random() < 0.5, "labels": {name: f"{r.choice('xyz')}{r.randrange(9)}" for name in r.sample(LABELS, r.randrange(0, 4))},
            "said": [[r.choice(WORDS), [named(r) for _ in range(r.randrange(3))]] for _ in range(r.randrange(3))],
            "columns": columns, "rows": [[f"{r.choice('pq')}{r.randrange(4)}" for _ in columns] for _ in range(r.randrange(4))] if columns else [],
            "code": [code(r).split("\n") if r.random() < 0.7 else [] for _ in range(r.randrange(3))], "items": [f"Alpha {r.randrange(9)}" for _ in range(r.choice((0, 0, 2)))]}


def document(r: random.Random) -> list[dict]:
    return [section(r, title) for title in r.sample(("Module", "Usages", "Item 1", "Item 2", "Source"), r.randrange(1, 4))]


def written(sections: list[dict]) -> dict:
    """The answer as the server gives it."""
    blocks = []
    for one in sections:
        blocks += [f"{'#' * one.get('level', 2)} {one['title']}" if one["title"] else "", "\n".join(f"{'- ' * one['bullets']}**{name}:** {said}" for name, said in one["labels"].items())]
        blocks += [" ".join([words, " and ".join(values)]).strip() + "." for words, values in one["said"]]
        if one["columns"]:
            blocks.append("\n".join("| " + " | ".join(cells) + " |" for cells in (one["columns"], ["---"] * len(one["columns"]), *one["rows"])))
        blocks += ["\n".join(["```bsl", *lines, "```"]) for lines in one["code"]] + ["\n".join(f"- {item}" for item in one["items"])]
    return {"content": [{"type": "text", "text": "\n\n".join(block for block in blocks if block) + "\n"}]}


def md_the_first_number_of_a_sentence(r: random.Random, sections: list[dict]) -> None:
    r.choice([said for one in sections for said in one["said"] if not said[1]])[1].append(str(r.randrange(99)))


def md_one_more_number(r: random.Random, sections: list[dict]) -> None:
    values = r.choice([said for one in sections for said in one["said"] if said[1]])[1]
    values.insert(r.randrange(len(values) + 1), str(r.randrange(99)))


def md_another_number(r: random.Random, sections: list[dict]) -> None:
    values = r.choice([said for one in sections for said in one["said"] if said[1]])[1]
    values[r.randrange(len(values))] = "100"


def md_the_values_of_two_rows_swapped(r: random.Random, sections: list[dict]) -> None:
    rows, i, j, column = r.choice([(one["rows"], i, j, column) for one in sections for i in range(len(one["rows"])) for j in range(i) for column in range(len(one["columns"]))
                                   if one["rows"][i][column] != one["rows"][j][column] and one["rows"][i][:column] + one["rows"][i][column + 1:] != one["rows"][j][:column] + one["rows"][j][column + 1:]])
    rows[i][column], rows[j][column] = rows[j][column], rows[i][column]


def md_another_level_of_a_heading(r: random.Random, sections: list[dict]) -> None:
    r.choice(sections)["level"] = r.choice((1, 3, 4))


def md_an_item_without_a_label(r: random.Random, sections: list[dict]) -> None:
    items = r.choice(sections)["items"]
    items.insert(r.randrange(len(items) + 1), "New data")


def md_the_first_line_of_code(r: random.Random, sections: list[dict]) -> None:
    r.choice([lines for one in sections for lines in one["code"] if not lines]).append(code(r).split("\n")[0])


def md_one_more_line_of_code(r: random.Random, sections: list[dict]) -> None:
    lines = r.choice([lines for one in sections for lines in one["code"] if lines])
    lines.insert(r.randrange(len(lines) + 1), code(r).split("\n")[0])


def md_two_lines_of_code_swapped(r: random.Random, sections: list[dict]) -> None:
    lines = r.choice([lines for one in sections for lines in one["code"] if len(set(lines)) > 1])
    i, j = r.choice([(i, j) for i in range(len(lines)) for j in range(i) if lines[i] != lines[j]])
    lines[i], lines[j] = lines[j], lines[i]


def md_the_values_of_two_labels_swapped(r: random.Random, sections: list[dict]) -> None:
    one, a, two, b = r.choice([(one, a, two, b) for one in sections for two in sections for a in one["labels"] for b in two["labels"] if a != b and one["labels"][a] != two["labels"][b]])
    one["labels"][a], two["labels"][b] = two["labels"][b], one["labels"][a]


def md_a_sentence_in_an_old_section(r: random.Random, sections: list[dict]) -> None:
    r.choice(sections)["said"].append([r.choice(WORDS), [named(r)]])


def md_a_block_of_code_in_an_old_section(r: random.Random, sections: list[dict]) -> None:
    r.choice(sections)["code"].append(code(r).split("\n"))


def md_a_label_lost(r: random.Random, sections: list[dict]) -> None:
    labels = r.choice([one["labels"] for one in sections if one["labels"]])
    del labels[r.choice(list(labels))]


def md_a_new_label(r: random.Random, sections: list[dict]) -> None:
    one = r.choice(sections)
    items = [*one["labels"].items()]
    items.insert(r.randrange(len(items) + 1), (r.choice([name for name in (*LABELS, "Extra") if not any(name in other["labels"] for other in sections)]), named(r)))
    one["labels"] = dict(items)


def md_a_new_heading_with_text(r: random.Random, sections: list[dict]) -> None:
    new = section(r, "Notes")
    new["said"].append([r.choice(WORDS), [named(r)]])
    sections.insert(r.randrange(len(sections) + 1), new)


def md_a_new_column(r: random.Random, sections: list[dict]) -> None:
    one = r.choice([one for one in sections if one["columns"]])
    at = r.randrange(len(one["columns"]) + 1)
    one["columns"].insert(at, "Added")
    for row in one["rows"]:
        row.insert(at, f"n{r.randrange(9)}")


def md_a_sentence_reworded(r: random.Random, sections: list[dict]) -> None:
    said = r.choice([said for one in sections for said in one["said"]])
    said[0] = r.choice([words for words in (*WORDS, "In other words") if words != said[0]])


def md_other_values_of_those_that_change_places(r: random.Random, sections: list[dict]) -> None:
    next(one[BREATH] for one in sections if BREATH in one)["names"] = r.choice((["`X`", "`Y`"], ["`A`", "`Y`"], ["`Z`"], ["`A`", "`A`"]))


def md_other_lines_of_code_of_those_that_change_places(r: random.Random, sections: list[dict]) -> None:
    next(one[BREATH] for one in sections if BREATH in one)["code"] = r.choice((["gamma"], ["alpha", "gamma"], ["alpha", "beta", "gamma"]))


def md_another_block_in_place_of_one_that_is_not_always_there(r: random.Random, sections: list[dict]) -> None:
    next(one[BREATH] for one in sections if BREATH in one)["late"] = r.choice((["zzz"], ["delta", "zzz"], ["alpha", "beta"]))


def md_another_value_of_a_label_that_is_not_always_there(r: random.Random, sections: list[dict]) -> None:
    next(one[BREATH] for one in sections if BREATH in one)["label"] = r.choice(("no", "7"))


def md_an_item_more_next_to_one_that_is_another_each_time(r: random.Random, sections: list[dict]) -> None:
    next(one[BREATH] for one in sections if BREATH in one)["stamps"] = [f"stamp {r.randrange(9)}"]


def md_another_order_of_those_that_keep_it(r: random.Random, sections: list[dict]) -> None:
    next(one[BREATH] for one in sections if BREATH in one)["steps"] = r.choice((["one", "two", "four", "three"], ["three", "one", "two", "four"]))


def md_a_sentence_after_the_code_it_stood_before(r: random.Random, sections: list[dict]) -> None:
    next(one[BREATH] for one in sections if BREATH in one)["order"] = ["said", "late", "code"][::-1]


MD_TOLD = (md_the_first_number_of_a_sentence, md_one_more_number, md_another_number, md_the_values_of_two_rows_swapped, md_an_item_without_a_label, md_the_first_line_of_code, md_one_more_line_of_code, md_two_lines_of_code_swapped,
           md_the_values_of_two_labels_swapped, md_a_sentence_in_an_old_section, md_a_block_of_code_in_an_old_section, md_a_label_lost, md_another_level_of_a_heading)
MD_UNTOLD = (md_a_new_label, md_a_new_heading_with_text, md_a_new_column, md_a_sentence_reworded)
MD_KINDS = [(told, change, form) for told, kinds in ((True, MD_TOLD), (False, MD_UNTOLD)) for change in kinds for form in ALL
            if form != "page" or change is not md_the_values_of_two_rows_swapped]  # which rows a page holds is chance
MD_CASES = 20 * len(MD_KINDS)
MD_BREATHING = MD_KINDS + [(True, change, form) for change in (md_other_values_of_those_that_change_places, md_other_lines_of_code_of_those_that_change_places, md_another_block_in_place_of_one_that_is_not_always_there,
                                                               md_another_value_of_a_label_that_is_not_always_there, md_an_item_more_next_to_one_that_is_another_each_time) for form in ALL] + [
                                                                   (True, change, "") for change in (md_another_order_of_those_that_keep_it, md_a_sentence_after_the_code_it_stood_before) for _ in range(3)]
MD_SWAYING = {"stamps": [], "names": ["`A`", "`B`"], "code": ["alpha", "beta"], "late": ["delta"], "label": "yes", "steps": ["one", "two", "three", "four"], "order": ["said", "late", "code"]}


def md_breath(r: random.Random, sections: list[dict], n: int) -> list[dict]:
    """As breath(): in one section a sentence that names a time and a label only one of two turns has; in one of its own a table
    whose rows, a sentence whose values and a block whose lines change places, and a block only one of two turns has; in another
    one a sentence only one of two turns has, between a sentence and a block, and items of which two change places or one is
    another one each time."""
    sections = clone(sections)
    one = next(one for one in sections if BREATH in one)
    own, way = {**MD_SWAYING, **one.pop(BREATH)}, -1 if n else 1
    one["said"].insert(min(1, len(one["said"])), ["Took", [f"{r.random()}"]])
    if n:
        one["labels"]["Late"] = own["label"]
    blocks = {"title": one["title"], "bullets": False, "labels": {}, "said": [["Modules", own["names"][::way]]], "columns": ["Job", "State"], "rows": [["a", "x"], ["b", "y"]][::way],
              "code": [own["code"][::way], *[own["late"]] * n], "items": []}
    plain_ = {"bullets": False, "labels": {}, "said": [], "columns": [], "rows": [], "code": [], "items": []}
    parts = {"said": {"said": [["Read", ["`A`"]]]}, "late": {"said": [["Waited for", ["`B`"]]] * n}, "code": {"code": [["omega"]]}}
    steps = [{"one": "two", "two": "one"}.get(step, step) if n else step for step in own["steps"]]
    tail = [{**plain_, "title": "Steps"}, *({**plain_, "title": None, **parts[name]} for name in own["order"]), {**plain_, "title": None, "items": steps}, {**plain_, "title": "Stamps", "items": [f"{r.random()}", *own["stamps"]]}]
    return [part for section_ in sections for part in ((section_, {**blocks, "title": "Jobs"}, *tail) if section_ is one else (section_,))]


def markdown_case(seed: int, breathing: bool = False) -> dict:
    """As case(), of an answer in Markdown."""
    kinds = MD_BREATHING if breathing else MD_KINDS
    told, change, form = kinds[seed % len(kinds)]
    r = random.Random(seed)
    for _ in range(1000):
        old = document(r)
        if breathing:
            r.choice(old)[BREATH] = {}
        new = clone(old)
        try:
            change(r, new)
            if told and r.random() < 0.3:  # what is new next to a change does not hide it
                r.choice((md_a_new_label, md_a_new_heading_with_text))(r, new)
        except IndexError:
            continue
        if form == "unordered":
            for one in new:
                r.shuffle(one["rows"])
        case_ = {"told": told, "change": change.__name__, "form": form, "copied": False}
        if not breathing:
            return {**case_, "sides": [written(old), written(new)]}
        seen = [which for which in TURNS if 1 in which or change.__name__.count("not_always") == 0]  # what is not there is not another value
        return {**case_, "turns": [[written(md_breath(r, side, n)) for n in which] for side, which in zip((old, new, new), ((0, 1), r.choice(seen), r.choice(seen)))]}
    raise AssertionError(f"seed {seed}: no answer to change with {change.__name__}")


def turn(side: dict, form: str) -> dict:
    return {"tool": "t", "outcome": "ok", **Reader(known=frozenset({MINE})).read(side, form, frozenset({VARIES}))}


def attempts(turns: list[list[dict]], form: str) -> list[list[dict]]:
    """What scan.confirm() gets of two attempts: the changes of each."""
    old, *new = (compare.merge([turn(side, form) for side in sides]) for sides in turns)
    return [compare.answers(old, one)[0] for one in new]


def changes(sides: list[dict], form: str) -> list[dict]:
    old, new = (compare.merge([turn(side, form)] * 2) for side in sides)
    return compare.answers(old, new)[0]


class Mutations(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        gc.disable()  # no answer refers to itself, and looking for such ones takes a fifth of the time
        cls.addClassCleanup(gc.enable)

    def test_every_change_is_told_and_nothing_else(self) -> None:
        self.judge(case, CASES)

    def test_every_change_of_a_markdown_answer_is_told_and_nothing_else(self) -> None:
        self.judge(markdown_case, MD_CASES)

    def judge(self, make: Callable[[int], dict], cases: int) -> None:
        wrong: dict[tuple, list[int]] = {}
        count: Counter = Counter()
        for seed in range(cases):
            one = make(seed)
            kind = ("not told" if one["told"] else "told", one["change"], one["form"] or "normal", "with a copy" if one["copied"] else "without a copy")
            count[kind] += 1
            if bool(changes(one["sides"], one["form"])) != one["told"]:
                wrong.setdefault(kind, []).append(seed)
        self.assertEqual(wrong, {}, "\n" + "\n".join(f"{', '.join(kind)}: {len(seeds)} of {count[kind]}, seeds {seeds[:5]}" for kind, seeds in wrong.items()))

    def test_a_change_next_to_what_varies_is_told_and_what_varies_is_not(self) -> None:
        self.judge_breathing(case, len(BREATHING))

    def test_a_change_of_a_markdown_answer_next_to_what_varies_is_told_and_what_varies_is_not(self) -> None:
        self.judge_breathing(markdown_case, 3 * len(MD_BREATHING))

    def judge_breathing(self, make: Callable, cases: int) -> None:
        wrong = []
        for seed in range(cases):
            one = make(seed, breathing=True)
            first, again = ([(change["code"], change["mark"]) for change in attempt] for attempt in attempts(one["turns"], one["form"]))
            # A change is told by the same mark twice, for only that confirms it.
            if not [change for change in first if change in again and change[0] != "unstable"] if one["told"] else first or again:
                wrong.append(f"seed {seed}, {'not told' if one['told'] else 'told'}: {one['change']}, {one['form'] or 'normal'}: {first}, {again}")
        self.assertEqual(len(wrong), 0, f"of {cases}\n" + "\n".join(wrong))

    def test_a_mark_names_the_difference_and_not_the_run(self) -> None:
        for seed in range(180):
            r, form = random.Random(seed), ALL[seed % 3]
            old = answer(r)
            news = [copy.deepcopy(old), copy.deepcopy(old)]
            for new in news:
                (reorder if form == "" and seed % 2 else change_a_value)(r, new, form == "page")
            again = [copy.deepcopy(side) for side in (old, news[0])]
            for side in again:
                ids_of_another_run(r, side, False)
            if form == "unordered":
                again = [shuffled(r, side) for side in again]
            first, second, repeated = ([(c["code"], c["mark"]) for c in changes([{"structuredContent": a}, {"structuredContent": b}], form)]
                                       for a, b in ((old, news[0]), (old, news[1]), again))
            self.assertEqual(first, repeated, f"seed {seed}: the same difference in another run")
            if len({plain(new, form != "unordered", False, form == "page") for new in news}) > 1:
                self.assertNotEqual(first, second, f"seed {seed}: another difference")

    def test_a_mark_next_to_what_varies_names_the_difference_and_not_the_run(self) -> None:
        for change, form in itertools.product((a_value_more_next_to_one_that_is_another_each_time, another_value_in_quotes_after_an_apostrophe, md_an_item_more_next_to_one_that_is_another_each_time), ALL):
            for seed in range(6):
                r, markdown = random.Random(seed), change.__name__.startswith("md_")
                old = document(r) if markdown else breathing_answer(r)
                if markdown:
                    old[0][BREATH] = {}
                one, other = clone(old), clone(old)
                while one == other:
                    change(r, one, *(() if markdown else (False,)))
                    change(r, other, *(() if markdown else (False,)))
                said = lambda tree, n: written(md_breath(r, tree, n)) if markdown else {"structuredContent": breath(r, tree, n)}  # noqa: E731
                base, *news = (compare.merge([turn(said(tree, n), form) for n in (0, 1)]) for tree in (old, one, one, other))
                first, again, another = ({(c["code"], c["mark"]) for c in compare.answers(base, new)[0] if c["code"] != "unstable"} for new in news)
                with self.subTest(change=change.__name__, form=form, seed=seed):
                    self.assertEqual((len(first), first), (1, again), "the same difference in another run")
                    if form != "page" or change is not a_value_more_next_to_one_that_is_another_each_time:  # the rows of a page are only counted
                        self.assertNotEqual(first, another, "another difference")

    def test_an_answer_of_a_build_that_gives_two_is_no_change(self) -> None:
        for seed in range(180):
            r, form = random.Random(seed), ALL[seed % 3]
            one = answer(r)
            two = [shuffled(r, one), answer(r), copy.deepcopy(one)][seed // 3 % 3]
            if seed // 3 % 3 == 2:
                for change in (change_a_value, add_a_key):
                    change(r, two, False)
            a, b = (turn({"structuredContent": side}, form) for side in (one, two))
            both = compare.merge([a, b])
            for name, turns in (("the first", [a, a]), ("the second", [b, b]), ("both, the other way round", [b, a])):
                self.assertEqual(compare.answers(both, compare.merge(turns))[0], [], f"seed {seed}: {name}")
            told = [c["code"] for c in compare.answers(compare.merge([a, a]), both)[0]]
            self.assertIn(told, ([], ["unstable"]), f"seed {seed}: the baseline gave one answer")

    def test_a_markdown_answer_is_told_alike_in_another_run_and_of_a_build_that_gives_two(self) -> None:
        for seed in range(180):
            r, form = random.Random(seed), ALL[seed % 3]
            one, two = document(r), document(r)
            one[0]["labels"]["Id"] = "@"
            new = copy.deepcopy(one)
            md_a_sentence_in_an_old_section(r, new)

            def run(sections: list[dict]) -> dict:
                """The answer in a run of its own: with another made-up id and, where they have no order, the rows in another one."""
                sections = copy.deepcopy(sections)
                for part in sections if form == "unordered" else []:
                    r.shuffle(part["rows"])
                return json.loads(json.dumps(written(sections)).replace("@", new_id(r)))
            first, again = (changes([run(one), run(new)], form) for _ in range(2))
            self.assertEqual(([c["code"] for c in first], first), (["value-changed"], again), f"seed {seed}: the same difference in another run")
            if seed // 3 % 2:
                two = copy.deepcopy(one)
                for part in two:
                    r.shuffle(part["rows"])
                r.choice(two)["said"].append(["Took", [named(r)]])
            a, b = (turn(written(side), form) for side in (one, two))
            both = compare.merge([a, b])
            for name, turns in (("the first", [a, a]), ("the second", [b, b]), ("both, the other way round", [b, a])):
                self.assertEqual(compare.answers(both, compare.merge(turns))[0], [], f"seed {seed}: {name}")
            told = [c["code"] for c in compare.answers(compare.merge([a, a]), both)[0]]
            self.assertIn(told, ([], ["unstable"]), f"seed {seed}: the baseline gave one answer")


if __name__ == "__main__":
    unittest.main()
