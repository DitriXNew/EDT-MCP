#!/usr/bin/env python3
"""The two ends of a scan in GitHub Actions; both workflows call it, so an unfinished job always leaves a result.

  ci.py begin  --out result.yaml --run ID                    before anything is set up: "incomplete, not finished"
  ci.py finish --out result.yaml --run ID [--tests OUTCOME]  always, last: checks the result, shows it, warns

finish ends with 0 whatever the result is: the scan is advisory. Nothing here needs a token.
"""

from __future__ import annotations

import argparse
import os
import sys
from pathlib import Path

from scanner import publish

TITLE = "Release scan"


def begin(args: argparse.Namespace) -> None:
    publish.write(args.out, publish.document("incomplete", run=args.run, not_compared=[{"code": "not-finished"}]))


def finish(args: argparse.Namespace) -> None:
    found = publish.read(args.out, args.run)
    if found is None:  # missing, cut short, or left by another run: it must not pass for this one
        begin(args)
        found = publish.read(args.out, args.run)
    assert found is not None
    result = found["scan"]["result"]
    if args.tests not in ("", "success"):
        # Written again, not patched: a scanner that fails its own tests proves nothing by a clean result.
        result = "incomplete"
        publish.write(args.out, publish.document(result, run=args.run, not_compared=[{"code": "scanner-tests-failed"}]))
    if result not in ("clean", "recorded"):
        rows = {name: len(found.get(name, [])) for name in ("changes", "contract", "not_compared")}
        told = ", ".join(f"{name.replace('_', ' ')}: {count}" for name, count in rows.items() if count)
        print(f"::warning title={TITLE}::{result}" + (f" ({told})" if told and args.tests in ("", "success") else "") + ": see result.yaml in the release-scan artifact")
    print(f"{TITLE}: {result}")
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write(f"### {TITLE}: {result}\n\n```yaml\n{args.out.read_text(encoding='utf-8')}```\n")


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("end", choices=("begin", "finish"))
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--run", required=True)
    ap.add_argument("--tests", default="", help="outcome of the step that ran the scanner's own tests")
    args = ap.parse_args(argv)
    (begin if args.end == "begin" else finish)(args)
    return 0


if __name__ == "__main__":
    sys.exit(main())
