"""Compares two observations. Nothing here knows what a right answer is: only what the baseline answered."""

from __future__ import annotations

import functools
import json
import re
import zlib
from collections import Counter
from collections.abc import Callable, Collection, Iterator, Sequence

from .answer import TABLE, UNNAMED
from .digest import digest
from .publish import NAME

JSON_TYPES = {"object", "array", "string", "number", "integer", "boolean", "null"}
NUMERIC = {"maximum": -1, "maxLength": -1, "maxItems": -1, "exclusiveMaximum": -1, "minimum": 1, "minLength": 1, "minItems": 1, "exclusiveMinimum": 1}
TEXTS = ("description", "title", "examples", "$comment", "$id", "$schema")


# ─────────────────────────────── the contract ──────────────────────────────

SUBSCHEMAS = {"items", "prefixItems", "allOf", "anyOf", "oneOf", "not", "if", "then", "else", "contains", "propertyNames",
              "additionalProperties", "properties", "$defs", "definitions", "patternProperties", "dependentSchemas"}


def sealed(tools: dict[str, dict]) -> dict[str, dict]:
    """tools/list cut down to what is compared: names, types and limits as they are, every text and value as a digest.

    The observation of a master build is kept as an artifact, so it holds nothing a server may have put into a text."""
    keep = lambda name: name if NAME.fullmatch(name) else digest(name)  # noqa: E731

    def setwise(value: object) -> object:
        """A schema kept whole without its texts, with its enums and lists of types, which promise sets, in one order."""
        if isinstance(value, list):
            return [setwise(m) for m in value]
        if not isinstance(value, dict):
            return value
        return {k: sorted(json.dumps(m, sort_keys=True) for m in v) if k in ("enum", "type") and isinstance(v, list) else
                {n: setwise(s) for n, s in v.items()} if k in ("properties", "$defs", "definitions", "patternProperties", "dependentSchemas") and isinstance(v, dict) else
                setwise(v) if k in SUBSCHEMAS else v for k, v in value.items() if k not in TEXTS}

    def schema(value: object) -> object:
        if not isinstance(value, dict):
            return value if isinstance(value, bool) or value is None else digest(json.dumps(setwise(value), sort_keys=True))
        out: dict = {}
        for key, member in value.items():
            if key == "properties" and isinstance(member, dict):
                out[key] = {keep(name): schema(s) for name, s in member.items()}
            elif key == "required" and isinstance(member, list):
                out[key] = [keep(str(name)) for name in member]
            elif key in ("items", "additionalProperties"):
                out[key] = schema(member)
            elif key in ("anyOf", "oneOf") and isinstance(member, list):
                out[key] = [schema(m) for m in member]
            elif key == "type":
                out[key] = [t for t in (member if isinstance(member, list) else [member]) if t in JSON_TYPES]
            elif key == "enum" and isinstance(member, list):
                out[key] = [digest(json.dumps(m, sort_keys=True)) for m in member]
            elif isinstance(member, (int, float)) and key in NUMERIC:
                out[key] = member
            else:
                out[keep(key)] = digest(json.dumps(setwise({key: member})[key] if key in SUBSCHEMAS else member, sort_keys=True))
        return out
    return {keep(name): {"description": digest(str(t.get("description"))), "inputSchema": schema(t.get("inputSchema") or {}),
                         "outputSchema": schema(t.get("outputSchema")),
                         "annotations": {keep(k): v if isinstance(v, bool) else digest(str(v)) for k, v in (t.get("annotations") or {}).items()}}
            for name, t in tools.items()}


def types(schema: dict) -> set[str]:
    """The JSON types a schema takes; empty when it does not say."""
    own = schema.get("type")
    found = set(own if isinstance(own, list) else [own] if own else [])
    for key in ("anyOf", "oneOf"):
        for member in schema.get(key) or []:
            found |= types(member) if isinstance(member, dict) else set()
    return found | ({"integer"} if "number" in found else set())


def narrowed(old: dict, new: dict) -> list[str]:
    """What the old schema of a value took and the new one refuses: reason codes."""
    out = []
    was, now = types(old), types(new)
    if now and (not was or was - now):
        out.append("type-removed")
    if "enum" in new:
        if "enum" not in old:
            out.append("enum-introduced")
        elif any(value not in new["enum"] for value in old["enum"]):
            out.append("enum-value-removed")
    for key, sign in NUMERIC.items():
        if key in new and (key not in old or (new[key] - old[key]) * sign > 0):
            out.append("limit-tightened")
            break
    if "pattern" in new and new["pattern"] != old.get("pattern"):
        out.append("pattern-changed")
    if "default" in old and new.get("default") != old["default"]:
        out.append("default-changed")
    if new.get("additionalProperties") is False and old.get("additionalProperties") is not False:
        out.append("unknown-fields-refused")
    if isinstance(old.get("items"), dict) and isinstance(new.get("items"), dict):
        out += [c for c in narrowed(old["items"], new["items"]) if c not in out]
    was, now = old.get("properties") or {}, new.get("properties") or {}
    if set(was) - set(now):
        out.append("field-removed")
    if set(new.get("required") or []) - set(old.get("required") or []):
        out.append("field-became-required")
    for name in was.keys() & now.keys():
        out += [c for c in narrowed(was[name], now[name]) if c not in out]
    return out


def bare(schema: object) -> object:
    """A schema without its texts."""
    if isinstance(schema, dict):
        return {k: {n: bare(m) for n, m in v.items()} if k == "properties" and isinstance(v, dict) else bare(v) for k, v in schema.items() if k not in TEXTS}
    return [bare(m) for m in schema] if isinstance(schema, list) else schema


def contract(old: dict[str, dict], new: dict[str, dict]) -> tuple[list[dict], Counter]:
    """(changes a client of the old build can notice, how much was added or reworded).

    `mark` is a digest of what the new build has at that place: only the same change in another attempt confirms it."""
    changes, more = [], Counter()

    def add(tool: str, code: str, parameter: str = "", now: object = None) -> None:
        mark = digest(json.dumps([code, now], sort_keys=True))
        changes.append({"tool": tool, "code": code, **({"parameter": parameter} if parameter else {}), "mark": mark})
    for tool, was in old.items():
        now = new.get(tool)
        if now is None:
            add(tool, "tool-removed")
            continue
        a, b = was.get("inputSchema") or {}, now.get("inputSchema") or {}
        had, has = a.get("properties") or {}, b.get("properties") or {}
        for name in had.keys() - has.keys():
            add(tool, "parameter-removed", name)
        required = set(b.get("required") or [])
        for name in has.keys() - had.keys():
            if name in required:
                add(tool, "required-parameter-added", name, has[name])
            else:
                more["parameters_added"] += 1
        for name in had.keys() & has.keys():
            if name in required - set(a.get("required") or []):
                add(tool, "parameter-became-required", name)
            for code in narrowed(had[name], has[name]):
                add(tool, code, name, has[name])
        top = lambda s: {k: v for k, v in s.items() if k not in ("properties", "required")}  # noqa: E731
        for code in narrowed(top(a), top(b)):
            add(tool, code, now=top(b))
        if canonical(was.get("outputSchema")) != canonical(now.get("outputSchema")):
            if was.get("outputSchema") is None:
                more["output_schemas_added"] += 1
            elif now.get("outputSchema") is None:
                add(tool, "output-schema-removed")
            elif lost_output(was["outputSchema"], now["outputSchema"]):
                add(tool, "output-schema-changed", now=canonical(now["outputSchema"]))
            else:
                more["output_fields_added"] += 1
        hints = lambda t: {k: v for k, v in (t.get("annotations") or {}).items() if k != "title"}  # noqa: E731
        if hints(was) != hints(now):
            add(tool, "annotations-changed", now=hints(now))
        before, after = texts(was), texts(now)
        if any(after.get(place, text) != text for place, text in before.items()):
            more["descriptions_changed"] += 1
    more["tools_added"] += len(new.keys() - old.keys())
    return changes, more


def lost_output(old: object, new: object) -> bool:
    """Whether an answer schema promises less than it did, or something else. Fields that only came on top do not count."""
    if not isinstance(old, dict) or not isinstance(new, dict):
        return canonical(old) != canonical(new)
    keys = (bare(old).keys() | bare(new).keys()) - {"properties", "required", "items", "additionalProperties"}  # type: ignore[union-attr]
    if any(canonical(old).get(k) != canonical(new).get(k) for k in keys):  # type: ignore[union-attr]
        return True
    if set(old.get("required") or []) - set(new.get("required") or []):
        return True
    was, now = old.get("properties") or {}, new.get("properties") or {}
    if any(name not in now or lost_output(was[name], now[name]) for name in was):
        return True
    return "items" in old and ("items" not in new or lost_output(old["items"], new["items"]))


def canonical(schema: object) -> object:
    """A schema without its texts, where an enum or a list of types, which promise a set, are in one order."""
    schema = bare(schema)
    if isinstance(schema, list):
        return [canonical(m) for m in schema]
    if not isinstance(schema, dict):
        return schema
    return {k: sorted(json.dumps(m, sort_keys=True) for m in v) if k in ("enum", "type") and isinstance(v, list) else
            {n: canonical(m) for n, m in v.items()} if k == "properties" and isinstance(v, dict) else canonical(v) for k, v in schema.items()}


def texts(schema: object, place: str = "") -> dict[str, object]:
    """The texts of a schema by their place."""
    found: dict[str, object] = {}
    for key, member in schema.items() if isinstance(schema, dict) else enumerate(schema) if isinstance(schema, list) else ():
        if key in TEXTS and not place.endswith("/properties"):  # a field may be called "description" too
            found[f"{place}/{key}"] = member
        else:
            found |= texts(member, f"{place}/{key}")
    return found


# ─────────────────────────────── the answers ───────────────────────────────

# An answer is a tree of tuples (shape, what it holds). answer.Reader.node() tells the shapes; frozen() makes these of them:
#
#   value   (digest,)
#   said    (words, pairs, values): the words tell one sentence from another and are not compared; values is a list
#   code    (lines,): a list
#   object  (members,): sorted (key, tree) pairs
#   list    (rows, crossed, spare, again), and set: the same without an order
#   page    (columns,): an object of the columns, and of the number of the rows at ""
#   text    (tree,)
#   table   (columns, rows)
#   parts   (runs, order, again): a list or a set of the trees at each place, the places as they follow each other
#
# both() makes one tree of the two answers a build gave to one call. What they do not repeat is marked where it stands and
# nowhere else, so that a neighbour, another row or another table is compared as ever:
#
#   any     another value each time, or another number of them in a sentence; in the pairs of a sentence "*" stands for one
#   maybe   (tree,): a member of an object only one of them had; in a list such a row is `spare`
#   again   where the rows of a list or the parts of a text stand in the other answer, if they changed places: two of them
#           keep an order if both answers do
#   crossed values that changed rows: an object of the places in a row for each row, for the rows no longer tell them. What
#           changed rows together stays together
#
# The order of a text is that of the parts both answers hold.

ANY, NONE = ("any",), ("list", (), (), (), ())
MOST = 100  # rows left without an equal one: more are not weighed each against each


def frozen(tree: Sequence) -> tuple:
    """A tree of Reader as it is compared. Rows without an order are put in one, to be told the same way in every attempt."""
    kind, held = tree[0], tree[1]
    if kind == "value":
        return kind, held
    if kind == "said":
        return kind, held, tuple(map(tuple, tree[2])), scalars(tree[3])
    if kind == "code":
        return kind, scalars(held)
    if kind == "object":
        return kind, tuple(sorted([(key, ("value", member[1]) if member[0] == "value" else frozen(member)) for key, member in held]))
    if kind == "text":
        return kind, frozen(held)
    if kind == "table":
        return kind, frozen(held), frozen(tree[2])
    if kind in ("parts", "heap"):
        runs: dict[str, list] = {}
        for place, member in held:
            runs.setdefault(place, []).append(frozen(member))
        order = tuple(place for place, _ in held) if kind == "parts" else ()
        return "parts", tuple((place, listed(run, bool(order))) for place, run in sorted(runs.items())), order, ()
    rows = [frozen(member) for member in held]
    if kind == "page":  # what is in a column is chance, and so is whether it is a list or a text
        columns = {place.partition(" ")[0].rstrip("[]") for row in rows for place, _ in leaves(row, "")}
        return kind, tuple(sorted({"": ("value", str(len(rows))), **{column: ("value", "") for column in columns if column}}.items()))
    return listed(rows, kind == "list")


def scalars(digests: Sequence[str]) -> tuple:
    return listed([("value", one) for one in digests], True)


def listed(rows: Sequence[tuple], ordered: bool, crossed: Sequence[tuple] = (), spare: Sequence[tuple] = (), again: tuple = ()) -> tuple:
    return "list" if ordered else "set", tuple(rows if ordered else sorted(rows)), tuple(sorted(crossed)), tuple(sorted(spare)), again


def thawed(tree: object) -> object:
    """A tree that was kept as JSON."""
    return tuple(map(thawed, tree)) if isinstance(tree, list) else tree


def seat(tree: tuple, place: str) -> str:
    """The place a value is told at. A list and a text have one of their own, so that one never passes for a scalar."""
    return place + "[]" if tree[0] in ("said", "code", "list", "set", "page", "text") else place


def members(tree: tuple, place: str) -> Iterator[tuple[str, tuple]]:
    """(place, tree) of all that stands right in a tree."""
    kind, at = tree[0], seat(tree, place)
    if kind in ("object", "page"):
        yield from ((f"{at}{'.' if kind == 'object' else ''}{key}", member) for key, member in tree[1])
    elif kind in ("list", "set"):
        yield from ((at, row) for row in tree[1])
    elif kind == "text":
        yield at + " ", tree[1]
    elif kind == "table":
        yield from ((place + ".columns", tree[1]), (place, tree[2]))
    elif kind == "parts":
        yield from ((f"{at}/{key}", run) for key, run in tree[1])


def own(tree: tuple, place: str) -> Iterator[tuple[str, str]]:
    """(place, value) of what a tree tells before anything that stands in it."""
    kind, at = tree[0], seat(tree, place)
    if kind == "value":
        yield at, tree[1]
    elif kind in ("said", "code", "text"):
        yield at, kind
        yield from ((f"{at} {what}", said) for what, said in (tree[2] if kind == "said" else ()) if said != "*")
        yield from ((f"{at} ~", row[1]) for row in (tree[-1][1] if kind != "text" and tree[-1] != ANY else ()) if row != ANY)
    elif kind == "object":
        yield at, "{}"
    elif kind in ("list", "set") and not tree[3]:
        yield at, str(len(tree[1]))


def leaves(tree: tuple, place: str) -> list[tuple[str, str]]:
    """(place, value) of all a tree surely holds, its own place first. The rows of a list share one place."""
    return [(place + at, value) for at, value in within(tree)]


@functools.lru_cache(maxsize=1 << 12)
def within(tree: tuple) -> tuple[tuple[str, str], ...]:
    inside = [leaf for step, member in members(tree, "") for leaf in leaves(member, step)]
    crossed: Counter = Counter()
    if tree[0] in ("list", "set") and tree[2]:  # what changed rows is still known of all of them together
        crossed = Counter(("[]" + where, value[1]) for row in tree[2] for where, value in row[1]) - Counter(inside)
    return (*own(tree, ""), *inside, *crossed.elements())


def holes(tree: tuple, place: str) -> list[str]:
    """The places of a tree at which one build gives more than one answer."""
    return [place + at for at in open_in(tree)]


@functools.lru_cache(maxsize=1 << 12)
def open_in(tree: tuple) -> tuple[str, ...]:
    kind, at, mine = tree[0], seat(tree, ""), ()
    if kind == "value":
        return ()
    if kind in ("any", "maybe"):
        return (at,)
    if kind in ("said", "code"):
        mine = tuple(f"{at} {what}" for what, said in (tree[2] if kind == "said" else ()) if said == "*")
        if tree[-1] == ANY or tree[-1][3]:
            return (*mine, at + " ")
        return (*mine, *(at + " ~" for row in tree[-1][1] if row == ANY), *[at + " order"] * bool(tree[-1][4]))
    if kind in ("list", "set") and tree[3]:
        mine = (at + " rows",)
    elif kind == "parts" and any(arranged(tree[2], order) != tree[2] for order in tree[3]):
        mine = (at + " order",)
    return (*mine, *(hole for step, member in members(tree, "") for hole in holes(member, step)))


@functools.lru_cache(maxsize=1 << 12)
def both(one: tuple, two: tuple) -> tuple:
    """The tree of what two answers of one build have in common."""
    kind = one[0]
    if one == two:
        return one
    if "maybe" in (kind, two[0]):
        return "maybe", both(*(side[1] if side[0] == "maybe" else side for side in (one, two)))
    if kind != two[0] and {kind, two[0]} != {"list", "set"} or kind in ("value", "any"):
        return ANY
    if kind == "said":
        was, now = dict(one[2]), dict(two[2])
        as_many = ANY not in (one[3], two[3]) and len(one[3][1]) == len(two[3][1])
        return (kind, one[1] if one[1] == two[1] else "", tuple((what, was[what] if was.get(what) == now.get(what) else "*") for what in sorted(was.keys() | now.keys())),
                both(one[3], two[3]) if as_many else ANY)
    if kind == "code":
        return kind, both(one[1], two[1])
    if kind in ("object", "page"):
        out, was, now = [], grouped(one), grouped(two)
        for key in was.keys() | now.keys():
            olds, news = was.get(key, []), now.get(key, [])
            pairs = paired(olds, news)
            out += [(key, both(olds[i], news[j])) for i, j in pairs]
            out += [(key, once if once[0] == "maybe" else ("maybe", once)) for once in [*unused(olds, {i for i, _ in pairs}), *unused(news, {j for _, j in pairs})]]
        return kind, tuple(sorted(out))
    if kind == "text":
        return kind, both(one[1], two[1])
    if kind == "table":
        return kind, both(one[1], two[1]), both(one[2], two[2])
    if kind == "parts":
        was, now = dict(one[1]), dict(two[1])
        runs = {place: (was.get(place, NONE), now.get(place, NONE)) for place in sorted(was.keys() | now.keys())}
        pairs = same_parts(one, two, {place: shared(*pair) for place, pair in runs.items()})
        return kind, tuple((place, both(*pair)) for place, pair in runs.items()), tuple(one[2][i] for i, _ in pairs), other_places(one, two, pairs)
    return repeated(one, two)


@functools.lru_cache(maxsize=1 << 12)
def shared(one: tuple, two: tuple) -> tuple[tuple[int, int], ...]:
    """The rows two lists have in common, as pairs of their positions, matched so that the most is left to compare."""
    olds, news, ordered = one[1], two[1], one[0] == two[0] == "list"
    pairs = [(i, i) for i in range(len(olds))]
    straight = ordered and len(olds) == len(news)
    if not straight or any(a != b for a, b in zip(olds, news)):
        found = paired(olds, news)
        total = lambda pairs: sum(alike(olds[i], news[j]) for i, j in pairs)  # noqa: E731
        if not straight or total(found) > total(pairs):
            pairs = found
    return tuple(pairs)


def repeated(one: tuple, two: tuple) -> tuple:
    """both() of two lists."""
    olds, news, pairs, ordered = one[1], two[1], shared(one, two), one[0] == two[0] == "list"
    rows = [both(olds[i], news[j]) for i, j in pairs]
    spare = [*unused(olds, {i for i, _ in pairs}), *unused(news, {j for _, j in pairs}), *one[3], *two[3]]
    return listed(rows, ordered, exchanging(one, two, rows), spare, other_places(one, two, pairs) if ordered else ())


def exchanging(one: tuple, two: tuple, rows: Sequence[tuple]) -> list[tuple]:
    """The values that changed rows between two lists, of which both() leaves `rows`: an object of those that stand in one row
    both times."""
    olds, news, pairs = one[1], two[1], shared(one, two)
    apart, crossed = [(i, j) for i, j in pairs if olds[i] != news[j]], {}
    if len(apart) > 1:
        was, now, left = spread([olds[i] for i, _ in pairs]), spread([news[j] for _, j in pairs]), spread(rows)
        crossed = {where: values & now[where] for where, values in was.items() if where in now and values & now[where] != left.get(where)}
    if crossed:  # not those that changed places in their own row
        single = [(spread([olds[i]]), spread([news[j]])) for i, j in apart]
        crossed = {where: values for where, values in crossed.items() if values and any(a.get(where) != b.get(where) for a, b in single)}
    before = [member for row in (*one[2], *two[2]) for member in row[1] if member[0] not in crossed]
    for where, value in before:
        crossed.setdefault(where, Counter())[value[1]] += 1
    if not crossed:
        return []
    a, b = (together(side, crossed.keys()) for side in (one, two))
    held = [[member for member in both(a[i], b[j])[1] if member[1][0] == "value"] for i, j in paired(a, b)]
    for where, values in crossed.items():
        alone = values - Counter(value[1] for row in held for at, value in row if at == where)
        held += [[(where, ("value", value))] for value in alone.elements()]
    return [("object", tuple(row)) for row in held if row]


def orders(tree: tuple) -> tuple:
    """Where each row of a list or each part of a text stands, in each answer of the build."""
    return range(len(tree[1 if tree[0] != "parts" else 2])), *tree[-1]


def ranks(places: Sequence[int]) -> tuple[int, ...]:
    rank = {place: n for n, place in enumerate(sorted(places))}
    return tuple(rank[place] for place in places)


def arranged(rows_: Sequence, order: Sequence[int]) -> tuple:
    """The rows as they stand in another answer."""
    return tuple(rows_[n] for n in sorted(range(len(rows_)), key=order.__getitem__))


def other_places(one: tuple, two: tuple, pairs: Sequence[tuple[int, int]]) -> tuple:
    """What `again` is of two answers, of whose rows or parts `pairs` are the same."""
    found = {ranks([order[pair[n]] for pair in pairs]) for n, side in enumerate((one, two)) for order in orders(side)}
    return tuple(sorted(found - {tuple(range(len(pairs)))}))


def same_parts(old: tuple, new: tuple, same: dict[str, Sequence[tuple[int, int]]]) -> list[tuple[int, int]]:
    """Where in the order of two texts the parts stand that are the same: `same` has the pairs of their numbers at each place."""
    where: tuple[dict, dict] = {}, {}
    for side, at in zip((old, new), where):
        for n, place in enumerate(side[2]):
            at.setdefault(place, []).append(n)
    return sorted((where[0][place][i], where[1][place][j]) for place, pairs in same.items() if place in where[0] and place in where[1] for i, j in pairs)


def together(tree: tuple, places: Collection[str]) -> list[tuple]:
    """What the rows of a list hold at some places in them, an object for each row. Where values changed rows, a row that
    has another one each time may hold any of them."""
    crossed = {where for row in tree[2] for where, _ in row[1]}
    if crossed.issuperset(places):
        held = [[member for member in row[1] if member[0] in places] for row in tree[2]]
    else:
        held = [[*((where, ("value", value)) for where, value in leaves(row, "") if where in places), *((hole, ANY) for hole in holes(row, "") if hole in places and hole in crossed)] for row in tree[1]]
    return [("object", tuple(sorted(row))) for row in held if row]


def unused(side: Sequence[tuple], used: set[int]) -> list[tuple]:
    return [row for n, row in enumerate(side) if n not in used]


def spread(rows: Sequence[tuple]) -> dict[str, Counter]:
    """All values of the rows of a list by their place in a row."""
    out: dict[str, Counter] = {}
    for row in rows:
        for where, value in leaves(row, ""):
            out.setdefault(where, Counter())[value] += 1
    return out


@functools.lru_cache(maxsize=1 << 12)
def size(tree: tuple, place: str = "") -> int:
    """How much of a tree is known. Where two ways to match rows leave as much, the places decide, the same way in every run."""
    if tree[0] == "maybe":
        return size(tree[1], place) // 2
    mine = sum(1000 + zlib.crc32(at.encode()) % 100 for at, _ in own(tree, place)) + 1000 * (tree[0] == "said" and tree[1] != "")
    return mine + sum(size(member, step) for step, member in members(tree, place))


def alike(old: tuple, new: tuple) -> int:
    """How much two rows have in common. A sentence is first of all the one with the same words, then a row is one that holds it."""
    return size(both(old, new)) + 10 ** 7 * (old[0] == new[0] == "said" and old[1] == new[1] != "") + 10 ** 6 * holds(old, new)


def paired(olds: Sequence[tuple], news: Sequence[tuple], once: Sequence[tuple] = (), late: Sequence[tuple] = ()) -> list[tuple[int, int]]:
    """Pairs (i, j) of an old row with a new one, as many as the shorter list has rows: equal ones, and of the others those
    that have the most in common, all pairs together (the assignment problem, by shortest augmenting paths). `once` follow
    the old rows and `late` the new ones: they get only what these leave."""
    if len(olds) == len(news) == 1 and not once and not late:
        return [(0, 0)]
    first, olds, others = len(olds), [*olds, *once], [*news, *late]
    where: dict[tuple, list[int]] = {}
    for j in reversed(range(len(others))):
        where.setdefault(others[j], []).append(j)
    same = [(i, where[row].pop()) for i, row in enumerate(olds) if where.get(row)]
    a, b = sorted(set(range(len(olds))) - {i for i, _ in same}), sorted(set(range(len(others))) - {j for _, j in same})
    worth = lambda i, j: alike(olds[i], others[j]) + 10 ** 8 * ((i < first) + (j < len(news)))  # noqa: E731
    if max(len(a), len(b)) > MOST:
        return sorted(same + nearest(olds, others, a, b))
    return sorted(same + (assigned(a, b, worth) if len(a) <= len(b) else [(i, j) for j, i in assigned(b, a, lambda j, i: worth(i, j))]))


def nearest(olds: Sequence[tuple], news: Sequence[tuple], a: list[int], b: list[int]) -> list[tuple[int, int]]:
    """Pairs of long lists: each row in its turn takes the free one with most of what few rows have. The rest go in their order."""
    where: dict[tuple, list[int]] = {}
    for j in b:
        for leaf in set(within(news[j])):
            where.setdefault(leaf, []).append(j)
    free, pairs = dict.fromkeys(b), {}
    for i in a:
        shared = Counter(j for leaf in set(within(olds[i])) if len(where.get(leaf, ())) <= MOST for j in where.get(leaf, ()) if j in free)
        if shared:
            pairs[i] = min(shared, key=lambda j: (-shared[j], j))
            del free[pairs[i]]
    return [*pairs.items(), *zip((i for i in a if i not in pairs), free)]


def assigned(a: list[int], b: list[int], worth: Callable[[int, int], int]) -> list[tuple[int, int]]:
    """Each of `a` with one of `b`, which is not shorter, for the most worth together."""
    cost = [[-worth(i, j) for j in b] for i in a]
    lead, pull, taken = [0] * len(a), [0] * (len(b) + 1), [-1] * (len(b) + 1)  # the last column is where a row starts from
    for start in range(len(a)):
        taken[-1], at, done = start, len(b), set()
        least: list[float] = [float("inf")] * len(b)
        back = [len(b)] * len(b)
        while taken[at] >= 0:
            done.add(at)
            row = taken[at]
            for j in range(len(b)):
                if j not in done:
                    reach = cost[row][j] - lead[row] - pull[j]
                    if reach < least[j]:
                        least[j], back[j] = reach, at
            step, following = min((least[j], j) for j in range(len(b)) if j not in done)
            for j in done:
                lead[taken[j]] += step
                pull[j] -= step
            for j in range(len(b)):
                if j not in done:
                    least[j] -= step
            at = following
        while at != len(b):
            taken[at] = taken[back[at]]
            at = back[at]
    return [(a[i], b[j]) for j, i in enumerate(taken[:-1]) if i >= 0]


def compared(old: tuple, new: tuple, place: str = "") -> Iterator[tuple[str, str, object]]:
    """All that tells the tree `new` from `old`, as (what, place, value). Nothing but "field" means that `new` holds all that
    `old` held.

    field     a key, column, label or heading only the new one has, at any depth
    gone      one the new one has not
    lost      a value that is not there any more, or a row no row of the new one holds
    added     the value there now, or a row on top
    order     the same rows, values of a sentence, lines or parts in another order
    unstable  the old build gave one answer here, the new one gives two

    In a list that keeps its order the place tells the position: the same change in another row is another one."""
    kind = old[0]
    if old == new or old == ANY:
        return
    if kind == "maybe":
        yield from compared(old[1], new[1] if new[0] == "maybe" else new, place)
    elif new == ANY:
        yield "unstable", place, ""
    elif new[0] == "maybe":
        yield "unstable", place, ""
        yield from compared(old, new[1], place)
    elif {kind, new[0]} <= {"list", "set"}:
        yield from rows(old, new, place)
    elif kind != new[0] or kind == "value":
        yield from exchanged(old, new, place)
    elif kind in ("said", "code"):
        yield from as_one(old, new, place)
    elif kind in ("object", "page"):
        yield from keys(old, new, place)
    elif kind == "text":  # compared whole
        yield from (("added" if what == "field" else what, at, value) for what, at, value in compared(old[1], new[1], place + "[] "))
    elif kind == "table":
        yield from table(old, new, place)
    else:
        yield from parts(old, new, place)


def exchanged(old: tuple, new: tuple, place: str) -> Iterator[tuple[str, str, object]]:
    """Another value. Of a tree in another shape the shape is told: what stands in it has nothing to be compared with, and some of it may be chance."""
    yield "lost", seat(old, place), old
    yield "added", seat(new, place), new if old[0] == new[0] or new[0] == "value" else new[0]


def came(tree: tuple, place: str) -> Iterator[tuple[str, str, object]]:
    """A field only the new answer has. That a table has columns is none besides them."""
    yield from (("field", *leaf) for leaf in leaves(tree, place) if not leaf[0].endswith(".columns"))
    yield from (("unstable", at, "") for at in holes(tree, place))


def went(tree: tuple, place: str) -> Iterator[tuple[str, str, object]]:
    """A field only the old answer had. One of its two answers may have been without it."""
    if tree[0] != "maybe":
        yield from (("gone", *leaf) for leaf in leaves(tree, place) or [(place, "")])


def as_one(old: tuple, new: tuple, place: str) -> Iterator[tuple[str, str, object]]:
    """Of a sentence or a block of code. All that changed in it is one value, but not what one build does not repeat."""
    at, was, now = place + "[]", {}, {}
    if old[0] == "said":
        was, now = dict(old[2]), dict(new[2])
    found = [] if ANY in (old[-1], new[-1]) else [*rows(old[-1], new[-1], at, one_place=True)]
    yield from [("unstable", at, "")] if new[-1] == ANY != old[-1] else []
    yield from (("unstable", f"{at} {what}", "") for what, said in now.items() if said == "*" != was.get(what))
    other = [(what, now.get(what)) for what in sorted(was.keys() | now.keys()) if was.get(what) != now.get(what) and "*" not in (was.get(what), now.get(what))]
    if other or any(what in ("lost", "added") for what, _, _ in found):
        yield "lost", at, old
        yield "added", at, [other, sorted((difference for difference in found if difference[0] in ("lost", "added")), key=json.dumps)] if open_in(old) else new
    yield from (difference for difference in found if difference[0] in ("order", "unstable"))


def keys(old: tuple, new: tuple, place: str) -> Iterator[tuple[str, str, object]]:
    """Of an object."""
    was, now = grouped(old), grouped(new)
    names = {key: f"{place}.{key}" if old[0] == "object" else f"{place}[]{key}" for key in was.keys() | now.keys()}
    for key, at in sorted(names.items()):
        olds, news = was.get(key, []), now.get(key, [])
        if len(olds) > 1 or len(news) > 1:  # names that read alike: only their values tell them apart
            sure, once = ([[member[1] if optional else member for member in side if (member[0] == "maybe") == optional] for side in (olds, news)] for optional in (False, True))
            pairs, olds, news, late = matched(*sure, once[1])
            yield from [("unstable", at, "")] * bool(late)
            yield from (difference for pair in pairs for difference in compared(*pair, at))
            for member in once[0]:
                news = without(news, next((other for other in news if holds(member, other)), None))
        for pair in zip(olds, news):
            yield from compared(*pair, at)
        yield from (difference for member in olds[len(news):] for difference in went(member, at))
        yield from (difference for member in news[len(olds):] for difference in came(member, at))


def table(old: tuple, new: tuple, place: str) -> Iterator[tuple[str, str, object]]:
    found = [*compared(old[1], new[1], place + ".columns"), *compared(old[2], new[2], place)]
    changed = [difference for difference in found if difference[0] in ("lost", "added")]
    if (changed and settled(old[2]) and settled(new[2]) and not any(what in ("gone", "unstable") for what, _, _ in found)
            and all(certain(row) for row in (*old[2][1], *new[2][1]))):  # a cell only one answer has is not in `spread`
        was, now = spread(old[2][1]), spread(new[2][1])
        if all(values == now.get(where) for where, values in was.items()):  # cells changed places, as whole rows do
            found = [difference for difference in found if difference not in changed] + [("order", place + "[]", changed)]
    yield from found


def certain(tree: tuple) -> bool:
    """Whether all of a tree is in both answers of its build."""
    return tree[0] != "maybe" and all(certain(member) for _, member in members(tree, ""))


def parts(old: tuple, new: tuple, place: str) -> Iterator[tuple[str, str, object]]:
    """Of a Markdown text or one of its sections."""
    was, now = dict(old[1]), dict(new[1])
    for key in sorted(was.keys() | now.keys()):
        at, run, other = f"{place}/{key}", was.get(key), now.get(key)
        if run is None and key in UNNAMED:
            run = (other[0], (), (), (), ())
        if run is None:
            yield from [("field", at, "")] if key != TABLE else (d for row in other[1] for d in came(row, at))
            yield from (("unstable", hole, "") for row in other[1] for hole in holes(row, at) if key != TABLE)
            yield from [("unstable", at + "[]", "")] if other[3] else []
        elif other is None:
            yield from (difference for row in run[1] for difference in went(row, at))
        else:
            yield from rows(run, other, at, one_place=True)
    pairs = same_parts(old, new, {key: standing(was[key], now[key]) for key in was.keys() & now.keys()})
    if not old[3] and not new[3]:
        a, b = [old[2][i] for i, _ in pairs], [new[2][j] for _, j in sorted(pairs, key=lambda pair: pair[1])]
        yield from [("order", place, b)] if a != b else []
        return
    # Of two at one place it is told there.
    moved, loose = ([(old[2][i], i, old[2][k], k) for i, k in found if old[2][i] != old[2][k]] for found in other_way(old, new, pairs))
    yield from [("order", place, moved)] if moved else []
    yield from [("unstable", place + " order", "")] if loose else []


def standing(old: tuple, new: tuple) -> list[tuple[int, int]]:
    """The positions of what stands at one place of a text in both builds, each time."""
    olds, news = old[1], new[1]
    if len(olds) == len(news) and not any((*old[3:], *new[3:])):
        return [(i, i) for i in range(len(olds))]
    found = [(olds[i], news[j]) for i, j in paired(olds, news, old[3], new[3]) if i < len(olds) and j < len(news)]
    return positions(old, new, [pair for pair in found if holds(*pair)])


def settled(tree: tuple) -> bool:
    """Whether a list is the same rows in the same order in both answers, but for values in them that change in place."""
    return tree[0] == "list" and not tree[2] and not tree[4]


def rows(old: tuple, new: tuple, place: str, one_place: bool = False) -> Iterator[tuple[str, str, object]]:
    """Of two lists. one_place: they are what stands at one place of a text, such as the sentences of a section."""
    inner, olds, news, ordered = place + "[]", list(old[1]), list(new[1]), old[0] == new[0] == "list"
    partly, moved, late, pairs = bool(old[4] or new[4]), False, [], []  # partly: only some rows keep an order
    if ordered and not partly and not old[3] and not new[3] and (len(olds) == len(news) or not one_place):
        found = [difference for i, pair in enumerate(zip(olds, news)) for difference in compared(*pair, f"{place}[{i}]")]
        if len(olds) == len(news) and any(what not in ("field", "unstable") for what, _, _ in found):
            if one_place:
                pairs = [(olds[i], news[j]) for i, j in paired(olds, news)]
                moved = all(holds(*pair, True) for pair in pairs)
            else:
                pairs, homeless, _, _ = matched(olds, news, steadily=True)
                moved = not homeless
        if moved:
            olds, news = [], []
        else:
            yield from found
            pairs, olds, news = [], olds[len(news):], news[len(olds):]
    elif one_place:
        found, rows_, others = paired(olds, news, old[3], new[3]), [*olds, *old[3]], [*news, *new[3]]
        steady = [(i, j) for i, j in found if i < len(olds) and j < len(news)]
        pairs, late = [(olds[i], news[j]) for i, j in steady], [i for i, j in found if i < len(olds) and j >= len(news)]
        moved = ordered and (partly or [j for _, j in steady] != sorted(j for _, j in steady)) and in_order(old, new) is None and not left_in_order(old, new)
        # What the old build gave in one of its two answers may be there, and nothing else in its place.
        again = {j: (rows_[i], others[j]) for i, j in found if i >= len(olds) and holds(rows_[i], others[j])}
        yield from (difference for pair in again.values() for difference in compared(*pair, inner))
        olds, news = unused(olds, {i for i, _ in found}), unused(others if old[3] else news, {j for i, j in found if i < len(olds) or j in again})
    else:
        pairs = in_order(old, new) if ordered else None
        if pairs is not None:
            olds, news = [], list((Counter(news) - Counter(other for _, other in pairs)).elements())
        else:
            pairs, olds, news, late = matched(olds, news, new[3])
            moved = ordered and not olds and not late
    if ordered and partly:
        turned, loose = other_way(old, new, positions(old, new, pairs))
        if turned and moved:
            yield "order", inner, sorted((old[1][i], old[1][k]) for i, k in turned)
        if loose:
            yield "unstable", inner + " order", ""
    elif moved:  # told by the old rows: what the new ones do not repeat says nothing of their order
        stood = {}
        for row, other in pairs:
            stood.setdefault(other, []).append(row)
        yield "order", inner, [stood[row].pop(0) for row in new[1] if stood.get(row)]
    if late or new[3] and not old[3]:  # there in one of the two answers of the new build
        yield "unstable", inner, ""
    yield from (difference for pair in pairs for difference in compared(*pair, inner))
    for once in old[3] if not one_place else ():  # there in one of the two answers of the old build
        news = without(news, next((row for row in news if holds(once, row)), None))
    if not one_place and olds and news and (open_in(old) or open_in(new)):  # told by what differs, not by whole rows: they hold what is chance
        found = paired(olds, news)
        yield from (difference for i, j in found for difference in compared(olds[i], news[j], inner))
        olds, news = unused(olds, {i for i, _ in found}), unused(news, {j for _, j in found})
    if old[3] and not one_place:  # the old build gave more rows or fewer: another number of them is no change
        news = []
    if one_place and place.endswith("/" + TABLE):  # a table of columns the section had not
        names = {key for row in (*old[1], *old[3]) if row[0] == TABLE for key, _ in row[1][1]}
        fresh = [row for row in news if row[0] == TABLE and not names & {key for key, _ in row[1][1]}]
        yield from (difference for row in fresh for difference in came(row, place))
        news = [row for row in news if row not in fresh]
    yield from (("lost", inner, row) for row in olds)
    # Of a row on top all is told but what no two rows repeat. A row that is another one each time says nothing of this one.
    chance = tuple({hole for row in old[1] if row != ANY for hole in holes(row, "")})
    yield from (("added", inner, sorted(leaf for leaf in leaves(row, "") if not leaf[0].startswith(chance)) if chance else row) for row in news)
    here = {inner} | {at for row in new[1] for at, _ in leaves(row, inner)}
    yield from (("gone", *leaf) for row in olds for leaf in leaves(row, inner) if leaf[0] not in here)
    exact = True
    for where in sorted({where for row in old[2] for where, _ in row[1]}):
        (known, others), (there, room) = in_all(old, where), in_all(new, where)
        less = known - there
        exact = exact and not less
        if 0 < sum(less.values()) <= room:
            yield "unstable", inner + where, ""
        elif less:  # next to values that differ from turn to turn it is chance which of them are gone: how many is not
            yield "lost", inner + where, sum(less.values()) - room if room else sorted(less.elements())
            yield from (("added", inner + where, value) for value in sorted((there - known).elements()) if not others)
    joint = [row for row in old[2] if len(row[1]) > 1]
    if joint and exact:  # all are there: whether they stand together as before
        known = {member for row in joint for member in row[1]}
        pairs, gone, there, _ = matched(joint, together(new, {where for where, _ in known}))
        yield from (difference for pair in pairs for difference in compared(*pair, inner))
        yield from (("lost", inner, row) for row in gone)
        yield from (("added", inner, row) for row in there if gone and len(row[1]) > 1 and known.issuperset(row[1]))


def in_all(tree: tuple, where: str) -> tuple[Counter, int]:
    """The values at a place in the rows of a list, in whatever row, and how many more there are that no two answers repeat."""
    steady = spread(tree[1]).get(where, Counter())
    known, open_ = Counter(value[1] for row in tree[2] for at, value in row[1] if at == where) | steady, Counter(hole for row in tree[1] for hole in holes(row, ""))
    if any(where != hole and where.startswith(hole) for hole in open_):
        return known, sum(known.values())
    return known, max(0, open_[where] - sum((known - steady).values()))


def left_in_order(old: tuple, new: tuple) -> bool:
    """Whether the new rows are some of the old ones, in an order the old build gave: of two equal rows either may be the one that is gone."""
    for olds in turns(old):
        left = iter(olds)
        if all(any(holds(row, other) for row in left) for other in new[1]):
            return True
    return False


def in_order(old: tuple, new: tuple) -> list[tuple] | None:
    """Pairs of each old row with a new one that holds it, in an order both builds gave. None if there is none or not enough rows."""
    return next((pairs for olds in turns(old) for news in turns(new) if (pairs := followed(olds, news)) is not None), None)


def turns(tree: tuple) -> Iterator[list[tuple]]:
    """The rows of a list in each order the build gave them."""
    for order in orders(tree):
        yield [row for _, row in sorted(zip(order, tree[1]), key=lambda pair: pair[0])]


def followed(olds: Sequence[tuple], news: Sequence[tuple]) -> list[tuple] | None:
    """Pairs of each old row with a new one that holds it, in the same order. None if there are not enough."""
    left, pairs = iter(news), []
    for row in olds:  # the first row that holds it leaves the most for the next ones
        pairs += next(([(row, other)] for other in left if holds(row, other)), [])
    return pairs if len(pairs) == len(olds) else None


def positions(old: tuple, new: tuple, pairs: Sequence[tuple]) -> list[tuple[int, int]]:
    """Where the rows of these pairs stand in two lists. Of equal rows the first is the one that stands first."""
    where: tuple[dict, dict] = {}, {}
    for side, at in zip((old, new), where):
        for n, row in enumerate(side[1]):
            at.setdefault(row, []).append(n)
    theirs: dict[tuple, list[int]] = {}
    for row, other in sorted(pairs, key=lambda pair: where[0][pair[0]][0]):
        theirs.setdefault(row, []).append(where[1][other].pop(0))
    return sorted(pair for row, at in theirs.items() for pair in zip(where[0][row], sorted(at)))


def other_way(old: tuple, new: tuple, pairs: Sequence[tuple[int, int]]) -> tuple[list[tuple[int, int]], list[tuple[int, int]]]:
    """Two by two, of the rows or parts that stand at `pairs` in both builds, by where they stand in the old one: those that
    keep an order in either build, but not the same one, as (first, second), and those only the old build keeps in order."""
    was, now = ([ranks([order[pair[n]] for pair in pairs]) for order in orders(side)] for n, side in enumerate((old, new)))
    astray = [n for n in range(len(pairs)) if any(order[n] != n for order in (*was, *now))]
    moved, loose = [], []
    for n in range(astray[0], astray[-1]) if astray else ():
        for m in range(n + 1, astray[-1] + 1):
            before, after = ({order[n] < order[m] for order in side} for side in (was, now))
            if len(before) == 1 and before != after:
                (moved if len(after) == 1 else loose).append((pairs[n][0], pairs[m][0]) if True in before else (pairs[m][0], pairs[n][0]))
    return moved, loose


def without(rows_: list[tuple], row: tuple | None) -> list[tuple]:
    return rows_[:rows_.index(row)] + rows_[rows_.index(row) + 1:] if row in rows_ else rows_


def anywhere(place: str) -> str:
    """The place without the positions compared() tells."""
    return re.sub(r"\[\d+]", "[]", place)


def grouped(tree: tuple) -> dict[str, list]:
    """The members of an object by their key."""
    out: dict[str, list] = {}
    for key, member in tree[1]:
        out.setdefault(key, []).append(member)
    return out


@functools.lru_cache(maxsize=1 << 12)
def holds(old: tuple, new: tuple, steadily: bool = False) -> bool:
    """Whether the tree `new` is `old` with new fields at most. Where one build gives two answers there is nothing to tell,
    unless `steadily`: then what the old one gave twice the new one must give twice too."""
    return all(what == "field" or what == "unstable" and not steadily for what, _, _ in compared(old, new))


def matched(olds: Sequence[tuple], news: Sequence[tuple], late: Sequence[tuple] = (), steadily: bool = False) -> tuple[list[tuple], list, list, list]:
    """(pairs, the old rows left, the new ones left, the old rows found in `late` only): each old row with a new one of its
    own that holds it, in as many pairs as there can be, if possible, or only, with one that holds it steadily.

    A greedy choice may take the row another one needed, so they are found by augmenting paths. Equal rows without a mark are
    left out first: what holds the one holds the other too, so no pair is lost."""
    same = Counter(olds) & Counter(row for row in news if not open_in(row))
    equal = [(row, row) for row in same.elements()]
    olds, news = list((Counter(olds) - same).elements()), list((Counter(news) - same).elements())
    owner: dict[int, int] = {}
    place: dict[int, int] = {}
    fits: list[list[int]] = [[] for _ in olds]
    index: dict[tuple, set[int]] = {}
    loose = set()
    for j, new in enumerate([*news, *late]):
        if new[0] != "object" or open_in(new):
            loose.add(j)
        else:
            for member in new[1]:
                index.setdefault(member, set()).add(j)

    def likely(old: tuple) -> list[int]:
        """The rows with each scalar this one has. The others need not be looked at."""
        sure = [index.get(member, set()) for member in old[1] if member[1][0] == "value"] if old[0] == "object" else []
        return sorted(loose.union(set.intersection(*sure))) if sure else list(range(len(news) + len(late)))
    near = [likely(old) for old in olds]
    for others, first, strictly in ((news, 0, True), (news, 0, False), (late, len(news), False)):
        if len(place) == len(olds) or not others or steadily and not strictly:
            continue
        fits = [(fit if others is late else []) + [j for j in js if 0 <= j - first < len(others) and holds(old, others[j - first], strictly)] for fit, js, old in zip(fits, near, olds)]
        for start in range(len(olds)):
            reached, queue = {}, [start] if start not in place else []
            for i in queue:
                for j in fits[i]:
                    if j not in reached:
                        reached[j] = i
                        if j in owner:
                            queue.append(owner[j])
                        else:  # a free one: everybody on the way to it moves over by one
                            at: int | None = j
                            while at is not None:
                                owner[at], place[reached[at]], at = reached[at], at, place.get(reached[at])
                            queue.clear()
                            break
    return ([*equal, *((olds[i], news[j]) for i, j in sorted(place.items()) if j < len(news))], [old for i, old in enumerate(olds) if i not in place],
            [new for j, new in enumerate(news) if j not in owner], [olds[i] for i, j in sorted(place.items()) if j >= len(news)])


def whole(facts: list, json_: list) -> tuple:
    """The tree of an answer: its texts and its JSON."""
    return "object", (("facts", frozen(["parts", [[place, value if isinstance(value, list) else ["value", value]] for place, value in facts]])), ("json", frozen(json_)))


def merge(turns: list[dict]) -> dict:
    """The two answers of one build to one probe as one: what repeats is compared, the rest is marked where it stands."""
    first = turns[0]
    said = [(t.get("facts", []), t.get("json", ["object", []])) for t in turns]
    trees = [whole(*held) for held in said if held != said[0] or held is said[0]]
    tree = dict(functools.reduce(both, sorted(trees, key=json.dumps) if trees[1:] else trees)[1])  # which turn came first says nothing
    return {"tool": first["tool"], "outcome": first["outcome"] if len({t["outcome"] for t in turns}) == 1 else "unstable",
            "facts": tree["facts"][1], "order": tree["facts"][2:], "json": tree["json"],
            "wording": first.get("wording", ""), "wrote": any(t.get("wrote") for t in turns), "log": sorted({m for t in turns for m in t.get("log", [])})}


def answers(old: dict, new: dict) -> tuple[list[dict], Counter]:
    """What of the old build's answer the new one lost or changed. `mark` names the exact difference: only the same one confirms it."""
    changes, more = [], Counter()

    def add(code: str, lost: list = (), added: list = ()) -> None:
        changes.append({"code": code, "lost": len(lost), "added": len(added), "mark": digest(json.dumps([code, sorted(lost), sorted(added)]))})
    if old["outcome"] != new["outcome"]:
        add({"ok": "now-answers", "refused": "now-refused"}.get(new["outcome"], new["outcome"]))
    else:
        was, now = (("object", (("facts", ("parts", thawed(side["facts"]), *thawed(side["order"]))), ("json", thawed(side["json"])))) for side in (old, new))
        told: dict[str, list] = {what: [] for what in ("field", "gone", "lost", "added", "order", "unstable")}
        for what, place, value in compared(was, now):
            told[what].append((place, digest(json.dumps(value))))
        open_ = {place for side in (was, now) for place in holes(side, "")}
        more["unstable_places"] += len(open_)
        more["fields_added"] += len({anywhere(place) for place, _ in told["field"]})
        if told["unstable"]:  # the baseline gave one answer twice, this build gives two
            add("unstable", [], sorted({anywhere(place) for place, _ in told["unstable"]}))
        if told["gone"]:
            add("part-missing", told["gone"])
        if told["lost"] or told["added"]:
            add("value-changed", told["lost"], told["added"])
        if told["order"]:
            add("order-changed", [], told["order"])
        if not changes and not open_ and old["wording"] != new["wording"]:
            more["texts_reworded"] += 1
    if new["wrote"] and not old["wrote"]:
        add("project-files-changed")
    for message in new["log"]:
        if message not in old["log"]:
            changes.append({"code": "error-logged", "lost": 0, "added": 1, "mark": message})
    return changes, more


BLANK = merge([{"tool": "", "outcome": ""}])
