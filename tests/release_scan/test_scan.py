"""A run from its command line to its exit code, with the EDT replaced: what is written, printed and kept."""

from __future__ import annotations

import contextlib
import copy
import io
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import ci
import scan
from scanner import collect, compare, fixture, publish, release
from scanner.answer import Reader
from test_compare import TEXT, probe, seen, tool

CANARY = "CANARY-7f3a /home/user/secret"
PLANNED = [p["id"] for p in json.loads((collect.ROOT / "probes.json").read_text(encoding="utf-8"))]


def whole(**changed: dict) -> dict:
    return seen({i: changed.get(i, probe()) for i in PLANNED})


class Run(unittest.TestCase):
    def setUp(self) -> None:
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.box = Path(folder.name)
        self.out = self.box / "out" / "result.yaml"
        (self.box / "p2").mkdir()
        (self.box / "p2" / "p2.index").write_text("x", encoding="utf-8")
        self.sides: list[str] = []
        self.initialized: list[str] = []

    def scan(self, attempts: list, *more: str, base: bool = True, install: object = None) -> tuple[int, dict, str]:
        """(exit code, result, everything printed); `attempts` are handed out in the order the scan makes them."""
        left = list(attempts)

        def attempt(home: Path, *_: object) -> dict:
            self.assertTrue(self.out.is_file() and publish.read(self.out, "r1")["scan"]["result"] == "incomplete", "incomplete before the first attempt")  # type: ignore[index]
            self.assertIn(home.name, self.initialized, "a new EDT is initialized before its first attempt")
            self.sides.append(home.name)
            got = left.pop(0)
            if isinstance(got, Exception):
                raise got
            return copy.deepcopy(got)
        said = io.TextIOWrapper(io.BytesIO(), encoding="utf-8")  # reconfigurable, as the real ones
        argv = ["--edt", str(self.box), "--head", str(self.box / "p2"), "--out", str(self.out), "--run", "r1", "--cache", str(self.box / "cache"), *(["--base", str(self.box / "p2")] if base else []), *more]
        with mock.patch.object(collect, "attempt", attempt), mock.patch.object(collect, "initialize", lambda home, *_: self.initialized.append(home.name)), mock.patch.object(release, "with_plugin", install or (lambda _home, _site, dest, *_: dest / dest.name)), \
                mock.patch.object(scan.signal, "signal"), contextlib.redirect_stdout(said), contextlib.redirect_stderr(said):
            code = scan.main(argv)
        said.flush()
        self.assertEqual(left, [], "an attempt that was expected was not made")
        return code, publish.read(self.out, "r1") or {}, said.buffer.getvalue().decode("utf-8")  # type: ignore[attr-defined]

    def test_nothing_changed(self) -> None:
        code, result, _ = self.scan([whole(), whole()])
        self.assertEqual((code, result["scan"]["result"], result["changes"], result["not_compared"]), (0, "clean", [], []))
        self.assertEqual(result["for_information"], {"probes_compared": len(PLANNED)})
        self.assertEqual(self.sides, ["run-head", "run-base"])

    def test_a_run_that_compared_nothing_is_not_clean(self) -> None:
        nothing = seen({i: probe("not-offered", ()) for i in PLANNED})
        code, result, _ = self.scan([nothing, nothing])
        self.assertEqual((code, result["scan"]["result"], result["not_compared"]), (3, "incomplete", [{"code": "not-reached"}]))

    def test_a_lasting_change(self) -> None:
        bad = whole(list_projects=probe("refused", ()))
        code, result, _ = self.scan([bad, whole(), bad])
        self.assertEqual((code, result["scan"]["result"]), (1, "changes"))
        self.assertEqual(result["changes"], [{"code": "now-refused", "tool": "t", "probe": "list_projects"}])
        self.assertEqual(self.sides, ["run-head", "run-base", "run-head"])
        self.assertEqual(self.initialized, ["run-head", "run-base"])

    def test_a_change_next_to_what_the_old_build_does_not_repeat(self) -> None:
        text = lambda *parts: {"content": [{"type": "text", "text": "\n\n".join(parts) + "\n"}]}  # noqa: E731
        said = lambda ms, found: text("# Summary", f"Took {ms} ms.\nFound {found} files.")  # noqa: E731
        table = lambda *rows: "\n".join(("| Name | N |", "|---|---|", *(f"| {name} | {n} |" for name, n in rows)))  # noqa: E731
        tables = lambda one, two: text("# One", table(*one), "# Two", table(*two))  # noqa: E731
        a, b = ("A", 1), ("B", 2)
        rows = lambda lines, n=(1, 2), message="Error": {"structuredContent": {"rows": [{"id": i, "line": line, "message": message, "children": [{"name": "x", "n": n[0]}, {"name": "y", "n": n[1]}]} for i, line in enumerate(lines)]}}  # noqa: E731
        event = lambda sent, copied: {"structuredContent": {"occurrenceId": sent}, "content": [{"type": "text", "text": json.dumps({"occurrenceId": copied})}]}  # noqa: E731
        summary = ("# Summary", "Found 3 files.")
        every, whole_rows = ("", "unordered", "page"), ("", "unordered")  # a page is compared by the number of its rows and their columns only
        for name, forms, base, head in (
            ("a sentence next to one that varies", every, (said(17, 2), said(18, 2)), (said(17, 3), said(18, 3))),
            ("the pairs of a table next to one whose rows change places", whole_rows, (tables((a, b), (a, b)), tables((b, a), (a, b))), (tables((a, b), (("A", 2), ("B", 1))), tables((b, a), (("A", 2), ("B", 1))))),
            ("a nested list in rows whose lines change places", whole_rows, (rows((5, 6)), rows((6, 5))), (rows((5, 6), (2, 1)), rows((6, 5), (2, 1)))),
            ("a first number in rows whose lines change places", whole_rows, (rows((5, 6)), rows((6, 5))), (rows((5, 6), message="Error 8"), rows((6, 5), message="Error 8"))),
            ("a value that varies in the copy alone", every, (event("a", "a"), event("b", "b")), (event("a", "b"), event("b", "c"))),
            ("a first item without a label", every, (text(*summary),) * 2, (text(*summary, "- New data"),) * 2),
        ):
            for form in forms:
                with self.subTest(name, form=form):
                    answered = lambda turns: whole(list_projects=probe()) | {"probes": {**whole()["probes"], "list_projects": compare.merge([{**probe(facts=()), **Reader().read(one, form, frozenset({"occurrenceId"}))} for one in turns])}}  # noqa: E731
                    code, result, _ = self.scan([answered(head), answered(base), answered(head[::-1])])
                    self.assertEqual((code, result["scan"]["result"], [(row["code"], row["probe"]) for row in result["changes"]]), (1, "changes", [(row["code"], "list_projects") for row in result["changes"]]))
                    code, result, _ = self.scan([answered(base[::-1]), answered(base)])
                    self.assertEqual((code, result["scan"]["result"]), (0, "clean"), "the old build against itself")

    def test_a_change_that_went_away_is_not_a_clean_result(self) -> None:
        code, result, _ = self.scan([whole(list_projects=probe("refused", ())), whole(), whole()])
        self.assertEqual((code, result["scan"]["result"], result["changes"]), (3, "incomplete", []))
        self.assertEqual(result["not_compared"], [{"code": "not-repeated", "tool": "t", "probe": "list_projects"}])

    def test_a_server_that_fails_twice(self) -> None:
        down = collect.cut("server-not-started")
        code, result, _ = self.scan([down, whole(), down])
        self.assertEqual((code, result["scan"]["result"]), (2, "server-failure"))
        self.assertEqual(result["changes"], [{"code": "server-not-started"}])

    def test_a_server_that_fails_once(self) -> None:
        code, result, _ = self.scan([collect.cut("server-not-started"), whole(), whole()])
        self.assertEqual((code, result["scan"]["result"]), (3, "incomplete"))
        self.assertEqual({r["code"] for r in result["not_compared"]}, {"server-not-started", "server-unstable"})

    def test_a_baseline_that_fails_twice_is_no_finding(self) -> None:
        code, result, _ = self.scan([whole(), collect.cut("no-answer", "ask", "t"), collect.cut("server-down", "ask", "t")])
        self.assertEqual((code, result["not_compared"], result["changes"]), (3, [{"code": "baseline-failed"}], []))

    def test_a_build_that_cannot_be_prepared(self) -> None:
        def broken(*_: object) -> None:
            raise release.Unavailable("plugin-not-installed")
        code, result, _ = self.scan([], install=broken)
        self.assertEqual((code, result["not_compared"]), (3, [{"code": "plugin-not-installed"}]))

    def test_a_kept_baseline(self) -> None:
        kept = self.box / "kept.json"
        code, result, _ = self.scan([whole()], "--record", str(kept), base=False)
        self.assertEqual((code, result["scan"]["result"]), (0, "recorded"))
        self.sides = []
        self.assertEqual(self.scan([whole()], "--saved-base", str(kept), "--base-name", "abc123")[0], 0)
        self.assertEqual(self.sides, ["run-head"], "the baseline build is not scanned again")
        saved = json.loads(kept.read_text(encoding="utf-8"))
        for name, spoil in {"cut short": lambda o: o.update(complete=False), "another scanner": lambda o: o["identity"].update(scanner="x"), "another EDT": lambda o: o["identity"].update(edt="1.0"),
                            "another set of bundles": lambda o: o["identity"].update(bundles="x"),
                            "another Java": lambda o: o["identity"].update(java="17"), "a probe missing": lambda o: o["probes"].pop(PLANNED[0]), "no tools": lambda o: o.update(tools={}), "not an object": None}.items():
            with self.subTest(name):
                other = copy.deepcopy(saved)
                if spoil:
                    spoil(other)
                kept.write_text(json.dumps(other if spoil else []), encoding="utf-8")
                self.sides = []
                self.assertEqual(self.scan([whole(), whole()], "--saved-base", str(kept))[0], 0)
                self.assertEqual(self.sides, ["run-head", "run-base"])
        kept.write_text('{"complete": tr', encoding="utf-8")
        code, result, _ = self.scan([whole()], "--saved-base", str(kept), base=False)
        self.assertEqual((code, result["not_compared"]), (3, [{"code": "baseline-missing"}]))

    def test_an_attempt_cut_short_is_not_kept(self) -> None:
        kept = self.box / "kept.json"
        code, result, _ = self.scan([collect.cut("no-answer", "ask", "t")] * 2, "--record", str(kept), base=False)
        self.assertEqual((code, result["scan"]["result"], kept.exists()), (3, "incomplete", False))

    def test_the_scanner_breaking_is_code_4(self) -> None:
        code, result, said = self.scan([ValueError(CANARY)])
        self.assertEqual((code, result["not_compared"]), (4, [{"code": "scanner-failed"}]))
        self.assertIn("ValueError at ", said)
        self.assertNotIn("CANARY", said)

    def test_a_wrong_option_is_not_taken_for_a_server_failure(self) -> None:
        done = subprocess.run([sys.executable, str(collect.ROOT / "scan.py"), "--nope"], capture_output=True)
        self.assertEqual(done.returncode, 4)

    def test_nothing_the_server_said_leaves_the_machine(self) -> None:
        """A canary in every text a server or a log controls; every published channel is searched for it."""
        def poisoned() -> dict:
            lines = self.box / "o.jsonl"
            tools = compare.sealed({CANARY: tool({CANARY: TEXT}), "t": {**tool({"a": {**TEXT, "description": CANARY, "enum": [CANARY]}, CANARY: TEXT}, (CANARY,)), "description": CANARY}})
            facts = [{"kind": "tools", "tools": tools}]
            for turn in (1, 2):
                facts += [{"kind": "probe", "turn": turn, "tool": CANARY, "wrote": True, **self.read(), "id": i, "outcome": "ok"} for i in PLANNED]
            lines.write_text("\n".join(json.dumps(f) for f in [*facts, {"kind": "end"}]), encoding="utf-8")
            return collect.record(lines, "", lambda: True)
        kept = self.box / "kept.json"
        _, recorded, said = self.scan([poisoned()], "--record", str(kept), base=False)
        text = kept.read_text(encoding="utf-8").replace(f'"tool":{json.dumps(CANARY)}', "")  # the name comes from probes.json, not from the server
        self.assertNotIn("CANARY", text + said + json.dumps(recorded))
        code, result, said = self.scan([poisoned(), whole(), poisoned()], "--head-name", CANARY, "--base-name", CANARY)
        self.assertEqual((code, result["scan"]["result"]), (1, "changes"))
        self.assertNotIn("CANARY", self.out.read_text(encoding="utf-8") + said)
        summary = self.box / "summary.md"
        with mock.patch.dict("os.environ", {"GITHUB_STEP_SUMMARY": str(summary)}), contextlib.redirect_stdout(io.StringIO()) as shown:
            ci.main(["finish", "--out", str(self.out), "--run", "r1"])
        self.assertNotIn("CANARY", shown.getvalue() + summary.read_text(encoding="utf-8"))

    @staticmethod
    def read() -> dict:
        from scanner.answer import Reader
        return {**Reader().read({"content": [{"type": "text", "text": f"# {CANARY}\n\n**{CANARY}:** {CANARY}\n\n| {CANARY} |\n|---|\n| {CANARY} |\n\n{CANARY}\n"}], "structuredContent": {CANARY: CANARY, "error": CANARY}}), "log": []}


class Published(unittest.TestCase):
    def setUp(self) -> None:
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.out = Path(folder.name) / "result.yaml"

    def finish(self, tests: str = "success") -> tuple[str, str]:
        with contextlib.redirect_stdout(io.StringIO()) as said:
            self.assertEqual(ci.main(["finish", "--out", str(self.out), "--run", "r1", "--tests", tests]), 0)
        return publish.read(self.out, "r1")["scan"]["result"], said.getvalue()  # type: ignore[index]

    def test_a_result_that_cannot_be_trusted_is_incomplete(self) -> None:
        clean = publish.document("clean", run="r1")
        for name, text in {"missing": None, "cut short": clean[:-len("complete: true\n")], "in the middle of a line": clean[:60], "empty": "", "of another run": publish.document("clean", run="r0"),
                           "without a run": publish.document("clean"), "not of this scan": "scan: clean\ncomplete: true\n", "an unknown result": clean.replace('"clean"', '"fine"')}.items():
            with self.subTest(name):
                self.out.unlink(missing_ok=True)
                if text is not None:
                    self.out.write_text(text, encoding="utf-8")
                result, said = self.finish()
                self.assertEqual(result, "incomplete")
                self.assertIn("::warning", said)

    def test_what_a_result_says_in_the_checks(self) -> None:
        for result, warns in {"clean": False, "recorded": False, "changes": True, "incomplete": True, "server-failure": True}.items():
            with self.subTest(result):
                publish.write(self.out, publish.document(result, run="r1", changes=[{"code": "now-refused", "tool": "t", "probe": "p"}] if result == "changes" else []))
                told, said = self.finish()
                self.assertEqual((told, "::warning" in said), (result, warns))

    def test_a_scanner_that_fails_its_own_tests_proves_nothing(self) -> None:
        for outcome in ("failure", "skipped", "cancelled"):
            publish.write(self.out, publish.document("clean", run="r1"))
            self.assertEqual(self.finish(outcome)[0], "incomplete")

    def test_only_listed_codes_and_plain_names_are_written(self) -> None:
        with self.assertRaises(ValueError):
            publish.row({"code": CANARY})
        with self.assertRaises(ValueError):
            publish.document("fine")
        row = publish.row({"code": "now-refused", "tool": CANARY, "parameter": "<b>", "probe": "a b", "mark": CANARY, "actual": CANARY})
        self.assertEqual(row, {"code": "now-refused", "tool": "(unprintable)", "parameter": "(unprintable)", "probe": "(unprintable)"})

    def test_the_file_is_yaml_of_json_values(self) -> None:
        text = publish.document("changes", run="r1", identity={"head": {"name": "abc", "edt": "28.0.0", "path": CANARY}, "probes": 3},
                                changes=[{"code": "value-changed", "tool": "t", "probe": "p", "lost": 1}], contract=[{"code": "tool-removed", "tool": "u"}], counts={"tools_added": 2, "secret": 1})
        self.assertEqual(text.splitlines()[1:], ['scan: {"result": "changes", "run": "r1", "head": {"name": "abc", "edt": "28.0.0"}, "probes": 3}',
                                                 "changes:", '  - {"code": "value-changed", "tool": "t", "probe": "p", "lost": 1}', "contract:", '  - {"code": "tool-removed", "tool": "u"}',
                                                 "not_compared: []", 'for_information: {"tools_added": 2}', "complete: true"])


class Builds(unittest.TestCase):
    def setUp(self) -> None:
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.box = Path(folder.name)

    def test_a_release_is_checked_on_every_use(self) -> None:
        import hashlib
        import zipfile
        packed = io.BytesIO()
        with zipfile.ZipFile(packed, "w") as z:
            z.writestr("p2.index", "x")
        good, asked = packed.getvalue(), []
        sums = f"{hashlib.sha256(good).hexdigest()}  MCP-EDT.v1.2.3.zip\n{'0' * 64}  other-MCP-EDT.v1.2.3.zip\n"

        def fetch(url: str) -> bytes:
            asked.append(url.rsplit("/", 1)[1])
            return sums.encode() if url.endswith("SHA256SUMS") else good
        with mock.patch.object(release, "fetch", fetch):
            site, _ = release.plugin("v1.2.3", self.box)
            self.assertTrue((site / "p2.index").is_file())
            (site / "p2.index").write_text("changed", encoding="utf-8")
            release.plugin("1.2.3", self.box)
            self.assertEqual((site / "p2.index").read_text(encoding="utf-8"), "x", "unpacked again from the checked archive")
            self.assertEqual(asked, ["SHA256SUMS", "MCP-EDT.v1.2.3.zip", "SHA256SUMS"])
            (self.box / "MCP-EDT.v1.2.3.zip").write_bytes(b"damaged")
            release.plugin("1.2.3", self.box)
            sums = sums.replace(sums[:8], "deadbeef")
            with self.assertRaisesRegex(release.Unavailable, "release-checksum-mismatch"):
                release.plugin("1.2.3", self.box)

    def test_a_kept_edt_is_used_only_if_it_would_be_installed_the_same_way(self) -> None:
        home = self.box / "edt-2026.2" / "eclipse"
        (home / "plugins").mkdir(parents=True)
        (home / "plugins" / "com._1c.g5.v8.dt.core_28.0.0.v1.jar").touch()
        java = self.box / "jdk"
        java.mkdir()
        (java / "release").write_text('JAVA_VERSION="25.0.1"\n', encoding="utf-8")
        with mock.patch.object(release, "fetch", side_effect=OSError), contextlib.redirect_stdout(io.StringIO()):
            for spoil in (None, "java", "units", "edt"):
                ready = {"eclipse": release.ECLIPSE_SHA512, "repositories": release.repos("2026.2"), "units": release.IUS, "java": "25",
                         "machine": f"{release.platform.system()}-{release.platform.machine()}", "edt": "28.0.0.v1"}
                if spoil:
                    ready[spoil] = "other"
                (self.box / "edt-2026.2" / "ready").write_text(json.dumps(ready), encoding="utf-8")
                if spoil is None:
                    self.assertEqual(release.base("2026.2", java, self.box, 1e18), home)
                else:
                    with self.assertRaises(release.Unavailable):
                        release.base("2026.2", java, self.box, 1e18)

    def test_an_installation_past_its_limit_is_stopped(self) -> None:
        with open(self.box / "log", "wb") as log:
            self.assertIsNone(release.limited([sys.executable, "-c", "import time; time.sleep(60)"], log, 1))

    def test_the_fixture_is_the_one_its_manifest_lists(self) -> None:
        listed = (collect.ROOT / "scanner" / "fixture.sha256").read_text(encoding="utf-8")
        self.assertEqual(fixture.manifest(), listed, "after a deliberate change run scanner/fixture.py: every kept baseline is scanned anew then")


if __name__ == "__main__":
    unittest.main()
