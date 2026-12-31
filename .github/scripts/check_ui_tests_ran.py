# SPDX-License-Identifier: AGPL-3.0-or-later
"""Fail when a unit test skipped itself for want of a display, or when no test report or no test was found."""

from pathlib import Path
import sys
import xml.etree.ElementTree as ElementTree

NO_DISPLAY = "SWT UI tests require Windows or an available display"


def skipped_without_display(root):
    """(number of reports, number of tests, names of the tests that asked for a display and did not get one)."""
    reports = sorted(Path(root).glob("**/surefire-reports/TEST-*.xml"))
    skipped, tests = [], 0
    for report in reports:
        for case in ElementTree.parse(report).getroot().iter("testcase"):
            tests += 1
            reason = case.find("skipped")
            if reason is not None and NO_DISPLAY in (reason.get("message") or "") + "\n" + (reason.text or ""):
                skipped.append("%s.%s" % (case.get("classname"), case.get("name")))
    return len(reports), tests, skipped


def main(root):
    reports, tests, skipped = skipped_without_display(root)
    if not reports:
        print("::error::no surefire reports under %s" % root)
        return 1
    if not tests:
        print("::error::the surefire reports under %s name no test" % root)
        return 1
    if skipped:
        print("::error::%d UI unit test(s) had no display and did not run" % len(skipped))
        print("\n".join(skipped))
        return 1
    print("No unit test was skipped for want of a display (%d reports)" % reports)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
