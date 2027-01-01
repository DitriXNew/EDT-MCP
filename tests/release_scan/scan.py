#!/usr/bin/env python3
"""Release scan: what a build of the plugin changed compared with another one, in a real EDT.

  python scan.py --edt DIR --head ./pr-p2 --base ./master-p2          a build against another build
  python scan.py --edt DIR --head 2.34.1 --base 2.33.1                a release against a release
  python scan.py --edt DIR --head ./master-p2 --record master.json    keep what a build answers, to compare with later
  python scan.py --edt DIR --head ./pr-p2 --saved-base master.json    compare with what was kept

A build is a version of a published release, a p2 folder or a zip. See README.md for the result and the exit codes.
"""

from __future__ import annotations

import argparse
import json
import shutil
import signal
import sys
import time
import traceback
from collections import Counter
from pathlib import Path
from typing import NoReturn

if sys.version_info < (3, 9):
    sys.exit("Python 3.9 or newer is required.")

from scanner import collect, compare, publish, release

HERE = Path(__file__).resolve().parent
BUDGET = 60 * 60  # seconds for all attempts of a run


class Incomplete(Exception):
    """The run cannot answer its question; the argument is a reason code."""


class Scan:
    def __init__(self, args: argparse.Namespace):
        self.args, self.end = args, time.monotonic() + args.budget
        self.java = args.java.resolve() if args.java else None
        self.cache = args.cache.resolve()
        self.identity: dict = {}
        self.wanted: dict = {}
        self.attempts = 0

    def write(self, result: str, **found: object) -> None:
        publish.write(self.args.out, publish.document(result, run=self.args.run, identity=self.identity, **found))  # type: ignore[arg-type]

    def attempt(self, side: str, home: Path) -> dict:
        self.attempts += 1
        started = time.monotonic()
        evidence = self.args.evidence / f"{self.attempts}-{side}" if self.args.evidence else None
        if evidence:
            shutil.rmtree(evidence, ignore_errors=True)
            evidence.mkdir(parents=True)
        seen = collect.attempt(home, self.java, self.end, evidence)
        print(f"Attempt {self.attempts}, {side}: {'complete' if seen['complete'] else 'cut short, ' + publish.row({'code': seen['stop']})['code']}, "
              f"{len(seen.get('probes', {}))} probes, {time.monotonic() - started:.0f} s", flush=True)
        return seen

    def installed(self, side: str, spec: str) -> Path:
        site, build = release.plugin(spec, self.cache)
        self.identity[side] = {"name": getattr(self.args, side + "_name") or (spec if publish.VERSION.fullmatch(spec) else side), "build": build[:16], **self.wanted}
        home = release.with_plugin(self.edt, site, self.cache / f"run-{side}", self.java, self.end)
        collect.initialize(home, self.java, self.end)
        return home

    def baseline(self) -> dict:
        """The kept observation when it was made the same way as this run, else a scan of the base build."""
        if self.args.saved_base:
            try:
                saved = json.loads(self.args.saved_base.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                saved = None
            if collect.usable(saved, self.wanted):
                self.identity["base"] = {**saved["identity"], "name": self.args.base_name or "saved"}
                print("Compared with the kept observation of the baseline", flush=True)
                return saved
            print("The kept observation of the baseline is missing, cut short or made another way", flush=True)
        if not self.args.base:
            raise Incomplete("baseline-missing")
        home = self.installed("base", self.args.base)
        for _ in range(2):
            seen = self.attempt("base", home)
            if seen["complete"]:
                shutil.rmtree(home.parent, ignore_errors=True)
                return seen
        raise Incomplete("baseline-failed")

    def run(self) -> str:
        self.write("incomplete", not_compared=[{"code": "not-finished"}])  # stays if the machine or the job goes away
        self.edt = self.args.edt.resolve() if self.args.edt else release.base(self.args.edt_version, self.java, self.cache, self.end)
        self.wanted = collect.identity(self.edt, self.java)
        home = self.installed("head", self.args.head)
        self.identity["probes"] = len(json.loads((HERE / "probes.json").read_text(encoding="utf-8")))
        self.write("incomplete", not_compared=[{"code": "not-finished"}])
        first = self.attempt("head", home)  # before the baseline: a build that does not start shows without one
        if self.args.record:
            return self.recorded(home, first)
        base = self.baseline()
        found = differences(base, first)
        if not found["rows"] and first["complete"]:
            return self.verdict(found, [] if found["counts"]["probes_compared"] else [{"code": "not-reached"}], [])
        print(f"{len(found['rows'])} differences: the build is scanned again to tell the lasting ones", flush=True)
        second = self.attempt("head", home)
        return self.verdict(*confirm(found, differences(base, second), first, second))

    def recorded(self, home: Path, seen: dict) -> str:
        if not seen["complete"]:
            seen = self.attempt("head", home)
        if not seen["complete"]:
            raise Incomplete(seen["stop"])
        self.args.record.parent.mkdir(parents=True, exist_ok=True)
        self.args.record.write_text(json.dumps({**seen, "identity": {**self.wanted, "build": self.identity["head"]["build"]}}, separators=(",", ":")), encoding="utf-8")
        self.write("recorded")
        return "recorded"

    def verdict(self, found: dict, not_compared: list[dict], failure: list[dict]) -> str:
        rows = found["rows"] + failure
        contract = [r for r in rows if r["code"] in publish.CONTRACT]
        changes = [r for r in rows if r["code"] not in publish.CONTRACT]
        result = "server-failure" if any(r["code"] in publish.SERVER for r in failure) else "incomplete" if not_compared else "changes" if rows else "clean"
        self.write(result, changes=changes, contract=contract, not_compared=not_compared, counts=found["counts"])
        return result


def differences(base: dict, head: dict) -> dict:
    """{"rows": what the head lost or changed, "counts": how much was compared, and what is only for information}."""
    rows, counts = compare.contract(base["tools"], head.get("tools", {})) if head.get("tools") else ([], Counter())
    for part, tag in (("steps", "step"), ("probes", "probe")):
        for name, was in base[part].items():
            now = head.get(part, {}).get(name)
            if now is None:
                continue
            if "not-offered" in (was["outcome"], now["outcome"]):  # the contract tells which tool or parameter is gone
                counts["probes_not_offered"] += was["outcome"] != now["outcome"]
                continue
            counts["probes_compared"] += part == "probes"
            changes, more = compare.answers({**compare.BLANK, **was}, {**compare.BLANK, **now})
            rows += [{**c, "tool": was["tool"], "probe": name} for c in changes]
            counts += more
    return {"rows": rows, "counts": counts}


def confirm(one: dict, two: dict, first: dict, second: dict) -> tuple[dict, list[dict], list[dict]]:
    """(what both attempts show, what stays open, the failure both ended with).

    The attempts are never merged into one: a difference counts when both show exactly the same one. A difference of
    one attempt only, or another one each time, is told as not compared, and so is what an attempt did not reach. An
    answer difference needs two whole attempts; a contract difference needs tools/list of both, which comes first."""
    key = lambda r: (r["code"], r.get("tool"), r.get("parameter"), r.get("probe"), r.get("mark"))  # noqa: E731
    whole = first["complete"] and second["complete"]
    seen = {key(r) for r in two["rows"]}
    both = seen & {key(r) for r in one["rows"]}
    lasting = [r for r in one["rows"] if key(r) in seen and (whole or r["code"] in publish.CONTRACT)]
    done = {key(r) for r in lasting}
    other = {(r["code"], r.get("probe")) for r in two["rows"]}
    open_rows = {}
    for rows, against in ((one["rows"], second), (two["rows"], first)):
        for r in rows:
            if key(r) in done or r["code"] in publish.CONTRACT and not against.get("tools"):
                continue
            missed = key(r) in both or r.get("probe") and not any(r["probe"] in against.get(part, {}) for part in ("probes", "steps"))
            code = "not-reached" if missed else "different-each-time" if (r["code"], r.get("probe")) in other and rows is one["rows"] else "not-repeated"
            open_rows.setdefault((r.get("tool"), r.get("probe"), r.get("parameter")), {"code": code, **{k: r[k] for k in ("tool", "probe", "parameter") if r.get(k)}})
    not_compared, failure = list(open_rows.values()), []
    if not first["complete"] and not second["complete"]:
        if (first["stop"], first["at"]) == (second["stop"], second["at"]) and first["stop"] in publish.SERVER + publish.FIXTURE:
            failure = [{"code": first["stop"], "tool": first["tool"], "probe": first["at"]}]
        else:
            not_compared += [{"code": s["stop"], "tool": s["tool"], "probe": s["at"]} for s in (first, second)]
        not_compared.append({"code": "not-reached"})
    elif not (first["complete"] and second["complete"]):
        bad = second if first["complete"] else first
        not_compared.append({"code": bad["stop"], "tool": bad["tool"], "probe": bad["at"]})
        if bad["stop"] in publish.SERVER:
            not_compared.append({"code": "server-unstable"})
    return {"rows": lasting, "counts": two["counts"] if second["complete"] else one["counts"]}, not_compared, failure


def parsed(argv: list[str] | None) -> argparse.Namespace:
    ap = Parser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--edt", type=Path, help="folder of the installed 1C:EDT that contains 1cedt; optional on Linux x86_64")
    ap.add_argument("--edt-version", default="2026.2", metavar="2026.2", help="which EDT to download if --edt is not given")
    ap.add_argument("--java", type=Path, help="JDK 25 folder; needed only if EDT is built on top of plain Eclipse")
    ap.add_argument("--head", required=True, metavar="BUILD", help="the build under test: X.Y.Z, a p2 folder or a zip")
    ap.add_argument("--base", metavar="BUILD", help="the build to compare with")
    ap.add_argument("--saved-base", type=Path, metavar="FILE", help="an observation written by --record; --base is scanned when it cannot be used")
    ap.add_argument("--record", type=Path, metavar="FILE", help="compare nothing, keep the observation of --head in this file")
    ap.add_argument("--head-name", default="", help="how the result names the build under test, such as a commit")
    ap.add_argument("--base-name", default="", help="how the result names the baseline")
    ap.add_argument("--run", default="", help="an identifier the result repeats, so that a result of another run is not taken for this one")
    ap.add_argument("--out", type=Path, default=HERE / "results" / "result.yaml", help="the result")
    ap.add_argument("--evidence", type=Path, metavar="DIR", help="keep raw answers and logs here, for this machine only: they are not filtered")
    ap.add_argument("--cache", type=Path, default=HERE / "cache", help="folder for downloads and copies of EDT")
    ap.add_argument("--budget", type=int, default=BUDGET, metavar="SECONDS", help="time for all attempts")
    args = ap.parse_args(argv)
    if not (args.record or args.base or args.saved_base):
        ap.error("nothing to compare with: give --base or --saved-base, or --record to keep the observation")
    return args


class Parser(argparse.ArgumentParser):
    def error(self, message: str) -> NoReturn:  # argparse ends with 2, and 2 means that the server failed
        self.print_usage(sys.stderr)
        self.exit(4, f"{self.prog}: error: {message}\n")


def main(argv: list[str] | None = None) -> int:
    for s in (sys.stdout, sys.stderr):
        s.reconfigure(encoding="utf-8", errors="replace")
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))  # otherwise EDT keeps running
    args = parsed(argv)
    scan = Scan(args)
    try:
        result = scan.run()
    except (Incomplete, release.Unavailable) as e:
        result = "incomplete"
        scan.write(result, not_compared=[{"code": str(e)}])
    except Exception as e:  # noqa: BLE001 - told by type and place: the text may quote an answer or a path
        scan.write("incomplete", not_compared=[{"code": "scanner-failed"}])
        frame = traceback.extract_tb(e.__traceback__)[-1]
        print(f"The scanner failed: {type(e).__name__} at {Path(frame.filename).name}:{frame.lineno}", flush=True)
        if args.evidence:
            (args.evidence / "scanner-failure.txt").write_text(traceback.format_exc(), encoding="utf-8")
        return 4
    print(f"Result: {result}", flush=True)
    return publish.EXIT[result]


if __name__ == "__main__":
    sys.exit(main())
