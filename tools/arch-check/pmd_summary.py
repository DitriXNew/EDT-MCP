#!/usr/bin/env python3
"""Render a PMD XML report as a Markdown summary (per-rule and per-file counts)."""
import sys
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import PurePath


def source_relative(path: str) -> str:
    """The path below the last src/ folder: unique where bare file names repeat."""
    marker = path.rfind("/src/")
    return path[marker + 5 :] if marker >= 0 else PurePath(path).name


def main(report: str) -> None:
    root = ET.parse(report).getroot()
    ns = root.tag[: root.tag.index("}") + 1] if root.tag.startswith("{") else ""
    by_rule, files_by_rule, by_file = Counter(), {}, Counter()
    for file in root.iter(ns + "file"):
        path = file.get("name", "").replace("\\", "/")
        for violation in file.iter(ns + "violation"):
            rule = violation.get("rule", "?")
            by_rule[rule] += 1
            files_by_rule.setdefault(rule, set()).add(path)
            by_file[path] += 1

    print("## PMD coupling and complexity (report only)\n")
    print(f"**{sum(by_rule.values())}** violations in **{len(by_file)}** files.\n")
    print("| Rule | Violations | Files |\n|---|---:|---:|")
    for rule, count in by_rule.most_common():
        print(f"| {rule} | {count} | {len(files_by_rule[rule])} |")
    print("\n| Top files (nested classes included) | Violations |\n|---|---:|")
    for path, count in by_file.most_common(10):
        print(f"| `{source_relative(path)}` | {count} |")


if __name__ == "__main__":
    main(sys.argv[1])
