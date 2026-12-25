#!/usr/bin/env python3
"""EDT-MCP release scan: what broke in tools, parameters, answers and writes to the project.

  python scan.py --edt "C:\\1C\\1CE\\components\\1c-edt-2027.1.0-x86_64"     check the plugin already installed in this EDT
  python scan.py --edt DIR --release 2.33.0 --baseline 2.32.1           install two releases into copies of EDT and compare
  python scan.py --edt DIR --site ./repository --name main              your own plugin build (p2 folder or zip)
  python scan.py --edt DIR --site ./pr --baseline-site ./master         one build against another: what the first one changes
"""

from __future__ import annotations

import argparse
import http.client
import json
import re
import shutil
import signal
import sys
import tempfile
import time
import traceback
import urllib.error
import zipfile
from pathlib import Path

if sys.version_info < (3, 9):
    sys.exit("Python 3.9 or newer is required.")

from scanner import checks, edits, extras, http_checks, model, release, report, selftest, static_java
from scanner.client import Hung
from scanner.edt import Edt, NoServer
from scanner.effects import DEMO, EXT
from scanner.lab import Lab

HERE = Path(__file__).resolve().parent
SCAN_LIMIT = 40 * 60  # seconds of calls for one scan; a normal one takes a few minutes


def known() -> list[dict]:
    return json.loads((HERE / "known_issues.json").read_text(encoding="utf-8"))


class Unavailable(Exception):
    """The version to compare with could not be downloaded or installed."""


class Abort(Exception):
    """Nothing more to check: the reference configuration did not load."""


def files(edt: Edt) -> None:
    """The reference dump, the extension and the logs in the allowed folder scan."""
    for folder, content in (("cf", model.dump_files()), ("cfe", model.extension_files()), ("old", {"Configuration.xml": model.OLD_DUMP}), ("", model.event_log()), ("", model.tech_log())):
        for rel, body in content.items():
            p = edt.files / folder / rel
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_bytes(body if isinstance(body, bytes) else body.encode("utf-8"))


def scan(home: Path, java: Path | None, source: Path | None, name: str, keep: bool, quick: bool) -> dict:
    started = time.monotonic()
    box = Path(tempfile.mkdtemp(prefix="release-scan-")).resolve()
    edt = Edt(home, box / "ws", java)
    try:
        print(f"Starting EDT from {home}", flush=True)
        try:
            try:
                edt.wait()
            except NoServer:
                if not edt.port_taken():
                    raise
                print("The port was taken between choosing it and starting EDT: starting again on another one", flush=True)
                shutil.rmtree(box / "ws", ignore_errors=True)
                edt = Edt(home, box / "ws", java)
                edt.wait()
            edt.client.deadline = time.monotonic() + SCAN_LIMIT
        except (NoServer, Hung) as e:
            lab = Lab(edt.client, known())
            lab.add("server.start", "EDT starts the MCP server", False, area="tool", sev="crit", cause="server-down", table="Workspace", expected="the server responds on /health", actual=str(e))
            return report.build(lab, {"tools": {}}, name or "?", release.channel_of(home, ""), time.monotonic() - started)
        files(edt)
        lab = Lab(edt.client, known())
        version, channel = name or "?", release.channel_of(home, "")
        try:
            return scan_body(lab, edt, home, java, source, name, quick, started)
        except Hung as e:  # before the steps: while loading the reference configuration
            lab.add("server.hung", "EDT responds to calls", False, area="tool", sev="crit", cause="server-down", table="Workspace", expected="an answer to one of two calls in a row", actual=str(e))
            return report.build(lab, {"tools": {}}, version, channel, time.monotonic() - started)
    finally:
        edt.stop()
        if keep:
            print(f"Temporary folder kept: {box}")
        else:
            shutil.rmtree(box, ignore_errors=True)


def scan_body(lab: Lab, edt: Edt, home: Path, java: Path | None, source: Path | None, name: str, quick: bool, started: float) -> dict:
    st = lab.call("get_server_status").d
    version, build = st.get("pluginVersion") or "", st.get("edtVersion") or ""
    if not build.startswith("2"):  # old releases report the Eclipse version instead of the EDT one
        build = next((p.name.split("_")[-1].removesuffix(".jar") for p in sorted((home / "plugins").glob("com._1c.g5.v8.dt.core_*"))), build)
    channel = release.CHANNELS.get(build.split(".")[0], build)
    print(f"  plugin {version}, EDT {channel} ({build}), tools: {len(lab.schema)}", flush=True)

    def load(project: str, folder: str, **more: str) -> object:
        a = lab.call("import_configuration_from_xml", {"projectName": project, "importPath": folder, "waitSeconds": 45, **({} if more else {"platformVersion": "8.5.1"}), **more}, again=True)
        if not a.error and not edits.Project(lab, edt, project).ready():  # the import can answer while it is still running
            a.error = True
            a.text += f"\nThe project {project} did not become ready."
        return a
    a = load(DEMO, "scan/cf")
    if a.error and "does not exist" in a.text:
        lab.root = str(edt.files)
        a = load(DEMO, "scan/cf")
    lab.add("import.demo", "The reference configuration is loaded from XML", not a.error, tool="import_configuration_from_xml", param="importPath", area="edit", sev="crit", cause="answer-error", call=a, expected="project Demo is ready")
    if a.error:
        print("EDT did not load the reference configuration. It needs support for platform 8.5.1: if this EDT does not have it, install it as an EDT component. Tool answer: " + a.text[:700], flush=True)
        if not edt.alive():  # one unanswered call is not yet a hang, so the crash is told here
            lab.add("server.alive", "EDT responds after loading the reference configuration", False, area="tool", sev="crit", cause="server-down", table="Workspace", expected="the server responds on /health", actual="no response")
        checks.contract(lab)
        return report.build(lab, {"tools": {}}, name or version, channel, time.monotonic() - started)
    a = load(EXT, "scan/cfe", baseProjectName=DEMO)
    lab.add("import.extension", "The extension is loaded from XML", not a.error, tool="import_configuration_from_xml", param="baseProjectName", area="edit", cause="answer-error", call=a, expected="project DemoExt is ready")
    tags = edt.ws / DEMO / ".settings/metadata-tags.yaml"
    tags.parent.mkdir(exist_ok=True)
    tags.write_text(model.TAGS, encoding="utf-8")
    if not edits.Project(lab, edt, DEMO).ready():  # the checks below would read a project still being rebuilt
        lab.add("scanner.ready.tags", "The reference project is ready after the tag file is written", False, area="tool", sev="crit", cause="scanner-crash",
                table="Workspace", expected=f"project {DEMO} is ready", actual="it did not become ready")
    time.sleep(3)  # background EDT checks are still adding markers

    def step(title: str, *run: object) -> None:
        run_step(lab, edt, title, *run)
    w = edits.Project(lab, edt, edits.W)
    try:
        step("answers", *[lambda f=f: f(lab) for f in (checks.base, checks.params, checks.negative, checks.objects, checks.properties, checks.forms, checks.modules, checks.calls, checks.queries, checks.extension, checks.descriptions)], lambda: selftest.run(lab), lambda: http_checks.run(lab, edt.port), lambda: extras.run(lab))
        if not quick:
            step("code edits and renames", lambda: load(edits.W, "scan/cf"), lambda: edits.modules(lab, w), lambda: edits.debug(lab, w), lambda: edits.fresh(lab, w))
            step("renames in a row", lambda: load("Race", "scan/cf"), lambda: edits.rename(lab, edits.Project(lab, edt, "Race")), lambda: edits.race(lab, edits.Project(lab, edt, "Race")))
            step("objects and forms", lambda: edits.kinds(lab, w), lambda: edits.structure(lab, w, edt), lambda: edits.formwork(lab, w))
            step("export, projects, extension, git", lambda: edits.projects(lab, edt, load), lambda: edits.adopt(lab, edt, EXT), lambda: edits.git(lab, edt))
            step("properties", lambda: load("Props", "scan/cf"), lambda: edits.properties(lab, edits.Project(lab, edt, "Props")))
    except Hung as e:
        lab.add("server.hung", "EDT responds to calls", False, area="tool", sev="crit", cause="server-down", table="Workspace", expected="an answer to one of two calls in a row", actual=str(e))
    except ConnectionError:
        pass
    checks.contract(lab)
    checks.uncovered(lab)
    bad = sorted(x for x in set(edt.errors()) if "Infobase connection" not in x)  # there is no 1C server, as intended
    place = lambda b: re.search(r" ← \S*?([A-Z][\w$]*\.[\w$]+)\(", b)  # noqa: E731
    for x in {re.split(r"[:\s]", b)[0].rsplit(".", 1)[-1] + ("." + place(b)[1] if place(b) else ""): b for b in bad}.items():  # type: ignore[index]
        lab.add(f"log.{x[0]}", f"{x[0]} in the EDT log", False, area="source", sev="minor", cause="log-errors", table="Workspace", expected="no exceptions", actual=x[1])
    if not bad:
        lab.add("log.errors", "The plugin writes no exceptions to the EDT log", True, area="source", table="Workspace", expected="no exceptions")
    static = static_java.run(source, lab.schema) if source else {"tools": {}}
    return report.build(lab, static, name or version, channel, time.monotonic() - started)


def run_step(lab: Lab, edt: Edt, title: str, *run: object) -> None:
    """One step of the scan: a broken part is a check failure; a server that went down ends the scan."""
    t = time.monotonic()
    for n, f in enumerate(run):
        try:
            f()  # type: ignore[operator]
        except (Hung, SystemExit, KeyboardInterrupt):
            raise
        except Exception as e:  # noqa: BLE001 - a step broken by a new kind of answer is a failure, not a reason to stop the scanner
            if isinstance(e, ConnectionError) and not edt.alive():
                server_gone(lab, title)  # recorded now: the server may answer again a moment later
                raise ConnectionError(title) from e
            where = getattr(f, "__name__", "")
            lab.add(f"scanner.{title}.{n}", f"Step '{title}' ran to the end", False, area="tool", sev="crit", cause="scanner-crash", table="Workspace",
                    expected="the step is completed", actual=f"{where} {type(e).__name__}: {e}\n" + "".join(traceback.format_exc().splitlines(True)[-6:]))
    print(f"  {title}: {time.monotonic() - t:.0f} s", flush=True)
    if not edt.alive():
        server_gone(lab, title)
        raise ConnectionError(title)


def server_gone(lab: Lab, title: str) -> None:
    lab.add("server.alive", f"EDT responds after step '{title}'", False, area="tool", sev="crit", cause="server-down", table="Workspace", expected="the server responds on /health", actual="no response")


def save(rep: dict, diff: dict | None, folder: Path) -> list[Path]:
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "report.json").write_text(json.dumps(rep, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    (folder / "summary.txt").write_text(report.summary(rep, diff) + "\n", encoding="utf-8")
    report.html(rep, diff, folder / "report.html")
    return report.drafts(rep, diff, folder / "new_issues")


def main() -> int:
    for s in (sys.stdout, sys.stderr):
        s.reconfigure(encoding="utf-8", errors="replace")
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))  # otherwise EDT keeps running
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--edt", type=Path, help="folder of the installed 1C:EDT that contains 1cedt; optional on Linux x86_64")
    ap.add_argument("--edt-version", default="2026.2", metavar="2026.2", help="which EDT to download if --edt is not given, and which update site to use")
    ap.add_argument("--java", type=Path, help="JDK 25 folder; needed only if EDT is built on top of plain Eclipse")
    ap.add_argument("--release", metavar="X.Y.Z|latest", help="plugin release to install into a copy of EDT")
    ap.add_argument("--site", type=Path, help="your own plugin build: p2 folder or MCP-EDT.*.zip")
    ap.add_argument("--source", type=Path, help="plugin sources for the Code column; downloaded automatically for releases")
    ap.add_argument("--name", default="", help="report name; the plugin version by default")
    ap.add_argument("--baseline", metavar="X.Y.Z|report.json|no", help="what to compare with: a release, an existing report or no; the previous release by default if --release or --site is given")
    ap.add_argument("--baseline-site", type=Path, help="a plugin build to compare with (p2 folder or zip); with --baseline report.json, scanned only if that report is missing or was saved by another version of the scanner")
    ap.add_argument("--baseline-source", type=Path, help="sources of the --baseline-site build for the Code column")
    ap.add_argument("--baseline-name", default="baseline", help="report name of the --baseline-site build")
    ap.add_argument("--quick", action="store_true", help="answers only, no writes to the project")
    ap.add_argument("--out", type=Path, default=HERE / "results", help="folder for reports")
    ap.add_argument("--cache", type=Path, default=HERE / "cache", help="folder for downloads and copies of EDT")
    ap.add_argument("--fresh", action="store_true", help="scan the previous version again even if its report already exists")
    ap.add_argument("--keep", action="store_true", help="do not delete the temporary folder")
    args = ap.parse_args()
    args.out, args.cache = args.out.resolve(), args.cache.resolve()
    java = args.java.resolve() if args.java else None
    home = args.edt.resolve() if args.edt else None
    if home is None:
        home = release.base(args.edt_version, java, args.cache)
        args.release = args.release or ("" if args.site else "latest")

    args.edt_version = release.channel_of(home, args.edt_version)

    def prepared(version: str) -> tuple[Path, Path]:
        plugin = release.site(version, args.cache)
        return release.with_plugin(home, args.edt_version, plugin, version, java, args.cache), release.source(version, args.cache)

    def built(site: Path, version: str) -> Path:
        site = site.resolve()
        if site.is_file():
            box = args.cache / f"site-{site.stem}-{version}"
            shutil.rmtree(box, ignore_errors=True)
            zipfile.ZipFile(site).extractall(box)
            site = box
        shutil.rmtree(args.cache / f"{version}-on-{args.edt_version}", ignore_errors=True)  # a rebuilt plugin under the same name
        return release.with_plugin(home, args.edt_version, site, version, java, args.cache)

    version = ""
    if args.site:
        version = args.name or "local-build"
        target, source = built(args.site, version), args.source
    elif args.release:
        version = release.published() if args.release == "latest" else args.release.lstrip("v")
        target, source = prepared(version)
    else:
        target, source = home, args.source
    run = lambda: scan(target, java, source.resolve() if source else None, args.name or version, args.keep, args.quick)  # noqa: E731

    rep = run()  # before the previous version: a crashed build is visible without a comparison
    base, gaps = None, []
    try:
        base = previous(args, version, java, prepared, built)
    except Unavailable as e:
        gaps.append(f"Nothing to compare with. {e}")
    rep, diff, down, broken = recheck(rep, base, run)
    gaps += gaps_of(rep, base)
    rep["verdict"]["gaps"] = gaps  # shown on the map too
    folder = args.out / (re.sub(r"[^\w.-]", "_", rep["version"]) + ("-quick" if args.quick else ""))
    new = save(rep, diff, folder)
    result = report.result(rep, base, diff)
    (folder / "result.yaml").write_text(report.yaml(result), encoding="utf-8")
    print()
    print(report.summary(rep, diff))
    print(f"\nReport: {folder / 'report.html'}")
    print(f"Result: {folder / 'result.yaml'} ({result['scan']['result']})")
    if new:
        print(f"Issue drafts for new causes ({len(new)}): {folder / 'new_issues'}")
    for text in gaps:
        print(f"Not everything was checked: {text}")
    for i, text in rep["verdict"]["problems"].items():
        print(f"Problem: {i}: {text}")
    for c in result["unstable"]:
        print(f"Happened in one run of two: {c['id']}: {c['actual']}")
    return 2 if down else 1 if broken else 3 if gaps else 0


def gaps_of(rep: dict, base: dict | None) -> list[str]:
    """What was not checked: a broken step or self-check, a reference configuration that did not load, a previous version cut short."""
    gaps = [("The scanner's self-check failed: " if c["cause"] == "scanner" else "") + f"{c['title']}. {c['actual']}"
            for c in rep["checks"] if (c["cause"] in ("scanner-crash", "scanner") or c["id"] == "import.demo") and c["status"] == "fail"]
    if base and cut_short(base):
        gaps.append(f"The previous version {base['version']} did not run to the end or failed the scanner's self-check, so the comparison is incomplete")
    return gaps


def recheck(rep: dict, base: dict | None, run: object) -> tuple[dict, dict | None, list[str], dict[str, str]]:
    """A run with problems is repeated once, to rule out chance: (report, diff, down, problems)."""
    diff = report.compare(rep, base) if base else None
    down, broken = problems(rep, base, diff)
    if down or broken or cut_short(rep):  # an incomplete run is confirmed too: a step may break by chance
        print(f"Problems: {len(down) + len(broken)}; the run is {'incomplete' if cut_short(rep) else 'complete'}. Running again to rule out chance.", flush=True)
        again = run()  # type: ignore[operator]
        down_again = problems(again, base, None)[0]
        if down and not down_again:
            rep, again = again, rep  # show the run that reached the end
        if down or down_again:
            report.crashed(rep, again)  # an interrupted run cannot recheck the rest
        else:
            report.confirm(rep, again)  # a retry that did not reach the end clears only what it passed
        diff = report.compare(rep, base) if base else None
        if diff and not (down or down_again):
            report.confirm_schema(diff, report.compare(again, base))  # type: ignore[arg-type]
        down, broken = problems(rep, base, diff)
    return rep, diff, down, broken


def previous(args: argparse.Namespace, version: str, java: Path | None, prepared: object, built: object) -> dict | None:
    """The report of the version to compare with; None if no comparison was requested."""
    if args.baseline == "no" or not (args.baseline or args.release or args.site):
        return None
    if args.baseline and args.baseline.endswith(".json"):
        path = Path(args.baseline)
        try:
            given = json.loads(path.read_text(encoding="utf-8")) if path.is_file() else None
        except ValueError:
            given = None
        if given and given.get("scanner") == report.scanner_id():
            return given
        why = "is missing or unreadable" if given is None else "was saved by another version of the scanner"
        if not args.baseline_site:
            if given is None:
                raise Unavailable(f"{args.baseline} {why}")
            print(f"Warning: {args.baseline} {why}: checks it did not run count as new.", flush=True)
            return given
        print(f"{args.baseline} {why}: scanning the baseline build.", flush=True)
    try:
        if args.baseline_site:
            prev = args.baseline_name
            ready = args.out / (prev + ("-quick" if args.quick else "")) / "report.json"
            old_home, old_source = built(args.baseline_site, prev), args.baseline_source.resolve() if args.baseline_source else None  # type: ignore[operator]
        else:
            prev = (args.baseline or release.published(None if args.site else version)).lstrip("v")
            ready = args.out / (prev + ("-quick" if args.quick else "")) / "report.json"
            if ready.is_file() and not args.fresh:
                try:
                    cached = json.loads(ready.read_text(encoding="utf-8"))
                except ValueError:  # written only in part: scanned again
                    cached = None
                if cached and cached.get("scanner") != report.scanner_id():
                    print(f"The saved report of {prev} was made by another version of the scanner: scanning it again.", flush=True)
                elif cached and not cut_short(cached):
                    return cached  # a report cut short is scanned again
            old_home, old_source = prepared(prev)  # type: ignore[operator]
    except (SystemExit, OSError, urllib.error.URLError, ValueError, http.client.HTTPException) as e:
        raise Unavailable(str(e.code if isinstance(e, SystemExit) else e)) from e
    base = scan(old_home, java, old_source, prev, args.keep, args.quick)
    if cut_short(base) and base["seconds"] < SCAN_LIMIT / 4:
        # a single failure of the previous version would leave nothing to compare with; a version that used up a
        # quarter of the time limit is not scanned a second time
        print(f"The scan of {prev} was cut short: scanning it again", flush=True)
        try:
            again = scan(old_home, java, old_source, prev, args.keep, args.quick)
        except Exception as e:  # noqa: BLE001 - the first report still compares what it reached
            print(f"The second scan of {prev} broke: {type(e).__name__}: {e}", flush=True)
        else:
            base = fuller(base, again)
    save(base, None, ready.parent)
    return base


def fuller(first: dict, second: dict) -> dict:
    """Of two scans of one version, the one that compares more: a complete one, else the one with more checks."""
    if cut_short(first) != cut_short(second):
        return first if cut_short(second) else second
    return second if len(second["checks"]) >= len(first["checks"]) else first


cut_short = report.cut_short


def problems(rep: dict, base: dict | None, diff: dict | None) -> tuple[list[str], dict[str, str]]:
    """What this build broke: (server down, {id: what is wrong}). The result stays in rep["verdict"].

    Source code checks and checks that depend on machine speed do not count."""
    was = {c["id"]: c["status"] for c in base["checks"]} if base else {}
    by = {c["id"]: c for c in rep["checks"]}
    down = [c["id"] for c in rep["checks"] if report.server_down(c)]  # whatever the previous version did
    found = [(c["id"], f"the check broke on the answer, {c['actual'][:300]}") for c in rep["checks"]
             if c["cause"] == "scanner-crash" and c["status"] == "fail" and base and c["id"] not in was]  # with nothing to compare, a gap
    import_failed = any(c["id"] == "import.demo" and c["status"] == "fail" for c in rep["checks"])
    if import_failed and not down:
        found.append(("import.demo", "the reference configuration did not load, so almost nothing was checked"))
    if diff:
        found += [(i, "worked before and stopped working") for i in diff["regressed"] if by[i]["area"] != "source" and i not in down]
        if not cut_short(base):  # type: ignore[arg-type]
            # Both versions run the same checks, so a check only the new version has is one that is written only
            # when it fails (a property lost, a Java error shown to the user, a call that hung), unless its tool is new.
            tools = set(base["schema"])  # type: ignore[index]
            found += [(i, "failed, and the previous version did not") for i in diff["appeared"]
                      if by[i]["area"] != "source" and (by[i]["tool"] is None or by[i]["tool"] in tools) and not i.startswith(report.LUCK) and i not in down]
        found += [(s["id"], s["what"]) for s in diff["schema"] if s["bad"]]
        found += [(f["id"], "this part of the answer is gone") for f in diff["fields"]]
        if not down:  # after a crash almost nothing ran, and the cause is already named
            found += [(c["id"], "the check used to pass and now did not run") for c in diff["vanished"] if not c["id"].startswith(report.LUCK)]
    why: dict[str, str] = {}
    for i, text in found:
        why[i] = f"{why[i]}; {text}" if i in why else text
    rep["verdict"] = {"down": down, "problems": why}
    return down, why


if __name__ == "__main__":
    try:
        code = main()
    except SystemExit as exc:
        if exc.code in (0, None):
            raise
        if isinstance(exc.code, str):
            print(exc.code, file=sys.stderr)
        code = 4  # argparse exits with 2 on a wrong option, and 2 means the server went down
    except Exception:  # noqa: BLE001 - code 1 means a regression; a scanner failure must not be confused with it
        traceback.print_exc()
        code = 4
    sys.exit(code)
