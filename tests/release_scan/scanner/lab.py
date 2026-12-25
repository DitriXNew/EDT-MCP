"""Calls to the running EDT and recording of check results."""

from __future__ import annotations

import fnmatch
import json
import re
import threading
from typing import Any

from .client import Answer, Client
from .names import adapt
from .units import READS

AREAS = {"tool": "Tool", "param": "Parameter", "answer": "Answer content", "index": "Answer freshness", "contract": "Protocol", "source": "Source code", "edit": "Writing to the project"}
# Where a tool takes its data from. This is the last column in the report.
SOURCES = {
    "Metadata model": "Configuration objects in EDT memory (BM), read from .mdo files", "Forms and templates": "Form.form, Template.mxlx, Template.txt, pictures", "BSL modules": "Module texts and their parsing in EDT",
    "Reference index": "Eclipse index: where an object or a method is used", "EDT checks": "Error markers, rules and their settings", "Platform catalog": "Platform types, methods and functions inside EDT",
    "DCS schemas": "Template.dcs and dynamic lists", "Project files": "Project folder on disk: writing and reading .mdo, .bsl, XML", "Git": "Project repository and version comparison", "Workspace": "Project list, jobs, dialogs, EDT settings",
    "Semantic index": "Search for methods by meaning and by words", "Logs and measurements": "Event log, technological log, performance measurements", "Infobase": "Applications, launch, debugging: the 1C platform is required",
}
# The temp-folder patterns are anchored on the left: a long answer without spaces would otherwise be searched from every character.
NOISE = [(re.compile(r'(?<![^\s"`(])[^\s"`(]*release-scan-\w+[/\\]+ws-files'), "scan"), (re.compile(r'(?<![^\s"`(])[^\s"`(]*release-scan-\w+[/\\]+ws-home'), "~"), (re.compile(r'(?<![^\s"`(])[^\s"`(]*release-scan-\w+[/\\]+ws\b'), "<workspace>"),
         (re.compile(r"\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b"), "<uuid>"), (re.compile(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d[.\dZ+:]*"), "<time>"), (re.compile(r"(elapsed|durationMs|startedAtMs|elapsedMs|timestampMs)\W+[\d.]+( s)?"), r"\1 <…>"),
         (re.compile(r"cmp-[\w-]+"), "<comparison>"), (re.compile(r'"(breakpointId|nodeId)": \d+'), r'"\1": <…>'), (re.compile(r"\b(contentHash|hash)\W+[0-9a-f]{12,}"), r"\1 <…>")]


def norm(text: str) -> str:
    for rx, to in NOISE:
        text = rx.sub(to, text)
    return text


class Lab:
    def __init__(self, client: Client, known: list[dict[str, Any]], pages: dict[str, Any] | None = None):
        self.c, self.known = client, known
        self.root = ""  # full path of the scan folder for releases where allowed folders have no names yet
        self.schema: dict[str, dict] = {}
        for n, t in client.tools.items():
            s = t.get("inputSchema", {})
            self.schema[n] = {"description": t.get("description") or "", "params": s.get("properties", {}), "required": s.get("required", []), "write": not (t.get("annotations") or {}).get("readOnlyHint")}
        self.checks: list[dict[str, Any]] = []
        self.calls: dict[str, Answer] = {}
        self.count = 0
        self.used: dict[tuple[str, str], int] = {}
        self.snap: dict[str, dict[str, Any]] = {}
        self.lock = threading.Lock()
        self.unflagged: list[tuple[str, dict, Answer]] = []
        self.crashes: list[tuple[str, dict, Answer]] = []
        self.silent: list[tuple[str, dict, Answer]] = []

    def has(self, tool: str, param: str | None = None) -> bool:
        return tool in self.schema and (param is None or param in self.params(tool))

    def params(self, tool: str) -> dict[str, Any]:
        return self.schema[tool]["params"]

    def call(self, tool: str, args: dict[str, Any] | None = None, keep: bool = False, again: bool = False, timeout: float = 90, follow: bool = True) -> Answer:
        """Call a tool. Identical reading calls are not repeated unless again is set."""
        args = args or {}
        key = f"{tool} {json.dumps(args, ensure_ascii=False, sort_keys=True)}"
        if key in self.calls and not again:
            return self.calls[key]
        sent = adapt(tool, args, self.params(tool) if tool in self.schema else {})
        if self.root:
            sent = json.loads(re.sub(r'"scan(?=[/"])', lambda _: json.dumps(self.root, ensure_ascii=False)[:-1], json.dumps(sent, ensure_ascii=False)))
        a = self.c.call(tool, sent, timeout, follow)
        if self.root:
            a.text = a.text.replace(self.root, "scan")
        a.tool, a.args = tool, sent  # type: ignore[attr-defined]
        with self.lock:
            self.calls[key] = a
            self.count += 1
            if keep:
                self.snap[key] = {"tool": tool, "args": args, "answer": norm(a.t if a.data is None or not a.text.startswith("OK - ") else json.dumps(a.data, ensure_ascii=False, sort_keys=True, indent=1))[:6000],
                                  "fields": None if a.error or a.silent else shape(a)}
            if not a.error:
                for p in sent:
                    self.used[tool, p] = self.used.get((tool, p), 0) + 1
            if a.silent:
                self.silent.append((tool, sent, a))
            if not a.error and (re.match(r"\s*success: false", a.text) or a.d.get("success") is False):
                self.unflagged.append((tool, sent, a))
            if a.error and re.search(r"NullPointer|ClassCast|IllegalState|java\.lang\.|Cannot invoke|must be of type 'class|Internal error", a.text):
                self.crashes.append((tool, sent, a))
        return a

    def add(self, cid: str, title: str, ok: bool | None, *, tool: str | None = None, param: str | None = None, area: str = "answer", sev: str = "major", cause: str = "", call: Any = None, expected: str = "",
            actual: str = "", note: str = "", table: str | None = None, at: str | None = None) -> bool | None:
        rec: dict[str, Any] = {"id": cid, "title": title, "status": "skip" if ok is None else "pass" if ok else "fail", "tool": tool, "param": param, "area": area, "sev": sev, "cause": cause or cid}
        for k, v in (("table", table or (READS.get(tool or "") or [None])[0]), ("at", at), ("note", note)):
            if v:
                rec[k] = v
        if isinstance(call, Answer):
            rec["call"] = {"tool": call.tool, "args": call.args}  # type: ignore[attr-defined]
            actual = actual or short(call)
        elif call:
            rec["call"] = call
        if ok is not True:
            rec["expected"], rec["actual"] = expected, actual[:1800]
            for k in self.known:
                if any(fnmatch.fnmatchcase(cid, p) for p in k["checks"]) and re.search(k.get("actual", ""), actual, re.S):
                    rec["known"] = {"url": k["url"], "title": k["title"]}
                    break
        elif expected:
            rec["expected"] = expected
        with self.lock:
            self.checks.append(rec)
        return ok

    def try_(self, cid: str, title: str, test: Any, a: Answer, **kw: Any) -> bool:
        """A guarded check: an unexpected kind of answer is a failure, not a reason to stop the scanner."""
        try:
            ok, note = bool(test(a)), ""
        except Exception as e:  # noqa: BLE001
            ok, note = False, f"The answer is not of the same kind as before: {type(e).__name__} {e}"
        return bool(self.add(cid, title, ok, call=a, note=note, **kw))


def fields(o: Any, at: str = "") -> set[str]:
    """JSON field paths: items[].name. A key that is itself data (an object name) is written as '*'."""
    if isinstance(o, list):
        return {p for v in o for p in fields(v, at + "[]")}
    out: set[str] = set()
    if isinstance(o, dict):
        for k, v in o.items():
            p = (at + "." if at else "") + (k if re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", k) else "*")
            out |= {p} | fields(v, p)
    return out


def shape(a: Answer) -> list[str]:
    """What a successful answer consists of: JSON fields and Markdown headers, sections and table columns.
    A section with an object name (Catalog.Products) or with code is data, it is written as '*'."""
    data = a.data
    if data is None and a.text.lstrip().startswith(("{", "[")):
        try:
            data = json.loads(a.text)
        except ValueError:
            pass
    out = fields(data) if isinstance(data, (dict, list)) else set()
    text = a.text
    head = re.match(r"---\n(.*?)\n---\n", text, re.S)
    if head:
        out |= {f"header {k}" for k in re.findall(r"^([A-Za-z_]\w*):", head.group(1), re.M)}
    text = re.sub(r"^```.*?^```", "", text, flags=re.S | re.M)
    for t in re.findall(r"^#{1,6} (.+?)\s*$", text, re.M):
        out.add("section '*'" if re.search(r"\w+\.\w+|`|\d", t) else f"section '{t}'")
    for row in re.findall(r"^\|(.+)\|\n\|[ :|-]+\|$", text, re.M):
        out |= {f"column '{c.strip()}'" for c in row.split("|")}
    return sorted(out)


def short(a: Answer, limit: int = 1500) -> str:
    t = a.text
    if a.data is not None and (t.startswith("OK - ") or t.lstrip().startswith("{") or not t):
        t = json.dumps(a.data, ensure_ascii=False)
    t = ("[refused] " if a.error else "") + (t or ("image" if a.image else "empty answer"))
    # anchored on the left: a long answer without spaces would otherwise be searched from every character
    t = re.sub(r"(?<![^\s`\"'])[^\s`\"']*release-scan-[\w-]+", "<temp>", t)
    return t if len(t) <= limit else t[:limit] + f" … ({len(t)} characters in total)"
