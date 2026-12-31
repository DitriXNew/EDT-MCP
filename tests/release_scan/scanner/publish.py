"""What leaves the machine: result.yaml and the lines the scan prints.

Everything is built from the lists below: reason codes, probe names of probes.json, numbers, digests, and names of
tools, parameters and versions that look like names. An answer, a path, an exception text or a log line has no way in.
Each value is JSON, and JSON is valid YAML, so any YAML reader takes the file and the scan needs no YAML library.
"""

from __future__ import annotations

import json
import os
import re
from pathlib import Path

RESULTS = ("clean", "changes", "server-failure", "incomplete", "recorded")
EXIT = {"clean": 0, "recorded": 0, "changes": 1, "server-failure": 2, "incomplete": 3}
CONTRACT = ("tool-removed", "parameter-removed", "required-parameter-added", "parameter-became-required", "type-removed", "enum-introduced", "enum-value-removed", "limit-tightened",
            "pattern-changed", "default-changed", "unknown-fields-refused", "field-removed", "field-became-required", "output-schema-removed", "output-schema-changed", "annotations-changed")
SERVER = ("server-not-started", "server-down", "no-answer", "no-connection", "malformed")
ANSWER = ("now-refused", "now-answers", "protocol-error", "schema-violation", "unstable", "skipped", "not-offered", "part-missing", "value-changed", "order-changed", "project-files-changed", "error-logged")
FIXTURE = ("fixture-not-loaded", "fixture-not-settled")
BROKEN = ("not-our-server", "call-not-read-only", "time-budget", "scanner-failed")
SETUP = ("not-finished", "build-not-found", "release-not-downloaded", "release-checksum-mismatch", "edt-not-given", "edt-not-installed", "edt-not-supported", "plugin-not-installed",
         "baseline-failed", "baseline-missing", "scanner-tests-failed")
UNSURE = ("not-repeated", "different-each-time", "not-reached", "server-unstable")
CODES = frozenset(CONTRACT + SERVER + ANSWER + FIXTURE + BROKEN + SETUP + UNSURE)
COUNTS = ("probes_compared", "probes_not_offered", "unstable_places", "tools_added", "parameters_added", "descriptions_changed", "output_schemas_added", "output_fields_added", "fields_added", "texts_reworded")
NAME = re.compile(r"[A-Za-z][A-Za-z0-9_.\-]{0,79}")
VERSION = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.+\-]{0,79}")
PROBE = re.compile(r"[A-Za-z][A-Za-z0-9_./\-]{0,79}")
END = "complete: true"


def named(value: object, form: re.Pattern = NAME) -> str:
    return value if isinstance(value, str) and form.fullmatch(value) else "(unprintable)"


def row(source: dict) -> dict:
    """One finding, cut down to what may be published."""
    code = source["code"]
    if code not in CODES:
        raise ValueError("a reason code that is not in the list")
    out = {"code": code}
    if source.get("tool"):
        out["tool"] = named(source["tool"])
    if source.get("parameter"):
        out["parameter"] = named(source["parameter"])
    if source.get("probe"):
        out["probe"] = named(source["probe"], PROBE)
    out.update({k: int(source[k]) for k in ("lost", "added") if source.get(k)})
    return out


def document(result: str, *, run: str = "", identity: dict = {}, changes: list = (), contract: list = (), not_compared: list = (), counts: dict = {}) -> str:  # noqa: B006 - read only
    if result not in RESULTS:
        raise ValueError("an unknown result")
    scan = {"result": result, **({"run": named(run, VERSION)} if run else {})}
    for side in ("head", "base"):
        if side in identity:
            scan[side] = {k: named(str(v), VERSION) for k, v in identity[side].items() if k in ("name", "build", "edt", "bundles", "java", "scanner")}
    if "probes" in identity:
        scan["probes"] = int(identity["probes"])
    lines = ["# What this build changed compared with the baseline: tests/release_scan/README.md", f"scan: {json.dumps(scan)}"]
    for title, rows in (("changes", changes), ("contract", contract), ("not_compared", not_compared)):
        rows = [json.dumps(r) for r in sorted((row(r) for r in rows), key=json.dumps)]
        lines += [f"{title}: []"] if not rows else [f"{title}:", *(f"  - {r}" for r in rows)]
    lines += [f"for_information: {json.dumps({k: int(counts[k]) for k in COUNTS if counts.get(k)})}", END]
    return "\n".join(lines) + "\n"


def write(path: Path, text: str) -> None:
    """Replaces the file whole: a reader never sees a part of it."""
    path.parent.mkdir(parents=True, exist_ok=True)
    part = path.with_name(path.name + ".part")
    part.write_text(text, encoding="utf-8", newline="\n")
    os.replace(part, path)


def read(path: Path, run: str = "") -> dict | None:
    """{"scan": ..., "changes": [...], ...} of a result this module wrote for this run; None for a missing, cut short, foreign or stale one."""
    try:
        lines = path.read_text(encoding="utf-8").splitlines()
        if lines[-1] != END:
            return None
        out: dict = {}
        for line in lines[1:-1]:
            if line.startswith("  - "):
                out[title].append(json.loads(line[4:]))  # noqa: F821 - a list always follows its title
            else:
                title, _, value = line.partition(":")
                out[title] = json.loads(value) if value.strip() else []
        if out["scan"]["result"] not in RESULTS or run and out["scan"].get("run") != run:
            return None
        return out
    except (OSError, ValueError, KeyError, IndexError, TypeError, AttributeError, UnboundLocalError):
        return None
