"""An answer as a tree of digests, a place for each value. JSON is a tree as it is. Markdown is made one: sections by their
headings, and in a section its front matter, labels, bullets, sentences, tables and blocks of code.

A value stays in the record, row, sentence or section it belongs to. No place holds a position, so a row that moved is a
change of order and not a change of every row after it. Only digests leave this module: an observation is kept as a workflow
artifact, and an answer may quote paths, exception texts and the configuration.
"""

from __future__ import annotations

import base64
import hashlib
import json
import re

from .digest import digest
from .e2e import harness

# Fields that hold a sentence for a person. Only the values a sentence names are compared, not its words.
PROSE = frozenset({"error", "message", "hint", "note", "notes", "warning", "warnings", "description", "suggestion", "details", "nextStep"})
# The apostrophe in "can't" is no quote: neither a letter before it opens one nor a letter after it closes one.
TOKEN = re.compile(r"`([^`]+)`|\"([^\"]+)\"|«([^»]+)»|(?<!\w)'((?:[^']|(?<=\w)'(?=\w))+)'(?!\w)|([^\W\d]\w*(?:\.\w+)+)|((?<![\w.])[-+]?(?:\d+(?:\.\d+)*|\.\d+)(?:[eE][-+]?\d+)?)")
JAVA = re.compile(r"\b[A-Z]\w*(?:Exception|Error)\b")
LABEL = re.compile(r"\*\*([^*\n]+?):?\*\*:?")
BULLET = re.compile(r"\s*([-*+]|\d+[.)])\s+(.*)")
# The places in a section of what has no name of its own: sentences, blocks of code, bullets without a label and rows without
# columns. A new one is no new field but another value of its section.
SENTENCE, CODE, ITEM, ROWS = UNNAMED = ("sentence", "code", "item", "rows")
TABLE = "table"
QUOTED = json.encoder.encode_basestring_ascii  # what json.dumps() makes of a text
UUID = re.compile(r"\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b", re.I)
def unpiped(line: str) -> list[str]:
    """The cells of a table row that leaves out its outer pipes; none for a heading, list item or quote, or a line with no pipe."""
    text = line.strip()
    if text.startswith(("#", ">")) or re.match(r"(?:[-*+]|\d+[.)])\s", text) or not re.search(r"(?<!\\)\|", text):
        return []
    return harness.split_markdown_row(("" if text.startswith("|") else "| ") + text + ("" if re.search(r"(?<!\\)\|$", text) else " |"))


RULE = re.compile(r"\s*\|?(?:\s*:?-{3,}:?\s*\|)*\s*:?-{3,}:?\s*\|?\s*$")


class Reader:
    """Takes answers apart. `replace` lists the texts that differ between two runs by design and what stands for them.

    known: the ids the fixture itself holds. Any other id was made up by EDT on import and is a new one in every run."""

    def __init__(self, replace: list[tuple[str, str]] = (), known: frozenset[str] = frozenset()):
        self.replace, self.known = [(old, new) for old, new in replace if old], known

    def read(self, result: dict, form: str = "", varies: frozenset[str] = frozenset()) -> dict:
        """{"facts": [[place, tree], ...], "json": tree, "wording": digest} of a tools/call result. `form` is of the probe:

        prose      documentation: its headings and the first column of its tables are compared, its text is not
        unordered  EDT gives the rows in another order in every run: whole rows are compared, their order is not
        page       a part of such a list: which rows it holds is chance, so only their number and columns are compared

        varies: keys and columns made of something of this very run, such as an absolute path: only their presence is compared."""
        self.facts: list[list] = []
        self.words: list[str] = []
        self.texts: list = []
        self.said = False  # whether there is anything but sentences that name no value
        self.prose, self.form, self.varies = form == "prose", form, varies
        structured = result.get("structuredContent")
        members = [] if structured is None else [["json", self.node(structured)]]
        self.said = bool(members)
        for item in result.get("content") or []:
            self.content(item, structured)
        if self.words and not self.said and not self.prose:  # one sentence is all of the answer: then it is what the answer says
            self.fact("sentence", self.words[0])
        if result.get("isError"):  # a client tells a failure by this flag, whatever the payload says
            self.fact("isError", "true")
        return {"facts": self.facts, "json": ["object", members + ([["text", ["list", self.texts]]] if self.texts else [])],
                "wording": digest(" ".join(sorted(re.findall(r"\w+", " ".join(self.words)))))}

    def scrub(self, text: str) -> str:
        for old, new in self.replace:
            text = text.replace(old, new)
        if "-" not in text:
            return text
        return UUID.sub(lambda m: m[0] if m[0].lower() in self.known else "<new id>", text)

    def fact(self, place: str, value: str) -> None:
        self.said = True
        self.facts.append([place, self.plain(value)])

    def plain(self, text: str) -> list:
        return ["value", digest(self.scrub(text))]

    def content(self, item: object, structured: object) -> None:
        if not isinstance(item, dict):
            return self.fact("content", str(type(item)))
        resource = item.get("resource") if isinstance(item.get("resource"), dict) else {}
        blob = item.get("data") or resource.get("blob")
        if blob:
            try:
                blob = hashlib.sha256(base64.b64decode(blob, validate=True)).hexdigest()
            except (ValueError, TypeError):
                blob = "not base64"
            self.fact("blob", blob)
            return self.fact("blob.type", str(item.get("mimeType") or resource.get("mimeType")))
        if resource:
            self.fact("resource.uri", str(resource.get("uri")))
            self.fact("resource.type", str(resource.get("mimeType")))
        text = item.get("text") or resource.get("text")
        if not isinstance(text, str):
            return self.fact("content", str(item.get("type")))
        parsed = self.parsed(text)
        if parsed is None:
            if text.strip():
                self.facts.append(["markdown", self.markdown(text)])
            return None
        self.said = True
        copied = structured is not None and self.exact(parsed) == self.exact(structured)
        self.texts.append(["value", digest("a copy of structuredContent")] if copied else self.node(parsed))  # a copy says nothing new, but one that stops being a copy counts
        return None

    @staticmethod
    def parsed(text: str) -> object:
        if text.lstrip()[:1] not in ("{", "["):
            return None
        try:
            return json.loads(text)
        except ValueError:
            return None

    def exact(self, value: object) -> str:
        """JSON as it was sent: nothing scrubbed, nothing left out, true is not 1. A text copy and its structuredContent are of
        one answer, so what differs from run to run is the same in both. Only the order an unordered answer has not is no
        difference."""
        if self.form == "unordered":
            if isinstance(value, dict):
                return "{" + ",".join(sorted(f"{json.dumps(key)}:{self.exact(member)}" for key, member in value.items())) + "}"
            if isinstance(value, list):
                return "[" + ",".join(sorted(map(self.exact, value))) + "]"
        return json.dumps(value, sort_keys=True)

    def rows(self, members: list) -> list:
        return ["set", sorted(members)] if self.form == "unordered" else ["page" if self.form == "page" else "list", members]

    def parts(self, items: list) -> list:
        return ["heap" if self.form in ("unordered", "page") else "parts", items]

    def node(self, value: object, key: str = "") -> list:
        """A JSON value as a tree of [shape, what it holds]. The shapes:

        value   the digest of a scalar
        object  [digest of the name, tree] pairs: two names that read alike once they are scrubbed stay two
        list    trees in their order
        set     the same in an unordered answer: the order says nothing
        page    the same in a page: only the number of the rows and their columns are compared
        text    the tree of a text of more than one line; compared whole, for a line more is no new field

        and of Markdown:

        said    a sentence, one value: [digest of the words, [[what, digest], ...], the digests of the values it names]
        code    a block of code, one value: the digests of its lines
        table   [the object of its columns, its rows, an object each]
        parts   [place, tree] pairs, in the order of the text: an answer of sections, a section of what stands in it
        heap    the same in an answer without an order"""
        if isinstance(value, dict):  # the order of keys says nothing
            return ["object", sorted([digest(self.scrub(name)), self.node("" if name in self.varies else member, name)] for name, member in value.items())]
        if isinstance(value, list):
            return self.rows([self.node(member, key) for member in value])
        if isinstance(value, str) and key in PROSE:
            return self.sentence(value)
        if isinstance(value, str) and "\n" in value:
            return ["text", self.markdown(value, inside=True)]
        # As JSON, so the type is part of it: true, 1, "true" and "1" all differ.
        return ["value", digest(QUOTED(self.scrub(value)) if isinstance(value, str) else json.dumps(value))]

    def sentence(self, text: str, *more: list[str]) -> list:
        """The words are for information, and they tell one sentence from another. The values it names are compared."""
        text = self.scrub(text)
        self.words.append(text)
        if self.prose:
            return ["said", "", [], []]
        named = [digest(next(g for g in match.groups() if g is not None)) for match in TOKEN.finditer(text)]
        java = " ".join(JAVA.findall(text))
        self.said = self.said or bool(named or java)
        return ["said", digest(" ".join(re.findall(r"\w+", TOKEN.sub(" ", text)))), [*more, ["!", digest(java)]], named]

    def markdown(self, text: str, inside: bool = False) -> list:
        """The tree of a Markdown text. inside: of one inside JSON, where a word is a value, but not in documentation."""
        lines = text.replace("\r\n", "\n").split("\n")
        self.inside, words, at = inside, self.words, 0
        self.words = [] if inside and not self.prose else words
        self.items: list = []
        sections = [[digest("top"), self.items]]  # there also where nothing stands above the first heading
        if lines[0] == "---" and "---" in lines[1:]:
            at = lines.index("---", 1) + 1
            for line in lines[1:at - 1]:
                key, colon, value = line.partition(":")
                self.item(f"/front/{key.strip()}" if colon else ITEM, self.plain(value.strip() if colon else line))
        table, fence, code = None, "", []
        for n in range(at, len(lines) + 1):
            line = lines[n] if n < len(lines) else ""
            mark = re.match(r"\s*(`{3,}|~{3,})", line)
            if fence:
                if n < len(lines) and not (mark and line.strip() == fence):
                    code.append(digest(self.scrub(line)))
                    continue
                if not self.prose:
                    self.item(CODE, ["code", code])
                fence, code = "", []
                continue
            cells = harness.split_markdown_row(line)
            if cells and not re.search(r"(?<!\\)\|\s*$", line):  # a row may leave out its last pipe only
                cells = unpiped(line)
            if not cells and not mark:  # a table may leave out its outer pipes
                if table is not None:
                    cells = unpiped(line) if table[0] else []  # under titles a row may leave out its pipes
                elif n + 1 < len(lines) and RULE.match(lines[n + 1]) and len(unpiped(lines[n + 1])) == len(unpiped(line)) > 0:
                    cells = unpiped(line)
            if table is not None and not cells:
                self.table(*table)
                table = None
            if mark:
                fence = mark[1]
                code = [digest(self.scrub("language " + line.strip()[len(fence):].strip()))]
            elif cells and table is None:
                titled = n + 1 < len(lines) and RULE.match(lines[n + 1]) is not None
                table = (cells if titled else [], [] if titled else [cells])
                head = n
            elif cells:
                if not (n == head + 1 and RULE.match(line)):  # only the row under the titles is their delimiter
                    table[1].append(cells)
            elif re.match(r"#| {1,3}#{1,6}(?:\s|$)", line):  # a heading may be indented by up to three spaces
                line = line.lstrip(" ")
                title = line.lstrip("#").strip()
                self.items = []
                sections.append([digest("#" + re.sub(r"[0-9]+", "", self.scrub(title))), self.items])
                self.item("#", self.plain(f"{len(line) - len(line.lstrip('#'))} {title}"))
            elif line.strip():
                self.line(line)
        self.words = words
        return self.parts([[place, self.parts(items)] for place, items in sections])

    def item(self, place: str, tree: list) -> None:
        self.said = self.said or place != SENTENCE
        self.items.append([place if place in (*UNNAMED, TABLE) else digest(place), tree])

    def table(self, titles: list[str], rows: list[list[str]]) -> None:
        """A row is an object, a member for each cell. The columns are there also where no row follows."""
        def name(i: int) -> str:
            again = titles[:i].count(titles[i]) if i < len(titles) else 0
            return digest(f"{titles[i]}|{again}" if i < len(titles) else str(i))
        if self.prose:
            self.words += [self.scrub(cell) for cells in rows for cell in cells[1:]]
            rows = [cells[:1] for cells in rows]
        held = self.rows([["object", sorted([name(i), self.plain("" if i < len(titles) and titles[i] in self.varies else cell)] for i, cell in enumerate(cells))] for cells in rows])
        self.item(TABLE if titles else ROWS, ["table", ["object", sorted([name(i), self.plain("")] for i in range(len(titles)))], held])

    def line(self, line: str) -> None:
        bullet = BULLET.match(line)
        labels = list(LABEL.finditer(line))
        if self.prose:
            self.words.append(self.scrub(line.strip()))
            return
        if not (bullet or labels):
            return self.told(line.strip(), 0)
        depth = len(line.expandtabs(4)) - len(line.expandtabs(4).lstrip()) if bullet else 0  # an indented item is part of the one above: how deep it is counts
        if not labels:
            # The marker counts: a list that starts at 5 is not one that starts at 1.
            return self.item(ITEM, self.plain(f"{depth} {'-' if bullet[1] in '-*+' else bullet[1]} {bullet[2].strip()}"))
        lead = line[:labels[0].start()].strip(" -*+\t")
        if lead:
            self.told(lead, depth)
        for i, label in enumerate(labels):
            end = labels[i + 1].start() if i + 1 < len(labels) else len(line)
            value = line[label.end():end].strip(" \t")  # a colon of the value is part of it
            self.item(f"/{depth}/{self.scrub(label[1])}", self.plain(value if label[0].rstrip("*").endswith(":") else value.removeprefix(":").lstrip(" \t")))
        return None

    def told(self, text: str, depth: int) -> None:
        more = ([["depth", digest(str(depth))]] if depth else []) + ([["words", digest(self.scrub(text))]] if self.inside else [])
        self.item(SENTENCE, self.sentence(text, *more))
