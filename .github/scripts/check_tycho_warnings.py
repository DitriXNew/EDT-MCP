# SPDX-License-Identifier: AGPL-3.0-or-later
"""Check ECJ compiler warnings in a clean Tycho reactor build log."""

import argparse
from collections import Counter
import json
from pathlib import Path
import re
import sys

BASELINE = Path(__file__).with_name("tycho-warning-baseline.json")
ANSI = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]")
MODULE = r"(?:^|/)mcp/(?:bundles|tests)/(?P<module>[^/]+)/"
COMPILE = re.compile(r"^\[INFO\] Compiling \d+ source files? to (?P<path>.+) using Eclipse Compiler")
WARNING = re.compile(r"^\[WARNING\] (?P<path>.+\.java):\[(?P<line>\d+)(?:,\d+)?\]")
CARET = re.compile(r"\s*\^+\s*")
KINDS = {
    "unused": re.compile(r"\b(?:never used|not used|read locally)\b"),
    "deprecation": re.compile(r"\bdeprecated\b"),
    "type-safety": re.compile(r"\b(?:type safety|raw type|unchecked)\b", re.IGNORECASE),
    "serial-version": re.compile(r"\bserialVersionUID\b"),
    "discouraged-access": re.compile(r"^Discouraged access:"),
    "resource-leak": re.compile(r"\bresource leak:", re.IGNORECASE),
}


def module_path(path):
    return re.search(MODULE, path.replace("\\", "/"))


def warning_kind(message):
    for kind, pattern in KINDS.items():
        if pattern.search(message):
            return kind
    return "other"


def read_log(log):
    """Return compiled modules, warning counts and the location of each warning."""
    compiled = set()
    counts = Counter()
    details = {}
    pending = None
    for raw in log:
        line = ANSI.sub("", raw).rstrip("\r\n")
        compile_entry = COMPILE.match(line)
        if compile_entry and (module := module_path(compile_entry["path"])):
            compiled.add(module["module"])
        if line.startswith("[") and pending is not None:
            path, number, _ = pending
            raise ValueError(f"{path}:{number}: incomplete compiler warning. Supply the complete Maven log.")
        if (warning := WARNING.match(line)) and (module := module_path(warning["path"])):
            pending = (warning["path"], warning["line"], module["module"])
        elif pending and CARET.fullmatch(line):
            # ECJ prints the source and caret before the diagnostic message.
            raw_message = next(log, "")
            message = ANSI.sub("", raw_message).strip()
            path, number, name = pending
            if not message or message.startswith("["):
                raise ValueError(f"{path}:{number}: missing compiler warning message.")
            key = (name, warning_kind(message))
            counts[key] += 1
            details.setdefault(key, []).append(f"{path}:{number}: {message}")
            pending = None
    if pending:
        path, number, _ = pending
        raise ValueError(f"{path}:{number}: incomplete compiler warning. Supply the complete Maven log.")
    return compiled, counts, details


def regressions(compiled, counts, details, baseline):
    """Report each excess separately. Unlisted warning kinds have a zero limit."""
    for module in sorted(set(baseline) - compiled):
        yield f"{module}: no compilation found. Use the complete Maven clean verify log for the full reactor."
    for (module, kind), count in sorted(counts.items()):
        limit = baseline.get(module, {}).get(kind, 0)
        if count > limit:
            yield f"{module} {kind}: warning count {count} exceeds baseline {limit}."
            yield from (f"  {entry}" for entry in details[module, kind])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path, help="Maven log from a full clean Tycho build")
    args = parser.parse_args()
    baseline = json.loads(BASELINE.read_text(encoding="utf-8"))
    try:
        with args.log.open(encoding="utf-8", errors="replace") as log:
            compiled, counts, details = read_log(log)
    except (OSError, ValueError) as error:
        print(error, file=sys.stderr)
        return 1
    changes = list(regressions(compiled, counts, details, baseline))
    if changes:
        print("\n".join(changes), file=sys.stderr)
        print(f"Fix the compiler diagnostics or document a justified increase in {BASELINE.name}.", file=sys.stderr)
        return 1
    print(f"Tycho compiler warnings within baseline ({sum(counts.values())} warnings across {len(compiled)} modules).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
