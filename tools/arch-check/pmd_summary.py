#!/usr/bin/env python3
"""Render a PMD XML report as a Markdown summary (per-rule and per-class counts)."""
import sys
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import PurePath


def main(report: str) -> None:
    root = ET.parse(report).getroot()
    ns = root.tag[: root.tag.index("}") + 1] if root.tag.startswith("{") else ""
    by_rule, files_by_rule, by_class = Counter(), {}, Counter()
    for file in root.iter(ns + "file"):
        name = PurePath(file.get("name", "").replace("\\", "/")).stem
        for violation in file.iter(ns + "violation"):
            rule = violation.get("rule", "?")
            by_rule[rule] += 1
            files_by_rule.setdefault(rule, set()).add(name)
            by_class[name] += 1

    print("## PMD coupling and complexity (report only)\n")
    print(f"**{sum(by_rule.values())}** violations in **{len(by_class)}** files.\n")
    print("| Rule | Violations | Files |\n|---|---:|---:|")
    for rule, count in by_rule.most_common():
        print(f"| {rule} | {count} | {len(files_by_rule[rule])} |")
    print("\n| Top classes | Violations |\n|---|---:|")
    for name, count in by_class.most_common(10):
        print(f"| `{name}` | {count} |")


if __name__ == "__main__":
    main(sys.argv[1])
