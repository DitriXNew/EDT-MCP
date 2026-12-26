"""Building the report, comparing with the previous version, HTML report and issue drafts."""

from __future__ import annotations

import datetime
import hashlib
import json
import platform
import re
from pathlib import Path
from typing import Any

from . import model
from .causes import cause
from .lab import AREAS, SOURCES, Lab
from .units import GROUPS

HERE = Path(__file__).resolve().parent
SEV = {"crit": 0, "major": 1, "minor": 2}


# The result of these checks depends on machine speed: they are left out of the version comparison but stay in the report.
LUCK = ("fresh.", "speed.", "rename.race")
# The server crashed, hung or did not start in time. Down in both runs is a failure; down in one run of two is unstable.
SERVER = ("server.start", "server.alive", "server.hung")


def server_down(c: dict[str, Any]) -> bool:
    return c["id"].split("#")[0] in SERVER and c["status"] == "fail"


def scanner_id() -> str:
    """The version of the scanner code: a report saved by another version is not a baseline, its checks differ."""
    here = Path(__file__).parent
    h = hashlib.sha256()
    for f in sorted([*here.glob("*.py"), here.parent / "scan.py"], key=lambda f: f.name):
        h.update(f.name.encode() + b"\0" + f.read_bytes().replace(b"\r\n", b"\n"))
    return h.hexdigest()[:16]


def build(lab: Lab, static: dict[str, Any], version: str, edt: str, seconds: float) -> dict[str, Any]:
    seen: dict[str, int] = {}
    for c in lab.checks:
        n = seen[c["id"]] = seen.get(c["id"], 0) + 1
        if n > 1:
            c["id"] += f"#{n}"
        c["at"] = c.get("at") or default_at(c, static)
        if not c["at"]:
            del c["at"]
    return {"format": 1, "scanner": scanner_id(), "version": version, "edt": edt, "version_line": f"EDT-MCP {version}, EDT {edt}", "platform": f"{platform.system()} {platform.machine()}",
            "date": datetime.datetime.now().astimezone().isoformat(timespec="minutes"), "seconds": round(seconds, 1), "calls": lab.count,
            "schema": {n: {"description": t["description"], "params": {p: {"type": kind(s), "description": s.get("description") or "", "enum": enum(s)} for p, s in t["params"].items()}, "required": t["required"], "write": t["write"]} for n, t in sorted(lab.schema.items())},
            "static": static, "checks": sorted(lab.checks, key=lambda c: c["id"]), "answers": lab.snap}


def default_at(c: dict[str, Any], static: dict[str, Any]) -> str | None:
    t = static.get("tools", {}).get(c.get("tool") or "")
    return ((t["params"].get(c.get("param") or "") or {}).get("at") or f"{t['handler']['file']}:{t['handler']['line']}") if t else None


def kind(s: dict[str, Any]) -> str:
    t = s.get("type") or next((x.get("type") for x in s.get("anyOf", []) if x.get("type") != "null"), None) or "any"
    if isinstance(t, list):
        t = next((x for x in t if x != "null"), "any")
    if t == "array":
        return f"array<{kind(s.get('items') or {})}>"
    return t


def enum(s: dict[str, Any]) -> list[Any]:
    return s.get("enum") or (s.get("items") or {}).get("enum") or []


# ─────────────────────────── version comparison ───────────────────────────────

def compare(new: dict[str, Any], old: dict[str, Any]) -> dict[str, Any]:
    a, b = {c["id"]: c for c in old["checks"]}, {c["id"]: c for c in new["checks"]}
    failed = lambda c: c and c["status"] == "fail"  # noqa: E731
    # the scanner's self-check says whether the scanner can be trusted, not what the build does: it is a gap, never a change
    a, b = ({i: c for i, c in x.items() if not i.startswith(LUCK) and c["cause"] != "scanner"} for x in (a, b))
    out: dict[str, Any] = {"old": old["version"], "new": new["version"], "old_edt": old["edt"], "new_edt": new["edt"],
                           "regressed": [i for i, c in b.items() if failed(c) and i in a and a[i]["status"] == "pass"],
                           "appeared": [i for i, c in b.items() if failed(c) and i not in a],
                           "fixed": [i for i, c in a.items() if failed(c) and i in b and b[i]["status"] == "pass"],
                           "gone": [i for i, c in a.items() if c["status"] == "pass" and (i not in b or b[i]["status"] == "skip")]}
    schema = []
    for t in sorted(set(old["schema"]) | set(new["schema"])):
        x, y = old["schema"].get(t), new["schema"].get(t)
        if not x or not y:
            schema.append({"tool": t, "what": "new tool" if y else "tool removed", "bad": not y})
            continue
        for p in sorted(set(x["params"]) | set(y["params"])):
            m, n = x["params"].get(p), y["params"].get(p)
            if not m or not n:
                schema.append({"tool": t, "param": p, "what": "new parameter" if n else "parameter removed", "bad": not n or p in y["required"]})
            else:
                for key, title in (("type", "type"), ("enum", "allowed values"), ("description", "description")):
                    if m[key] != n[key]:
                        lost = [v for v in m["enum"] if v not in n["enum"]] if key == "enum" and n["enum"] else []
                        what = "no longer accepts: " + ", ".join(map(str, lost)) if lost else f"changed: {title}"
                        schema.append({"tool": t, "param": p, "what": what, "bad": key == "type" or bool(lost), "old": m[key], "new": n[key]})
        for p in sorted(set(x["required"]) ^ set(y["required"])):
            if p in x["params"] and p in y["params"]:
                schema.append({"tool": t, "param": p, "what": "became required" if p in y["required"] else "no longer required", "bad": p in y["required"]})
        if x["description"] != y["description"]:
            schema.append({"tool": t, "what": "tool description changed", "bad": False, "old": x["description"], "new": y["description"]})
    for s in schema:
        s["id"] = ".".join(["schema", s["tool"], *([s["param"]] if s.get("param") else [])])
    # Without a tool or a parameter, or with a new required parameter, some checks cannot run.
    # The cause is already named in schema, so the checks themselves are not listed separately.
    whole = {s["tool"] for s in schema if s["bad"] and ("param" not in s or s["param"] in new["schema"][s["tool"]]["required"])}
    changed = {(s["tool"], s["param"]) for s in schema if s["bad"] and "param" in s}
    vanished = [{k: c.get(k) for k in ("id", "title", "tool", "table")} for i, c in a.items()  # not written, or written as skipped
                if c["status"] == "pass" and c["area"] != "source" and (i not in b or b[i]["status"] == "skip") and c.get("tool") not in whole and (c.get("tool"), c.get("param")) not in changed]
    answers = []
    for key in sorted(set(old["answers"]) & set(new["answers"])):
        x, y = old["answers"][key], new["answers"][key]
        if x["answer"] == y["answer"]:
            continue
        answers.append({"tool": y["tool"], "args": y["args"], "old": x["answer"][:2500], "new": y["answer"][:2500], "delta": delta(x["answer"], y["answer"])})
    out.update(schema=schema, vanished=vanished, fields=lost_fields(old, new), answers=answers)
    return out


def lost_fields(old: dict[str, Any], new: dict[str, Any]) -> list[dict[str, str]]:
    """Parts of the answer that are gone from every answer of the tool. Identical calls that succeeded in both versions are compared."""
    have: dict[str, tuple[set[str], set[str]]] = {}
    for key in set(old["answers"]) & set(new["answers"]):
        x, y = old["answers"][key].get("fields"), new["answers"][key].get("fields")
        if x is not None and y is not None:  # None: there was no answer or it was an error; [] is an answer without fields
            was, now = have.setdefault(new["answers"][key]["tool"], (set(), set()))
            was.update(x)
            now.update(y)
    out = []
    for tool, (was, now) in sorted(have.items()):
        lost = was - now
        # everything nested disappears together with a field: only the top one is named
        out += [{"id": f"field.{tool}.{f}", "tool": tool, "field": f} for f in sorted(lost) if not any(f.startswith((p + ".", p + "[]")) for p in lost)]
    return out


def cut_short(rep: dict[str, Any]) -> bool:
    """The scan did not reach the end or cannot be trusted: the server went down, a step broke, the scanner's
    self-check failed or the reference configuration did not load."""
    return any(server_down(c) or (c["cause"] in ("scanner-crash", "scanner") or c["id"] == "import.demo") and c["status"] == "fail" for c in rep["checks"])


def unusable(saved: Any) -> str | None:
    """Why a saved report is no baseline, or None: nothing in it (checked first: an empty report names no scanner), another version of the scanner, or cut short."""
    if not isinstance(saved, dict):
        return "is missing or unreadable"
    if not (saved.get("checks") and saved.get("schema") and saved.get("answers")):
        return "holds no checks, schema or answers"
    if saved.get("scanner") != scanner_id():
        return "was saved by another version of the scanner"
    if cut_short(saved):
        return "was cut short"
    return None


FAILURE_ONLY = ("timeout.", "contract.flag.", "contract.crash.")  # written only when a call of the tool failed
PLANNED = "planned: "  # set.<object> lists the properties its run wrote


def called(run: dict[str, Any], tool: str | None) -> bool:
    """The run called the tool: an answer it kept, or a check that ran on a call of it. A skipped check names a tool it did not call."""
    return any(a.get("tool") == tool for a in run.get("answers", {}).values()) or any(
        x["status"] != "skip" and isinstance(x.get("call"), dict) and x["call"].get("tool") == tool for x in run["checks"])


def once(c: dict[str, Any], run: dict[str, Any]) -> bool:
    """A check missing from a run that reached the end did not fail there: a failure-only check of a tool the run called, or a broken step."""
    if cut_short(run):
        return False
    if c["id"].startswith(FAILURE_ONLY):
        return called(run, c.get("tool"))
    if c["cause"] in ("property-refused", "property-lost") and c["id"].startswith("set.") and not c["id"].startswith("set.member."):
        # set.<object>.<property> is written only on failure; a passed set.<object> that planned the property shows
        # that run wrote it and read it back
        parent, name = c["id"].rsplit(".", 1)
        return any(x["id"] == parent and x["status"] == "pass" and name in (x.get("actual") or "").removeprefix(PLANNED).split(", ")
                   for x in run["checks"] if (x.get("actual") or "").startswith(PLANNED))
    return c["cause"] == "scanner-crash"


def confirm_schema(diff: dict[str, Any], other: dict[str, Any]) -> None:
    """A schema change counts only if the second run shows it too: tools/list may answer before every tool is ready."""
    seen = {(s["id"], s["what"].split(":")[0]) for s in other["schema"] if s["bad"]}
    for s in diff["schema"]:
        if s["bad"] and (s["id"], s["what"].split(":")[0]) not in seen:
            s.update(bad=False, flaky=True)


def confirm(rep: dict[str, Any], again: dict[str, Any]) -> None:
    """Only what failed both times counts as a failure. The rest is marked as flaky."""
    mine, other = {c["id"] for c in rep["checks"]}, {c["id"]: c for c in again["checks"]}
    first = {"checks": [dict(c) for c in rep["checks"]], "answers": dict(rep["answers"])}  # as the first run ended, before the retry changes it
    flaky = {"status": "pass", "flaky": True, "note": "Passed in one run of two."}
    for c in rep["checks"]:
        twin = other.get(c["id"])
        if c["status"] == "fail" and (twin["status"] == "pass" if twin else once(c, again)):
            c.update(flaky)
        elif c["status"] == "skip" and twin and twin["status"] == "pass":  # it ran the second time
            c.update(flaky)
    # If a step broke once, its checks did not run in the first run: take them from the second.
    taken = [{**c, **flaky} if c["status"] == "fail" and once(c, first) and c["cause"] != "scanner-crash" else c
             for i, c in other.items() if i not in mine and c["cause"] != "scanner-crash"]
    rep["checks"] = sorted(rep["checks"] + taken, key=lambda c: c["id"])
    for key, a in rep["answers"].items():
        both = [f for f in (a.get("fields"), again["answers"].get(key, {}).get("fields")) if f is not None]
        a["fields"] = sorted(set().union(*both)) if both else None
    for key, a in again["answers"].items():  # answers of the checks taken from the second run
        rep["answers"].setdefault(key, a)
    for t, s in again["schema"].items():  # a tool or a parameter listed once is listed: tools/list may answer before every tool is ready
        mine_t = rep["schema"].setdefault(t, s)
        for p, d in s["params"].items():
            mine_t["params"].setdefault(p, d)


def crashed(rep: dict[str, Any], again: dict[str, Any]) -> None:
    """Carry the server failures of the other run over to rep. If rep reached the end, the server went down in one run
    of two: such a failure is unstable, reported apart and not counted as a confirmed one."""
    confirmed = any(server_down(c) for c in rep["checks"])
    seen = {"note": "Happened in one run of two."} if confirmed else {"status": "pass", "flaky": True, "unstable": True, "note": "Happened in one run of two."}
    mine = {c["id"] for c in rep["checks"] if c["status"] == "fail"}
    bad = {c["id"]: {**c, **seen} for c in again["checks"] if server_down(c) and c["id"] not in mine}
    rep["checks"] = sorted([c for c in rep["checks"] if c["id"] not in bad] + list(bad.values()), key=lambda c: c["id"])


def result(rep: dict[str, Any], base: dict[str, Any] | None, diff: dict[str, Any] | None) -> dict[str, Any]:
    """Only what this build introduced compared with the baseline: no passed checks and no failures the baseline has."""
    v, by = rep["verdict"], {c["id"]: c for c in rep["checks"]}
    gone = {c["id"] for c in diff["vanished"]} if diff else set()
    contract = [{"tool": s["tool"], "param": s.get("param", ""), "change": s["what"]} for s in diff["schema"] if s["bad"]] if diff else []
    lost = [{"tool": f["tool"], "field": f["field"]} for f in diff["fields"]] if diff else []
    broken = [{"id": i, "tool": by[i]["tool"], "expected": by[i].get("expected") or "", "actual": by[i].get("actual") or "", "problem": text}
              for i, text in v["problems"].items() if i in by and by[i]["status"] == "fail"]
    broken += [{"id": i, "tool": None, "expected": by[i].get("expected") or "", "actual": by[i].get("actual") or "", "problem": "the server went down in both runs"}
               for i in v["down"] if i not in v["problems"]]
    not_checked = list(v.get("gaps", [])) + [f"{i}: passed on {diff['old']} and did not run here" for i in v["problems"] if i in gone and by.get(i, {}).get("status") != "fail"] if diff else list(v.get("gaps", []))
    unstable = [{"id": c["id"], "actual": c.get("actual") or "", "note": c.get("note") or ""} for c in rep["checks"] if c.get("unstable")]
    clean = not (broken or lost or contract or not_checked or unstable)
    return {"scan": {"base": base["version"] if base else None, "head": rep["version"], "result": "clean" if clean else "problems"},
            "broken": broken, "lost_fields": lost, "contract_changes": contract, "not_checked": not_checked, "unstable": unstable}


YAML_NOTES = {"broken": "passed on the baseline, fails here", "lost_fields": "a part of the answer is gone",
              "contract_changes": "removed or retyped parameters, lost enum values; may be intended",
              "not_checked": "steps that did not run, and why", "unstable": "the server went down or did not start in time in one run of two"}


def yaml(data: dict[str, Any]) -> str:
    """YAML written with json.dumps: every line after the key is a JSON value, and JSON is valid YAML."""
    q = lambda x: json.dumps(x, ensure_ascii=False).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029").replace("\u0085", "\\u0085")  # noqa: E731
    lines = [f"scan: {q(data['scan'])}"]
    for key, note in YAML_NOTES.items():
        items = data[key]
        lines.append(f"{key}: []  # {note}" if not items else f"{key}:  # {note}")
        lines += [f"  - {q(x)}" for x in items]
    return "\n".join(lines) + "\n"


def delta(old: str, new: str) -> list[str]:
    x, y = old.split("\n"), new.split("\n")
    return [f"− {i}"[:220] for i in x if i.strip() and i not in set(y)][:8] + [f"+ {i}"[:220] for i in y if i.strip() and i not in set(x)][:8]


# ─────────────────────────── groups by cause ─────────────────────────────

def groups(rep: dict[str, Any], diff: dict[str, Any] | None) -> list[dict[str, Any]]:
    reg = set(diff["regressed"]) if diff else set()
    out: dict[str, dict[str, Any]] = {}
    for c in rep["checks"]:
        if c["status"] != "fail":
            continue
        g = out.setdefault(c["cause"], {"cause": c["cause"], **cause(c["cause"]), "checks": [], "sev": "minor", "regressed": 0, "new": 0})
        if g["title"] == c["cause"]:
            g["title"] = c["title"]
        g["checks"].append(c["id"])
        g["sev"] = min(g["sev"], c["sev"], key=SEV.get)
        g["regressed"] += c["id"] in reg
        g["new"] += not c.get("known")
    return sorted(out.values(), key=lambda g: (-g["regressed"], g["kind"] != "bug", SEV[g["sev"]], -len(g["checks"])))


def summary(rep: dict[str, Any], diff: dict[str, Any] | None) -> str:
    n = {s: sum(c["status"] == s for c in rep["checks"]) for s in ("pass", "fail", "skip")}
    lines = [f"{rep['version_line']}: checks {len(rep['checks'])}, passed {n['pass']}, failed {n['fail']}, not checked {n['skip']}. Calls {rep['calls']}, {rep['seconds']} s."]
    by = {c["id"]: c for c in rep["checks"]}
    if diff:
        lines.append(f"Compared with {diff['old']} on EDT {diff['old_edt']}: regressed {len(diff['regressed'])}, new failures {len(diff['appeared'])}, fixed {len(diff['fixed'])}, "
                     f"schema changes {len(diff['schema'])}, changed answers {len(diff['answers'])}.")
        tools: dict[str, int] = {}
        for i in diff["regressed"]:
            k = by[i].get("tool") or by[i].get("table") or by[i]["title"]
            tools[k] = tools.get(k, 0) + 1
        for k, v in sorted(tools.items(), key=lambda x: -x[1]):
            lines.append(f"  regressed  {k}: {v}")
    lines.append("")
    for g in groups(rep, diff):
        mark = "regressed" if g["regressed"] else {"crit": "error!", "major": "error", "minor": "minor"}[g["sev"]] if g["kind"] == "bug" else "improvement"
        lines.append(f"  {mark:<11} {g['regressed'] or len(g['checks']):>3}  {g['title']}" + ("" if g["new"] else "  (already reported)"))
    return "\n".join(lines)


# ─────────────────────────── issue drafts ────────────────────────────────

def drafts(rep: dict[str, Any], diff: dict[str, Any] | None, out: Path) -> list[Path]:
    """One file per cause that is not in known_issues.json. Ready to submit as is."""
    by = {c["id"]: c for c in rep["checks"]}
    reg = set(diff["regressed"]) if diff else set()
    files = []
    if out.is_dir():
        for p in out.glob("*.md"):
            p.unlink()
    for g in groups(rep, diff):
        fresh = [by[i] for i in g["checks"] if not by[i].get("known")]
        if not fresh or g["cause"].startswith(("scanner", "no-check")):
            continue
        fresh.sort(key=lambda c: (c["id"] not in reg, SEV[c["sev"]]))
        body = [f"# {g['title']}", "", f"**Version:** {rep['version_line']}, {rep['platform']}.", "", g["why"], ""]
        if any(c["id"] in reg for c in fresh):
            body += [f"In {diff['old']} the same calls worked correctly.", ""]
        for c in fresh[:6]:
            body += [f"**{c['title']}**" + (f" (`{c['tool']}`)" if c.get("tool") else ""), ""]
            call = c.get("call") or {}
            if call.get("tool"):
                body += ["```json", json.dumps({"tool": call["tool"], "arguments": call["args"]}, ensure_ascii=False), "```", ""]
            elif call.get("code"):
                body += ["```", call["code"], "```", ""]
            body += [f"Expected: {c['expected']}", "", "Actual:", "", "````", c["actual"][:700], "````", ""]
            if c.get("at"):
                body += [f"Code: `{c['at']}`", ""]
        rest = fresh[6:]
        if rest:
            body += ["The same happens with:", "", *[f"- `{c.get('tool') or c.get('table') or c.get('lang') or c['title']}`" + (f", `{c['param']}`" if c.get("param") else "") for c in rest], ""]
        out.mkdir(parents=True, exist_ok=True)
        p = out / (re.sub(r"[^a-zA-Z0-9_.-]", "_", g["cause"]) + ".md")
        p.write_text("\n".join(body), encoding="utf-8")
        files.append(p)
    return files


# ─────────────────────────── HTML ───────────────────────────────────────────

def html(rep: dict[str, Any], diff: dict[str, Any] | None, out: Path) -> None:
    data = {k: rep[k] for k in ("version", "version_line", "platform", "date", "seconds", "calls", "schema", "checks")}
    data["static"], data["sources"], data["groups_of"], data["kinds"] = rep["static"], SOURCES, GROUPS, [[k.en, k.ru] for k in model.KINDS.values()]
    data["areas"], data["groups"], data["diff"], data["verdict"] = AREAS, groups(rep, diff), diff, rep.get("verdict")
    text = json.dumps(data, ensure_ascii=False, separators=(",", ":")).replace("</", "<\\/").replace("<!--", "<\\!--").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
    page = (HERE / "template.html").read_text(encoding="utf-8")
    out.write_text(page.replace("/*DATA*/null", text), encoding="utf-8")
