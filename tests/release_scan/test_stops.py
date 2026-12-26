"""What stops a release and what does not. No EDT or network needed: python -m unittest discover tests/release_scan"""

from __future__ import annotations

import argparse
import copy
import http.server
import json
import os
import shutil
import tempfile
import threading
import time
import unittest
from pathlib import Path

import scan
import sys
from scanner import checks, edits, http_checks, release, report
from scanner import edt as scanner_edt
from scanner.client import Answer, Client, Hung
from scanner.lab import Lab, fields, shape
from unittest import mock


def check(cid: str, status: str = "pass", **kw) -> dict:
    return {"id": cid, "title": cid, "status": status, "tool": None, "param": None, "area": "answer", "sev": "major", "cause": cid, "actual": "", **kw}


def rep(version: str, *checks: dict) -> dict:
    schema = {"t": {"description": "", "required": ["q"], "write": False, "params": {p: {"type": "string", "description": "", "enum": []} for p in ("q", "tz")}}}
    answer = {"tool": "t", "args": {}, "answer": "{}", "fields": ["rows", "rows[].line", "rows[].path"]}
    return {"scanner": report.scanner_id(), "version": version, "edt": "2026.2", "calls": 1, "seconds": 1, "checks": [check("server.alive"), *checks], "schema": schema, "answers": {"t {}": answer}}


CRASH = dict(status="fail", cause="scanner-crash", actual="AttributeError", area="tool")


class Stops(unittest.TestCase):
    def setUp(self) -> None:
        self.old = rep("1.0.0", check("a"), check("b"), check("t.tz.type", tool="t", param="tz"))
        self.new = copy.deepcopy(self.old)
        self.new["version"] = "build"

    def why(self) -> dict:
        return scan.problems(self.new, self.old, report.compare(self.new, self.old))[1]

    def drop(self, cid: str) -> None:
        self.new["checks"] = [c for c in self.new["checks"] if c["id"] != cid]

    def test_same(self) -> None:
        self.assertEqual(self.why(), {})

    def test_a_check_written_only_on_failure_stops_when_the_previous_version_had_the_tool(self) -> None:
        self.new["checks"].append(check("set.Catalog.X.Comment", "fail", tool="t", area="edit"))
        self.assertEqual(set(self.why()), {"set.Catalog.X.Comment"})

    def test_a_failure_of_a_new_tool_or_against_a_cut_short_baseline_does_not_stop(self) -> None:
        self.new["checks"].append(check("contract.crash.new_tool", "fail", tool="new_tool", area="contract"))
        self.assertEqual(self.why(), {})
        self.new["checks"].append(check("set.Catalog.X.Comment", "fail", tool="t", area="edit"))
        self.old["checks"].append(check("import.demo", "fail"))
        self.new["checks"].append(check("import.demo", "fail"))
        self.assertEqual(set(self.why()), {"import.demo"}, "only the failed load itself")

    def test_a_reference_configuration_that_did_not_load_stops_even_with_nothing_to_compare(self) -> None:
        self.new["checks"].append(check("import.demo", "fail"))
        self.assertEqual(set(scan.problems(self.new, None, None)[1]), {"import.demo"})

    def test_a_check_broken_on_the_answer_does_not_stop_with_nothing_to_compare(self) -> None:
        self.new["checks"].append(check("x", **CRASH))
        self.assertEqual(scan.problems(self.new, None, None)[1], {})
        self.assertEqual(set(self.why()), {"x"}, "a new check broken on the answer stops when there is a baseline")

    def test_regressed(self) -> None:
        self.new["checks"][1]["status"] = "fail"
        self.assertEqual(set(self.why()), {"a"})

    def test_old_failure_does_not_stop(self) -> None:
        for r in (self.old, self.new):
            r["checks"][1]["status"] = "fail"
        self.assertEqual(self.why(), {})

    def test_timing_checks_do_not_stop(self) -> None:
        for r in (self.old, self.new):
            r["checks"].append(check("speed.t"))
        self.new["checks"][-1]["status"] = "fail"
        self.assertEqual(self.why(), {})
        self.drop("speed.t")
        self.assertEqual(self.why(), {})

    def test_a_call_that_hangs_is_a_problem_unless_it_hung_before(self) -> None:
        self.new["checks"].append(check("timeout.t", "fail", tool="t", area="tool"))
        self.assertEqual(set(self.why()), {"timeout.t"})
        self.old["checks"].append(check("timeout.t", "fail", tool="t", area="tool"))
        self.assertEqual(self.why(), {})

    def test_vanished(self) -> None:
        self.drop("b")
        self.assertEqual(set(self.why()), {"b"})

    def test_param_gone_is_named_once(self) -> None:
        del self.new["schema"]["t"]["params"]["tz"]
        self.drop("t.tz.type")
        self.assertEqual(set(self.why()), {"schema.t.tz"})

    def test_type_and_required(self) -> None:
        self.new["schema"]["t"]["params"]["tz"]["type"] = "integer"
        self.new["schema"]["t"]["required"].append("tz")
        self.assertEqual(self.why(), {"schema.t.tz": "changed: type; became required"})

    def test_enum(self) -> None:
        was, now = (r["schema"]["t"]["params"]["tz"] for r in (self.old, self.new))
        was["enum"], now["enum"] = ["a", "b"], ["a", "b", "c"]
        self.assertEqual(self.why(), {}, "a new value does no harm")
        now["enum"] = ["a"]
        self.assertEqual(self.why(), {"schema.t.tz": "no longer accepts: b"})

    def test_tool_gone(self) -> None:
        self.new["schema"] = {}
        self.drop("t.tz.type")
        self.assertEqual(set(self.why()), {"schema.t"})

    def test_new_optional_param_does_not_stop(self) -> None:
        self.new["schema"]["t"]["params"]["extra"] = {"type": "string", "description": "", "enum": []}
        self.assertEqual(self.why(), {})

    def test_field_gone(self) -> None:
        self.new["answers"]["t {}"]["fields"] = ["rows", "rows[].path"]
        self.assertEqual(set(self.why()), {"field.t.rows[].line"})
        self.new["answers"]["t {}"]["fields"] = []
        self.assertEqual(set(self.why()), {"field.t.rows"})

    def test_failed_answer_has_no_fields(self) -> None:
        self.new["answers"]["t {}"]["fields"] = None
        self.assertEqual(self.why(), {})

    def test_step_broken_by_answer(self) -> None:
        self.new["checks"].append(check("scanner.answers.3", **CRASH))
        self.assertEqual(set(self.why()), {"scanner.answers.3"})
        self.old["checks"].append(check("scanner.answers.3", **CRASH))
        self.assertEqual(self.why(), {}, "broken on the previous version too: the scanner is at fault")

    def test_server_down_stops_without_naming_every_lost_check(self) -> None:
        self.new["checks"] = [check("server.hung", "fail")]
        down, why = scan.problems(self.new, self.old, report.compare(self.new, self.old))
        self.assertEqual((down, why), (["server.hung"], {}))
        self.old["checks"] = [check("server.hung", "fail")]
        down, why = scan.problems(self.new, self.old, report.compare(self.new, self.old))
        self.assertEqual(down, ["server.hung"], "a server that went down before is no excuse")



class Result(unittest.TestCase):
    """The YAML file holds only what the build introduced; every value is JSON, so any YAML reader takes it."""

    @staticmethod
    def parsed(text: str) -> dict:
        out: dict = {}
        key = ""
        for line in text.splitlines():
            if line.startswith("  - "):
                out[key].append(json.loads(line[4:]))
            else:
                key, _, value = line.partition(": ")
                value = "" if value.lstrip().startswith("#") else value.split("  # ")[0]
                out[key] = json.loads(value) if value else []
        return out

    def test_clean(self) -> None:
        old, new = rep("master", check("a")), rep("pr", check("a"))
        scan.problems(new, old, report.compare(new, old))
        got = self.parsed(report.yaml(report.result(new, old, report.compare(new, old))))
        self.assertEqual(got, {"scan": {"base": "master", "head": "pr", "result": "clean"}, "broken": [], "lost_fields": [], "contract_changes": [], "not_checked": [], "unstable": []})

    def test_problems_only_what_the_build_introduced(self) -> None:
        old = rep("master", check("module.Цены.list"), check("b", "fail"), check("c"))
        new = rep("pr", check("module.Цены.list", "fail", tool="t", expected="Цены", actual="line\u2028two"), check("b", "fail"))
        del new["schema"]["t"]["params"]["tz"]
        new["answers"]["t {}"]["fields"] = ["rows", "rows[].path"]
        diff = report.compare(new, old)
        scan.problems(new, old, diff)
        text = report.yaml(report.result(new, old, diff))
        self.assertIn('"module.Цены.list"', text, "1C names stay readable")
        self.assertNotIn("\u2028", text, "a YAML line break inside a value is escaped")
        got = self.parsed(text)
        self.assertEqual(got["scan"]["result"], "problems")
        self.assertEqual([(b["id"], b["actual"]) for b in got["broken"]], [("module.Цены.list", "line\u2028two")], "b failed on master too")
        self.assertEqual(got["contract_changes"], [{"tool": "t", "param": "tz", "change": "parameter removed"}])
        self.assertEqual(got["lost_fields"], [{"tool": "t", "field": "rows[].line"}])
        self.assertEqual(got["not_checked"], ["c: passed on master and did not run here"])


class Short(unittest.TestCase):
    def test_temp_paths_are_hidden(self) -> None:
        from scanner import lab
        a = Answer({"result": {"content": [{"type": "text", "text": 'at /tmp/release-scan-ab12/x and "C:\\t\\release-scan-q_1\\y"'}], "isError": False}})
        self.assertEqual(lab.short(a), 'at <temp>/x and "<temp>\\y"')

    def test_a_long_answer_without_spaces_is_quick(self) -> None:
        from scanner import lab
        a = Answer({"result": {"content": [{"type": "text", "text": "a" * 200_000}], "isError": False}})
        started = time.monotonic()
        lab.short(a)
        lab.norm(a.text)
        self.assertLess(time.monotonic() - started, 2, "the search must not start over from every character")

    def test_temp_folders_are_named_in_saved_answers(self) -> None:
        from scanner import lab
        self.assertEqual(lab.norm("in /tmp/release-scan-ab12/ws/x and (/tmp/release-scan-ab12/ws-home/y)"), "in <workspace>/x and (~/y)")


class TwoRuns(unittest.TestCase):
    def test_flaky_is_marked(self) -> None:
        old = rep("1.0.0", check("a"), check("b", "fail"))
        one, two = rep("1.1.0", check("a", "fail"), check("b", "fail")), rep("1.1.0", check("a"), check("b"))
        report.confirm(one, two)
        self.assertEqual({c["id"] for c in one["checks"] if c.get("flaky")}, {"a", "b"})
        self.assertEqual(report.compare(one, old)["regressed"], [])

    def test_skip_does_not_excuse(self) -> None:
        one, two = rep("1.1.0", check("a", "fail")), rep("1.1.0", check("a", "skip"))
        report.confirm(one, two)
        self.assertEqual(next(c["status"] for c in one["checks"] if c["id"] == "a"), "fail")

    def test_broken_once_takes_checks_from_second_run(self) -> None:
        old = rep("1.0.0", check("a"), check("b"))
        one, two = rep("1.1.0", check("scanner.answers.3", **CRASH)), rep("1.1.0", check("a"), check("b"))
        report.confirm(one, two)
        self.assertEqual(scan.problems(one, old, report.compare(one, old))[1], {})

    def test_a_server_down_in_one_run_of_two_is_unstable_not_a_failure(self) -> None:
        old, full, cut = rep("1.0.0", check("a")), rep("1.1.0", check("a")), rep("1.1.0")
        cut["checks"][0]["status"] = "fail"
        report.crashed(full, cut)
        down, why = scan.problems(full, old, report.compare(full, old))
        self.assertEqual((down, why), ([], {}))
        self.assertEqual([c["id"] for c in report.result(full, old, report.compare(full, old))["unstable"]], ["server.alive"])

    def test_a_server_down_in_both_runs_is_a_failure(self) -> None:
        old = rep("1.0.0", check("a"))
        first, again = rep("1.1.0", check("server.start", "fail")), rep("1.1.0", check("server.start", "fail"))
        rep_, diff, down, _ = scan.recheck(first, old, lambda: again)
        self.assertEqual(down, ["server.start"])
        out = report.result(rep_, old, diff)
        self.assertEqual(([b["id"] for b in out["broken"]], out["unstable"]), (["server.start"], []))

    def test_a_retry_that_clears_a_slow_start_leaves_it_unstable(self) -> None:
        old = rep("1.0.0", check("a"))
        first, again = rep("1.1.0", check("server.start", "fail")), rep("1.1.0", check("a"))
        got, diff, down, why = scan.recheck(first, old, lambda: again)
        self.assertEqual((down, why), ([], {}))
        self.assertEqual([c["id"] for c in report.result(got, old, diff)["unstable"]], ["server.start"])


class Retry(unittest.TestCase):
    """Every reason to stop is confirmed by the second run."""

    def test_a_parameter_missing_from_tools_list_once_does_not_stop(self) -> None:
        base = rep("1.0.0", check("import.demo"))
        first, again = rep("1.1.0", check("import.demo")), rep("1.1.0", check("import.demo"))
        del first["schema"]["t"]["params"]["tz"]
        self.assertIn("schema.t.tz", scan.problems(copy.deepcopy(first), base, report.compare(first, base))[1])
        self.assertEqual(scan.recheck(first, base, lambda: again)[2:], ([], {}))

    def test_a_schema_change_the_retry_does_not_show_does_not_stop(self) -> None:
        base = rep("1.0.0", check("import.demo"))
        base["schema"]["t"]["params"]["q"]["enum"] = ["a", "b"]
        for change in ("type", "enum", "required"):
            with self.subTest(change):
                first, again = copy.deepcopy(base), copy.deepcopy(base)
                first["version"] = again["version"] = "1.1.0"
                q = first["schema"]["t"]["params"]["tz"]
                if change == "type":
                    q["type"] = "integer"
                elif change == "enum":
                    first["schema"]["t"]["params"]["q"]["enum"] = ["a"]
                else:
                    first["schema"]["t"]["required"] = ["q", "tz"]
                self.assertTrue(scan.problems(copy.deepcopy(first), base, report.compare(first, base))[1], "the change alone stops")
                self.assertEqual(scan.recheck(first, base, lambda: copy.deepcopy(again))[2:], ([], {}))

    def test_a_self_check_failed_only_by_the_new_version_is_a_gap_not_a_regression(self) -> None:
        base = rep("1.0.0", check("import.demo"), check("selftest.params", cause="scanner"))
        first = rep("1.1.0", check("import.demo"), check("selftest.params", "fail", cause="scanner"))
        got, _, down, stops = scan.recheck(copy.deepcopy(first), base, lambda: copy.deepcopy(first))
        self.assertEqual((down, stops), ([], {}))
        self.assertTrue(scan.gaps_of(got, base)[0].startswith("The scanner's self-check failed"))
        again = rep("1.1.0", check("import.demo"), check("selftest.params", cause="scanner"))
        got = scan.recheck(first, base, lambda: again)[0]
        self.assertEqual(scan.gaps_of(got, base), [], "an incomplete run is run again, and the retry passed the self-check")

    def test_a_check_that_passed_and_then_was_skipped_twice_stops(self) -> None:
        base = rep("1.0.0", check("import.demo"), check("a"))
        first = rep("1.1.0", check("import.demo"), check("a", "skip"))
        self.assertIn("a", scan.recheck(copy.deepcopy(first), base, lambda: copy.deepcopy(first))[3])
        again = rep("1.1.0", check("import.demo"), check("a"))
        self.assertEqual(scan.recheck(first, base, lambda: again)[2:], ([], {}), "skipped once and passed once: flaky")

    def test_a_field_that_moved_to_another_answer_of_the_tool_is_not_lost(self) -> None:
        old, new = rep("1.0.0"), rep("1.1.0")
        for r, (one, two) in ((old, (["rows"], [])), (new, ([], ["rows"]))):
            r["answers"] = {"t {a}": {"tool": "t", "args": {}, "answer": "", "fields": one}, "t {b}": {"tool": "t", "args": {}, "answer": "", "fields": two}}
        self.assertEqual(report.lost_fields(old, new), [])


class Git(unittest.TestCase):
    def test_the_users_git_settings_do_not_reach_the_scan(self) -> None:
        if not shutil.which("git"):
            self.skipTest("git is not installed")
        with tempfile.TemporaryDirectory() as d:
            hostile = Path(d) / "gitconfig"
            hostile.write_text("[commit]\n\tgpgsign = true\n[gpg]\n\tprogram = false-gpg-that-does-not-exist\n", encoding="utf-8")
            repo = Path(d) / "r"
            repo.mkdir()
            (Path(d) / "xdg" / "git").mkdir(parents=True)
            (Path(d) / "xdg" / "git" / "ignore").write_text("*.bsl\n", encoding="utf-8")  # a personal ignore file
            (repo / "Module.bsl").write_text("x", encoding="utf-8")
            saved = {k: os.environ.get(k) for k in ("GIT_CONFIG_GLOBAL", "XDG_CONFIG_HOME")}
            os.environ.update(GIT_CONFIG_GLOBAL=str(hostile), XDG_CONFIG_HOME=str(Path(d) / "xdg"))
            try:
                edits.git_run(repo, "init", "-q", "-b", "master")
                edits.git_run(repo, "add", "-A")
                edits.git_run(repo, "commit", "-q", "-m", "1")
                self.assertEqual(edits.git_run(repo, "ls-files").split(), ["Module.bsl"])
            finally:
                for k, v in saved.items():
                    if v is None:
                        os.environ.pop(k, None)
                    else:
                        os.environ[k] = v


class Step(unittest.TestCase):
    class Lab:
        def __init__(self) -> None:
            self.ids: list[str] = []

        def add(self, cid: str, *args, **kw) -> None:
            self.ids.append(cid)

    def run_step(self, alive: bool, error: Exception) -> list[str]:
        lab, edt = self.Lab(), type("E", (), {"alive": lambda self: alive})()
        def fail() -> None:
            raise error
        scan.run_step(lab, edt, "answers", fail, lambda: lab.add("after"))  # type: ignore[arg-type]
        return lab.ids

    def test_a_dropped_connection_with_the_server_alive_is_a_broken_step(self) -> None:
        self.assertEqual(self.run_step(True, ConnectionResetError("reset")), ["scanner.answers.0", "after"])

    def test_a_dropped_connection_with_the_server_down_ends_the_scan(self) -> None:
        with self.assertRaises(ConnectionError):
            self.run_step(False, ConnectionResetError("reset"))

    def test_a_server_down_for_a_moment_is_recorded_when_first_seen(self) -> None:
        answers = iter([False, True])
        lab, edt = self.Lab(), type("E", (), {"alive": lambda self: next(answers)})()

        def fail() -> None:
            raise ConnectionResetError("reset")
        with self.assertRaises(ConnectionError):
            scan.run_step(lab, edt, "answers", fail, lambda: lab.add("after"))  # type: ignore[arg-type]
        self.assertEqual(lab.ids, ["server.alive"])

    def test_a_hung_call_ends_the_scan(self) -> None:
        with self.assertRaises(Hung):
            self.run_step(True, Hung("hung"))


class Confirm(unittest.TestCase):
    def test_a_failure_only_check_missing_from_a_complete_retry_did_not_fail(self) -> None:
        skipped = check("param.t.q", "skip", tool="t", param="q", cause="no-check")
        for retry, answers, status in (((check("a"),), True, "pass"), ((check("a"), skipped), False, "fail")):
            first = rep("1.0.0", check("a"), check("t.ok", tool="t"), check("contract.crash.t", "fail", tool="t", area="contract"))
            again = rep("1.0.0", *retry)
            if not answers:  # only a skipped check names t: nothing called it
                again["answers"] = {}
            report.confirm(first, again)
            crash = next(c for c in first["checks"] if c["id"] == "contract.crash.t")
            self.assertEqual(crash["status"], status, "the retry did not call t, so it proves nothing" if status == "fail" else "")

    def test_a_property_failure_is_cleared_by_a_retry_that_wrote_the_property(self) -> None:
        first = rep("1.0.0", check("import.demo"), check("set.F"), check("set.F.p", "fail", cause="property-lost"))
        report.confirm(first, rep("1.0.0", check("import.demo"), check("set.F", actual="planned: o, p")))
        self.assertTrue(next(c for c in first["checks"] if c["id"] == "set.F.p").get("flaky"))

    def test_a_check_the_retry_did_not_reach_still_fails(self) -> None:
        first = rep("1.0.0", check("import.demo"), check("set.F"), check("set.F.p", "fail", cause="property-lost"))
        report.confirm(first, rep("1.0.0", check("import.demo"), check("set.F")))
        self.assertEqual(next(c for c in first["checks"] if c["id"] == "set.F.p")["status"], "fail")

    def test_a_failure_only_check_seen_only_in_the_retry_stays_when_the_first_run_was_cut_short(self) -> None:
        first = rep("1.0.0", check("t.ok", tool="t"), check("scanner.answers.3", **CRASH))
        report.confirm(first, rep("1.0.0", check("t.ok", tool="t"), check("contract.crash.t", "fail", tool="t", area="contract")))
        self.assertEqual(next(c for c in first["checks"] if c["id"] == "contract.crash.t")["status"], "fail")

    def test_a_failure_only_check_seen_only_in_the_retry_did_not_fail(self) -> None:
        first = rep("1.0.0", check("a", "fail"), check("t.ok", tool="t"))
        report.confirm(first, rep("1.0.0", check("a"), check("t.ok", tool="t"), check("contract.crash.t", "fail", tool="t", area="contract")))
        self.assertEqual({c["id"]: c["status"] for c in first["checks"]}, {"server.alive": "pass", "a": "pass", "t.ok": "pass", "contract.crash.t": "pass"})

    def test_a_pass_in_a_retry_with_a_step_broken_in_both_versions_clears_the_failure(self) -> None:
        base = rep("1.0.0", check("import.demo"), check("a"), check("scanner.answers.3", **CRASH))
        first = rep("1.1.0", check("import.demo"), check("a", "fail"), check("scanner.answers.3", **CRASH))
        again = rep("1.1.0", check("import.demo"), check("a"), check("scanner.answers.3", **CRASH))
        self.assertEqual(scan.recheck(first, base, lambda: again)[2:], ([], {}))

    def test_a_retry_that_did_not_reach_the_end_proves_nothing(self) -> None:
        base = rep("1.0.0", check("import.demo"), check("a"))
        first = rep("1.1.0", check("import.demo"), check("a"), check("scanner.answers.3", **CRASH))
        again = rep("1.1.0", check("import.demo", "fail"))
        got, _, down, stops = scan.recheck(first, base, lambda: again)
        self.assertEqual(down, [])
        self.assertIn("scanner.answers.3", stops)


    def test_answers_of_checks_taken_from_the_second_run_are_kept(self) -> None:
        first = rep("1.0.0", check("scanner.step.0", **CRASH))
        second = rep("1.0.0", check("b"))
        second["answers"]["u {}"] = {"tool": "u", "args": {}, "answer": "{}", "fields": ["x"]}
        report.confirm(first, second)
        self.assertIn("u {}", first["answers"])
        self.assertIn("b", {c["id"] for c in first["checks"]})


class Shape(unittest.TestCase):
    def answer(self, text: str, data: object = None) -> Answer:
        return Answer({"result": {"content": [{"type": "text", "text": text}], **({"structuredContent": data} if data is not None else {})}})

    def test_json(self) -> None:
        self.assertEqual(fields({"files": {"src/a.bsl": ["1: x"]}, "rows": [{"a": 1}, {"b": {"c": None}}]}),
                         {"files", "files.*", "rows", "rows[].a", "rows[].b", "rows[].b.c"})

    def test_markdown(self) -> None:
        text = "---\ntool: t\nstatus: success\n---\n# Catalog.Products\n\n## Attributes\n\n| Name | Type |\n|---|---|\n| Code | String |\n\n```\n## not a heading\n```\n"
        self.assertEqual(shape(self.answer(text)), ["column 'Name'", "column 'Type'", "header status", "header tool", "section '*'", "section 'Attributes'"])


class Server(http.server.BaseHTTPRequestHandler):
    """POST answers with headers and then only keep-alive lines, or cut off midway; GET /health as the class says."""
    health = True
    cut = ""  # "length": a body shorter than Content-Length; "prefix": a JSON prefix and EOF; "sse": keep-alive lines and EOF;
    # "empty" and "note": complete JSON that is not a reply; "chunk": a chunk-size line that never ends;
    # "plain": HTTP 503 with a plain-text body; "header": a response header that never ends

    def do_POST(self) -> None:
        mode = type(self).cut
        if mode in ("empty", "note"):
            body = b"{}" if mode == "empty" else b'{"jsonrpc": "2.0", "method": "notifications/message", "params": {}}'
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if mode == "plain":  # an error status with a plain-text body
            self.send_response(503)
            self.send_header("Content-Type", "text/plain")
            self.send_header("Content-Length", "4")
            self.end_headers()
            self.wfile.write(b"busy")
            return
        if mode == "header":  # a header that never ends
            self.wfile.write(b"HTTP/1.1 200 OK\r\nX-Slow: ")
            try:
                for _ in range(100):
                    self.wfile.write(b"x")
                    self.wfile.flush()
                    time.sleep(0.05)
            except OSError:
                pass
            self.close_connection = True
            return
        if mode == "chunk":
            self.send_response(503 if type(self).health is None else 200)
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            try:
                for _ in range(100):
                    self.wfile.write(b"0")
                    self.wfile.flush()
                    time.sleep(0.05)
            except OSError:
                pass
            return
        if mode:
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream" if mode == "sse" else "application/json")
            if mode == "length":
                self.send_header("Content-Length", "1000")
            self.end_headers()
            self.wfile.write(b"\n\n" if mode == "sse" else b'{"jsonrpc": "2.0", ')
            self.wfile.flush()
            self.close_connection = True
            return
        if type(self).health is None:  # an error status with a body that never ends
            self.send_response(503)
            self.end_headers()
            try:
                for _ in range(200):
                    self.wfile.write(b"x\n")
                    self.wfile.flush()
                    time.sleep(0.05)
            except OSError:
                pass
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        try:
            for _ in range(200):
                self.wfile.write(b"\n")
                self.wfile.flush()
                time.sleep(0.05)
        except OSError:
            pass

    def do_GET(self) -> None:
        if type(self).health == "slow":  # a 200 whose headers never end
            self.wfile.write(b"HTTP/1.1 200 OK\r\nX-Slow: ")
            try:
                for _ in range(100):
                    self.wfile.write(b"x")
                    self.wfile.flush()
                    time.sleep(0.05)
            except OSError:
                pass
            self.close_connection = True
            return
        self.send_response(200 if type(self).health else 503)
        self.end_headers()

    def log_message(self, *args: object) -> None:
        pass


class Calls(unittest.TestCase):
    def setUp(self) -> None:
        self.http = http.server.ThreadingHTTPServer(("127.0.0.1", 0), type("H", (Server,), {}))
        threading.Thread(target=self.http.serve_forever, daemon=True).start()
        self.client = Client(self.http.server_address[1], timeout=0.5)

    def tearDown(self) -> None:
        self.http.shutdown()
        self.http.server_close()

    def test_keep_alive_lines_do_not_hold_a_call(self) -> None:
        start = time.monotonic()
        r = self.client.rpc("tools/call")
        self.assertLess(time.monotonic() - start, 5)
        self.assertEqual(r["error"]["code"], "silent")

    def test_two_unanswered_calls_stop_only_when_a_new_connection_fails_too(self) -> None:
        self.client.rpc("tools/call")
        self.assertEqual(self.client.rpc("tools/call")["error"]["code"], "silent", "the server answers a new connection")
        self.http.RequestHandlerClass.health = False
        with self.assertRaises(Hung):
            self.client.rpc("tools/call")

    def test_an_answer_cut_off_midway_is_an_unanswered_call(self) -> None:
        for mode in ("length", "prefix", "sse"):
            with self.subTest(mode):
                self.client.unanswered = 0
                self.http.RequestHandlerClass.cut, self.http.RequestHandlerClass.health = mode, True
                self.assertEqual(self.client.rpc("tools/call")["error"]["code"], "silent")
                self.http.RequestHandlerClass.health = False
                with self.assertRaises(Hung):
                    self.client.rpc("tools/call")

    def test_a_protocol_check_is_held_to_the_deadline(self) -> None:
        self.http.RequestHandlerClass.health = None
        start = time.monotonic()
        status, text = http_checks.raw(f"http://127.0.0.1:{self.http.server_address[1]}/mcp", {}, {}, limit=0.5)
        self.assertEqual(status, 0, text)
        self.assertLess(time.monotonic() - start, 5)

    def test_a_complete_json_that_is_not_a_reply_is_an_unanswered_call(self) -> None:
        for mode in ("empty", "note"):
            with self.subTest(mode):
                self.client.unanswered = 0
                self.http.RequestHandlerClass.cut, self.http.RequestHandlerClass.health = mode, True
                self.assertEqual(self.client.rpc("tools/call")["error"]["code"], "silent")
                self.http.RequestHandlerClass.health = False
                with self.assertRaises(Hung):
                    self.client.rpc("tools/call")

    def test_a_chunk_line_that_never_ends_is_held_to_the_deadline(self) -> None:
        url = f"http://127.0.0.1:{self.http.server_address[1]}/mcp"
        for health in (True, None):  # a 200 and a 503
            with self.subTest(health):
                self.client.unanswered = 0
                self.http.RequestHandlerClass.cut, self.http.RequestHandlerClass.health = "chunk", health
                start = time.monotonic()
                self.assertEqual(self.client.rpc("tools/call")["error"]["code"], "silent")
                self.assertEqual(http_checks.raw(url, {}, {}, limit=0.5)[0], 0)
                self.assertLess(time.monotonic() - start, 3.5)

    def test_a_header_that_never_ends_is_held_to_the_deadline(self) -> None:
        self.http.RequestHandlerClass.cut = "header"
        start = time.monotonic()
        self.assertEqual(self.client.rpc("tools/call")["error"]["code"], "silent")
        self.assertEqual(http_checks.raw(f"http://127.0.0.1:{self.http.server_address[1]}/mcp", {}, {}, limit=0.5)[0], 0)
        self.assertLess(time.monotonic() - start, 3.5)

    def test_a_health_probe_whose_headers_never_end_is_a_failed_probe(self) -> None:
        self.http.RequestHandlerClass.cut, self.http.RequestHandlerClass.health = "plain", "slow"
        self.client.probe = 0.5
        start = time.monotonic()
        self.assertEqual(self.client.rpc("tools/call")["error"]["code"], "silent")
        with self.assertRaises(Hung):
            self.client.rpc("tools/call")
        edt = object.__new__(scanner_edt.Edt)
        edt.port = self.http.server_address[1]
        self.assertFalse(edt.alive(limit=0.5))
        self.assertLess(time.monotonic() - start, 4)

    def test_an_error_status_without_a_reply_is_an_unanswered_call(self) -> None:
        self.http.RequestHandlerClass.cut, self.http.RequestHandlerClass.health = "plain", False
        self.assertEqual(self.client.rpc("tools/call")["error"]["code"], "silent")
        with self.assertRaises(Hung):
            self.client.rpc("tools/call")

    def test_an_error_body_that_never_ends_is_held_to_the_deadline(self) -> None:
        self.http.RequestHandlerClass.health = None
        start = time.monotonic()
        self.assertEqual(self.client.rpc("tools/call")["error"]["code"], "silent")
        self.assertLess(time.monotonic() - start, 5)

    def test_a_scan_past_its_time_limit_stops(self) -> None:
        self.client.deadline = time.monotonic() - 1
        with self.assertRaises(Hung):
            self.client.rpc("tools/list")


def said(text: str, error: bool = False) -> Answer:
    return Answer({"result": {"content": [{"type": "text", "text": text}], "isError": error}})


class Fake:
    """A server that answers by the tool name; every tool is declared."""
    def __init__(self, answer):
        self.answer, self.tools = answer, {}
        self.tools = {t: {"name": t, "inputSchema": {"properties": {"projectName": {}, "objectFqns": {}, "assignable": {}, "fqn": {}, "properties": {}}}}
                      for t in ("get_metadata_details", "modify_metadata", "list_git_branches", "switch_git_branch", "read_method_source", "create_git_branch", "compare_configurations", "import_existing_project", "list_projects",
                                "get_server_status", "import_configuration_from_xml", "find_references", "get_problem_summary", "write_module_source")}

    def call(self, tool, args, timeout=None, follow=True):
        return self.answer(tool, args)


class Steps(unittest.TestCase):
    def test_a_write_whose_read_back_failed_does_not_pass(self) -> None:
        seen: dict[str, int] = {}

        def answer(tool, args):
            if tool != "get_metadata_details":
                return said("OK")
            f = args["objectFqns"][0]
            seen[f] = seen.get(f, 0) + 1
            if seen[f] == 2:  # the read-back after the write
                return said("Object not found", True)
            return said("| Property | Kind | Current | Allowed values |\n|---|---|---|---|\n| flag | BOOLEAN | false | |")
        lab = Lab(Fake(answer), [])
        edits.properties(lab, edits.Project(lab, mock.Mock(ws=Path(".")), "W"))
        sets = [c for c in lab.checks if c["id"].startswith("set.") and c["id"].count(".") <= 3 and not c["id"].startswith(("set.member.", "set.template."))]
        self.assertTrue(sets)
        self.assertEqual({c["status"] for c in sets}, {"fail"}, [c["id"] for c in sets if c["status"] != "fail"][:3])

    def test_a_project_that_is_not_ready_after_a_branch_switch_fails_the_git_checks(self) -> None:
        with tempfile.TemporaryDirectory() as d:
            ws = Path(d) / "ws"
            for rel, text in ((".project", "<name>Demo</name>"), ("src/CommonModules/Цены/Module.bsl", "Возврат 1;"), ("src/Catalogs/Склады/Склады.mdo", "<value>Склады</value>")):
                (ws / "Demo" / rel).parent.mkdir(parents=True, exist_ok=True)
                (ws / "Demo" / rel).write_text(text, encoding="utf-8")

            def answer(tool, args):
                return {"list_git_branches": said("| Branch |\n|---|\n| master |\n| feature |"), "read_method_source": said("Возврат 2;"),
                        "compare_configurations": said("| Main | Change |\n|---|---|\n| Catalog.Склады | changed on main |\n| CommonModule.Цены | changed on other |")}.get(tool, said("OK"))
            lab = Lab(Fake(answer), [])
            git = lambda r, *a: "feature\n" if a[:2] == ("rev-parse", "--abbrev-ref") else "x"  # noqa: E731
            with mock.patch.object(edits, "git_run", git), mock.patch.object(edits.Project, "ready", side_effect=[True, False, False]):
                edits.git(lab, mock.Mock(ws=ws, files=Path(d) / "files"))
        by = {c["id"]: c["status"] for c in lab.checks}
        self.assertEqual((by["git.import"], by["git.switch"], by["compare.result"]), ("pass", "fail", "fail"))


class Presence(unittest.TestCase):
    def test_a_tool_missing_from_an_early_list_is_cleared_by_a_retry_that_lists_it(self) -> None:
        def scanned(listed: bool) -> dict:
            server = Fake(lambda tool, args: said("OK"))
            if not listed:
                del server.tools["list_projects"]
            lab = Lab(server, [])
            checks.base(lab)
            return report.build(lab, {"tools": {}}, "1.0.0", "2026.2", 1.0)
        first = scanned(False)
        self.assertEqual(next(c for c in first["checks"] if c["id"] == "tool.list_projects.present")["status"], "fail")
        report.confirm(first, scanned(True))
        self.assertEqual(next(c for c in first["checks"] if c["id"] == "tool.list_projects.present")["status"], "pass")


class Readiness(unittest.TestCase):
    def test_a_project_not_ready_after_the_tag_file_leaves_the_scan_incomplete(self) -> None:
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / "ws" / scan.DEMO).mkdir(parents=True)
            edt = mock.Mock(ws=Path(d) / "ws", files=Path(d) / "files")
            edt.errors.return_value = []
            lab = Lab(Fake(lambda tool, args: said("OK")), [])
            with mock.patch.object(edits.Project, "ready", side_effect=[True, True, False]), mock.patch.object(scan, "run_step"), \
                    mock.patch.object(scan.checks, "contract"), mock.patch.object(scan.checks, "uncovered"), mock.patch.object(scan.time, "sleep"):
                got = scan.scan_body(lab, edt, Path(d), None, None, "1.0.0", True, time.monotonic())
        self.assertTrue(report.cut_short(got))
        self.assertTrue(scan.gaps_of(got, None))

    def test_answers_after_a_wait_that_ran_out_prove_nothing(self) -> None:
        with tempfile.TemporaryDirectory() as d:
            module = Path(d) / "src/CommonModules/Запуск/Module.bsl"
            module.parent.mkdir(parents=True)
            module.write_text("", encoding="utf-8")
            calls = iter(range(1, 9))

            def found(tool, args):  # one more reference after every edit: the answers are fresh
                return said("\n".join(f"Line {i}" for i in range(next(calls))) if tool == "find_references" else "same")
            lab = Lab(Fake(found), [])
            ready = [True] * 8
            ready[3] = False
            with mock.patch.object(edits.Project, "ready", side_effect=ready), mock.patch.object(edits.time, "sleep"):
                edits.fresh(lab, edits.Project(lab, mock.Mock(ws=Path(d)), "W", Path(d)))
        by = {c["id"]: c for c in lab.checks}
        self.assertEqual(by["fresh.find_references"]["status"], "fail")
        self.assertIn("did not become ready 1 times", by["fresh.find_references"]["actual"])


class Options(unittest.TestCase):
    def test_a_wrong_option_is_a_scanner_failure_not_a_server_down(self) -> None:
        import subprocess
        r = subprocess.run([sys.executable, str(Path(scan.__file__)), "--no-such-option"], capture_output=True, text=True, timeout=60)
        self.assertEqual(r.returncode, 4, r.stderr)


class Install(unittest.TestCase):
    def test_an_installation_past_its_limit_is_stopped(self) -> None:
        started = time.monotonic()
        with tempfile.TemporaryFile() as out:
            code = release.run_limited([sys.executable, "-c", "import time; time.sleep(60)"], out, 2)
        self.assertIsNone(code)
        self.assertLess(time.monotonic() - started, 30)


class Previous(unittest.TestCase):
    def ask(self, *checks: dict, scanner: str | None = None, **over: object) -> object:
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / "1.0.0").mkdir()
            saved = {**rep("1.0.0", *checks), **over}
            saved["scanner"] = scanner or saved["scanner"]
            (Path(d) / "1.0.0" / "report.json").write_text(json.dumps(saved), encoding="utf-8")
            args = argparse.Namespace(baseline="1.0.0", release=None, site=None, baseline_site=None, out=Path(d), fresh=False, keep=False, quick=False)

            def prepared(version: str) -> object:
                raise OSError("scanned again")
            try:
                return scan.previous(args, "1.1.0", None, prepared, None)["version"]
            except scan.Unavailable as e:
                return str(e)

    def against(self, saved: dict | None, site: bool, report_given: bool = True, own_site: bool = True) -> tuple[str, list[str]]:
        """--baseline report.json, with or without a baseline build to fall back on: (baseline version, what was scanned)."""
        seen: list[str] = []
        real, save = scan.scan, scan.save
        scan.scan = lambda home, java, source, name, *a: (seen.append(name), rep(name, check("a")))[1]  # type: ignore[assignment]
        scan.save = lambda *a, **k: []  # type: ignore[assignment]
        try:
            with tempfile.TemporaryDirectory() as d:
                path = Path(d) / "report.json"
                if saved is not None:
                    path.write_text(json.dumps(saved), encoding="utf-8")
                args = argparse.Namespace(baseline=str(path) if report_given else None, release=None, site=Path(d) if own_site else None,
                                          baseline_site=Path(d) if site else None, baseline_name="master",
                                          baseline_source=None, out=Path(d), fresh=False, keep=False, quick=False)
                try:
                    got = scan.previous(args, "pr", None, None, lambda site, name: Path(d))["version"]
                except scan.Unavailable as e:
                    got = str(e)
        finally:
            scan.scan, scan.save = real, save  # type: ignore[assignment]
        return got, seen

    def test_a_baseline_report_of_this_scanner_is_used_as_is(self) -> None:
        self.assertEqual(self.against(rep("master-report", check("a")), True), ("master-report", []))

    def test_without_a_usable_baseline_report_the_baseline_build_is_scanned(self) -> None:
        self.assertEqual(self.against(None, True), ("master", ["master"]))
        other = {**rep("master-report", check("a")), "scanner": "0000000000000000"}
        self.assertEqual(self.against(other, True), ("master", ["master"]), "saved by another version of the scanner")
        self.assertIn("is missing", self.against(None, False)[0], "nothing to fall back on")

    def test_a_baseline_build_alone_is_compared_with(self) -> None:
        # an installed EDT (--edt) and --baseline-site, without --site, --release or --baseline
        self.assertEqual(self.against(None, True, report_given=False, own_site=False), ("master", ["master"]))

    def test_a_baseline_report_cut_short_or_empty_is_not_used(self) -> None:
        down = rep("master-report", check("server.alive", "fail", cause="server-down"))
        self.assertEqual(self.against(down, True), ("master", ["master"]), "cut short: the baseline build is scanned")
        empty = {**rep("master-report", check("a")), "answers": {}}
        self.assertEqual(self.against(empty, True), ("master", ["master"]), "no answers: the baseline build is scanned")
        self.assertIn("holds no", self.against(empty, False)[0], "an empty report compares nothing")
        self.assertIn("holds no", self.against({}, False)[0], "a report with nothing in it names no scanner and is not taken as another version")

    def test_a_complete_report_is_taken_from_the_folder(self) -> None:
        self.assertEqual(self.ask(check("a")), "1.0.0")

    def test_a_report_whose_self_check_failed_is_scanned_again(self) -> None:
        self.assertIn("scanned again", self.ask(check("selftest.params", "fail", cause="scanner")))

    def test_a_previous_version_that_failed_the_self_check_leaves_a_gap(self) -> None:
        base = rep("1.0.0", check("selftest.params", "fail", cause="scanner"))
        self.assertEqual(len(scan.gaps_of(rep("1.1.0"), base)), 1)
        self.assertEqual(scan.gaps_of(rep("1.1.0"), rep("1.0.0")), [])

    def test_a_report_saved_by_another_version_of_the_scanner_is_scanned_again(self) -> None:
        self.assertIn("scanned again", self.ask(check("a"), scanner="0000000000000000"))

    def rescan(self, seconds: float, runs: list[dict] | None = None) -> list[str]:
        runs = runs or [rep("1.0.0", check("server.hung", "fail")), rep("1.0.0", check("a"))]
        runs[0]["seconds"] = seconds
        seen = []
        real, save = scan.scan, scan.save
        scan.scan = lambda *a, **k: (seen.append("scan"), runs[len(seen) - 1])[1]  # type: ignore[assignment]
        scan.save = lambda *a, **k: []  # type: ignore[assignment]
        try:
            with tempfile.TemporaryDirectory() as d:
                args = argparse.Namespace(baseline="1.0.0", release=None, site=None, baseline_site=None, out=Path(d), fresh=False, keep=False, quick=False)
                got = scan.previous(args, "1.1.0", None, lambda v: (Path(d), None), None)
        finally:
            scan.scan, scan.save = real, save  # type: ignore[assignment]
        return [str(len(seen)), "complete" if not scan.cut_short(got) else "cut short", str(len(got["checks"]))]

    def test_a_previous_version_that_failed_once_is_scanned_again(self) -> None:
        self.assertEqual(self.rescan(60), ["2", "complete", "2"])

    def test_a_previous_version_that_hung_is_not_waited_for_again(self) -> None:
        self.assertEqual(self.rescan(scan.SCAN_LIMIT), ["1", "cut short", "2"])

    def test_a_second_scan_that_reached_less_does_not_replace_the_first(self) -> None:
        first = rep("1.0.0", check("scanner.step.0", **CRASH), check("a"), check("b"))
        second = rep("1.0.0", check("server.start", "fail"))
        self.assertEqual(self.rescan(60, [first, second]), ["2", "cut short", "4"])

    def test_a_reference_configuration_that_did_not_load_cuts_the_scan_short(self) -> None:
        self.assertTrue(scan.cut_short(rep("1.0.0", check("import.demo", "fail"))))
        self.assertFalse(scan.cut_short(rep("1.0.0", check("import.demo"), check("a", "fail"))))

    def test_a_report_written_in_part_is_scanned_again(self) -> None:
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / "1.0.0").mkdir()
            (Path(d) / "1.0.0" / "report.json").write_text('{"version": "1.0', encoding="utf-8")
            seen = []
            real, save = scan.scan, scan.save
            scan.scan = lambda *a, **k: (seen.append("scan"), rep("1.0.0", check("a")))[1]  # type: ignore[assignment]
            scan.save = lambda *a, **k: []  # type: ignore[assignment]
            try:
                args = argparse.Namespace(baseline="1.0.0", release=None, site=None, baseline_site=None, out=Path(d), fresh=False, keep=False, quick=False)
                scan.previous(args, "1.1.0", None, lambda v: (Path(d), None), None)
            finally:
                scan.scan, scan.save = real, save  # type: ignore[assignment]
        self.assertEqual(seen, ["scan"])

    def test_a_saved_report_with_nothing_in_it_is_scanned_again(self) -> None:
        self.assertEqual(self.ask(check("a"), schema={}, answers={}), "scanned again")

    def test_a_report_cut_short_is_scanned_again(self) -> None:
        self.assertEqual(self.ask(check("server.hung", "fail")), "scanned again")
        self.assertEqual(self.ask(check("scanner.answers.1", **CRASH)), "scanned again")


def md(text: str) -> Answer:
    return Answer({"result": {"content": [{"type": "text", "text": text}], "isError": False}})


def effect(tool: str, param: str):
    from scanner.effects import EFFECTS
    return next(e for e in EFFECTS if (e.tool, e.param) == (tool, param))


class Effects(unittest.TestCase):
    """Parameter checks read data: rows, addresses and numbers, not the wording around them."""

    MODULES = "| fqn | moduleType |\n| --- | --- |\n" + "".join(f"| CommonModule.M{i} | Module |\n" for i in range(5))

    def test_the_count_is_read_whatever_the_words_around_it(self) -> None:
        from scanner.effects import n
        self.assertEqual(n(md("## Lines 2026\n\n| a |\n| 7 |\n\nSeen so far: 12 of them")), 12)
        self.assertEqual(n(md("**Found:** 0 markers")), 0)
        with self.assertRaises(ValueError):
            n(md("## Nothing 5\n\n```\nline 3\n```"))

    def test_a_row_repeated_or_replaced_is_not_one_of_the_rows(self) -> None:
        e = effect("list_modules", "limit")
        b = md("Total: 5\n\n" + self.MODULES)
        top = self.MODULES.splitlines()
        self.assertTrue(e.test(md("Total: 5, shown 3\n\n" + "\n".join(top[:2] + top[4:1:-1])), b))
        self.assertFalse(e.test(md("Total: 5, shown 3\n\n" + "\n".join(top[:4] + top[3:4])), b))
        self.assertFalse(e.test(md("Total: 5, shown 3\n\n" + "\n".join(top[:4] + ["| CommonModule.Other | Module |"])), b))
        self.assertFalse(e.test(md("Total: 3\n\n" + "\n".join(top[:5])), b))

    def test_references_from_code_are_told_from_those_of_metadata_by_their_rows(self) -> None:
        e = effect("find_references", "scope")
        meta = "# References\n\n- Configuration - Common modules - commonModules\n"
        apart = "\n### Covered by a type set\n\n- EventSubscription.S - source DefinedType.T - event OnWrite\n"
        b = md(meta + "\n### In code\n\n- CommonModule.Run Module [Line 2; Line 6]\n" + apart)
        self.assertTrue(e.test(md(meta + apart), b))
        self.assertFalse(e.test(b, b))
        self.assertFalse(e.test(md("# References\n" + apart), b))

    def test_a_page_total_is_not_read_from_statistics_the_whole_answer_shares(self) -> None:
        e = effect("get_tech_log", "limit")
        head = "Files: 1; events read: 5; events indexed: 5.\n\n"
        table = "| occurrenceId | Event |\n| --- | --- |\n" + "".join(f"| id{i} | CALL{i} |\n" for i in range(5))
        top = table.splitlines()
        b = md(head + "Occurrences: 5\n\n" + table)
        self.assertTrue(e.test(md(head + "Occurrences: 5 (1-2 of 5)\n\n" + "\n".join(top[:4])), b))
        self.assertFalse(e.test(md(head + "Occurrences: 2 (1-2 of 2)\n\n" + "\n".join(top[:4])), b))

    def test_an_answer_with_an_error_passes_no_parameter_check(self) -> None:
        from scanner.effects import passes
        e = effect("go_to_definition", "includeSource")
        b = md("---\nqualifiedName: Цены.Курс\n---\n```bsl\nФункция Курс()\n```")
        self.assertTrue(passes(e, md("---\nqualifiedName: Цены.Курс\n---\n"), b))
        self.assertFalse(passes(e, Answer({"result": {"content": [{"type": "text", "text": "Object not found"}], "isError": True}}), b))
        self.assertFalse(passes(e, md(""), b), "an empty answer has no definition")
        refresh = effect("get_form_layout_snapshot", "refresh")
        self.assertTrue(passes(refresh, Answer({"result": {"content": [{"type": "text", "text": "busy"}], "isError": True}}), b), "here a refusal is allowed")

    def test_a_page_of_repeated_or_invented_rows_fails(self) -> None:
        from scanner.effects import passes
        names = [f"N{i}" for i in range(8)]
        table = lambda xs: "| Type | Name |\n| --- | --- |\n" + "".join(f"| Catalog | {x} |\n" for x in xs)
        whole = md("Total: 8\n\n" + table(names))
        limit, offset = effect("get_metadata_objects", "limit"), effect("get_metadata_objects", "offset")
        self.assertTrue(passes(limit, md("Total: 8 (offset=3)\n\n" + table(names[:3])), whole))
        self.assertFalse(passes(limit, md("Total: 8 (offset=3)\n\n" + table(names[:1] * 3)), whole))
        self.assertTrue(passes(offset, md("Total: 8\n\n" + table(names[3:6])), md(table(names[:3])), whole))
        self.assertFalse(passes(offset, md("Total: 8\n\n" + table(["X1", "X2", "X3"])), md(table(names[:3])), whole))
        events = effect("get_event_log", "limit")
        full = Answer({"result": {"content": [{"type": "text", "text": "OK - "}], "structuredContent": {"events": [{"n": i} for i in range(5)], "returned": 5, "matched": 5}}})
        empty = Answer({"result": {"content": [{"type": "text", "text": "OK - "}], "structuredContent": {"events": [], "returned": 2, "matched": 5}}})
        self.assertFalse(passes(events, empty, full), "counters alone are not the records")

    def test_an_empty_success_passes_no_parameter_check_through_the_scan_itself(self) -> None:
        class Server:
            tools = {"get_bm_activity": {"name": "get_bm_activity", "inputSchema": {"properties": {"maxFrames": {}, "sampleMs": {}}}}}

            def call(self, tool, args, timeout=None, follow=True):
                if "maxFrames" in args:
                    return Answer({"result": {"content": [], "isError": False}})
                return md("## Activity\n\n" + "frame\n" * 50)
        lab = Lab(Server(), [])
        checks.params(lab)
        self.assertEqual(next(c for c in lab.checks if c["id"] == "param.get_bm_activity.maxFrames")["status"], "fail")

    def test_a_longer_or_shorter_answer_without_the_content_is_not_enough(self) -> None:
        from scanner.effects import passes
        data = lambda d: Answer({"result": {"content": [{"type": "text", "text": "OK - "}], "structuredContent": d}})
        stats = effect("get_mcp_history", "includeStats")
        self.assertTrue(passes(stats, data({"records": [], "matched": 1, "stats": {"summary": {"totalCalls": 1}, "rows": [{"tool": "t", "calls": 1}]}}), data({"records": []})))
        self.assertFalse(passes(stats, data({"records": [{"tool": "t", "note": "x" * 500}]}), data({"records": []})), "longer, but no summary")
        docs = effect("get_content_assist", "extendedDocumentation")
        plain = data({"proposals": [{"displayString": "Курс(Валюта)"}]})
        self.assertTrue(passes(docs, data({"proposals": [{"displayString": "Курс(Валюта)", "documentation": "d"}]}), plain))
        self.assertFalse(passes(docs, data({"proposals": [{"displayString": "Курс(Валюта)"}, {"displayString": "Другое()"}]}), plain), "longer, but no descriptions")
        import base64
        from scanner import model as m
        pic = effect("export_common_picture", "variant")
        sel = lambda b64: data({"variants": [{"name": "Picture.png"}], "selected": {"name": "Picture.png", "pngBase64": b64}})
        self.assertTrue(passes(pic, sel(base64.b64encode(m._png(3)).decode()), data({"variants": [{"name": "Picture.png"}]})), "another encoding of a picture")
        for bad in (m.PNG[:8] + b"x", m.PNG[:-4], m.PNG[:-2] + b"\0\0"):
            self.assertFalse(passes(pic, sel(base64.b64encode(bad).decode()), data({"variants": [{"name": "Picture.png"}]})), "a cut or damaged PNG")
        self.assertFalse(passes(pic, sel(""), data({"variants": [{"name": "Picture.png"}]})), "a selected variant with no bytes")
        self.assertFalse(passes(pic, sel("not base64!"), data({"variants": [{"name": "Picture.png"}]})), "bytes that do not decode")
        bm = effect("get_bm_activity", "maxFrames")
        self.assertTrue(passes(bm, data({"verdict": "idle", "uiThread": {"topFrames": ["a"]}}), data({"verdict": "idle"})))
        self.assertFalse(passes(bm, data({"verdict": "idle", "uiThread": {"topFrames": ["a", "b", "c"]}}), data({"verdict": "idle", "uiThread": {"topFrames": ["a", "b", "c", "d"]}})), "shorter, but three frames")

    def test_negatives_named_in_review_fail(self) -> None:
        from scanner.effects import passes
        top = effect("get_problem_summary", "top")
        head = "| Check code | Severity | Count | Fix registered | Modules |\n| --- | --- | --- | --- | --- |\n"
        g = [f"| `c{i}` | MINOR | {9 - i} |  | 1 |\n" for i in range(3)]
        b = md("**Total:** 24 problems in 3 groups\n\n" + head + "".join(g))
        self.assertTrue(passes(top, md("**Total:** 24 problems in 3 groups (showing top 2)\n\n" + head + g[0] + g[1] + "| *(1 other groups)* |  | 7 |  |  |\n"), b))
        self.assertFalse(passes(top, b, b), "three named groups reused unchanged for top=2")
        ctx = effect("search_in_dcs", "contextLines")
        full = "**Line 4:**\n```xml\n2: <a>\n3: <b>\n4: ВЫБРАТЬ Т.Ссылка\n5: <c>\n```\n\n"
        self.assertTrue(passes(ctx, md("**Line 4:**\n```xml\n4: ВЫБРАТЬ Т.Ссылка\n```\n"), md(full)))
        self.assertFalse(passes(ctx, md(full.rstrip("\n")), md(full)), "the whole context, only shortened outside the block")
        guide = effect("get_tool_guide", "mode")
        whole = md("# modify_metadata\n\n## Parameters\n\nlong text " * 20 + "\n## Guide\n\n## Setting the data type\n")
        sections = "## Sections\n\n| Section | Anchor |\n| --- | --- |\n"
        self.assertTrue(passes(guide, md("# modify_metadata\n\n" + sections + "| Parameters | #parameters |\n| Guide | #guide |\n| Setting the data type | #setting-the-data-type |\n"), whole))
        self.assertFalse(passes(guide, md("# modify_metadata\n\n" + sections), whole), "a contents table with no rows")
        core = md("# modify_metadata\n\n## Parameters\n\nlong text " * 20 + "\n| Topic | Fetch with |\n| --- | --- |\n| Guide | section=#guide |\n| Setting the data type | section=#setting-the-data-type |\n")
        self.assertTrue(passes(guide, md("# modify_metadata\n\n" + sections + "| Parameters | #parameters |\n| Guide | #guide |\n| Setting the data type | #setting-the-data-type |\n"), core), "topics the default answer lists only in its table")
        stats = effect("get_mcp_history", "includeStats")
        data = lambda d: Answer({"result": {"content": [{"type": "text", "text": "OK - "}], "structuredContent": d}})
        ok = {"summary": {"totalCalls": 3}, "rows": [{"tool": "a", "calls": 2}, {"tool": "b", "calls": 1}]}
        self.assertTrue(passes(stats, data({"matched": 3, "stats": ok}), data({"matched": 3})))
        self.assertFalse(passes(stats, data({"matched": 9, "stats": {"summary": {"totalCalls": 1}, "rows": [{"tool": "a", "calls": 1}]}}), data({"matched": 9})), "stats of the page only")
        self.assertFalse(passes(stats, data({"matched": 10, "records": [{"tool": "a"}]}), data({"matched": 9})), "a counter grew, no stats")
        self.assertFalse(passes(stats, data({"matched": 9, "stats": {"summary": {"totalCalls": 5}, "rows": ok["rows"]}}), data({"matched": 9})), "rows that do not add up")

    def test_negatives_of_the_second_review_fail(self) -> None:
        from scanner.effects import passes
        data = lambda d: Answer({"result": {"content": [{"type": "text", "text": "OK - "}], "structuredContent": d}})
        ok = lambda tool, param, a, b: self.assertTrue(passes(effect(tool, param), a, b), f"{tool}.{param}")
        no = lambda tool, param, a, b, why: self.assertFalse(passes(effect(tool, param), a, b), why)
        full = "**Line 4:**\n```xml\n3: <b>\n4: ВЫБРАТЬ Т.Ссылка\n5: <c>\n```\n"
        ok("search_in_dcs", "contextLines", md("## Search Results for \"Т.Ссылка\"\n```xml\n4: ВЫБРАТЬ Т.Ссылка\n```\n"), md(full))
        no("search_in_dcs", "contextLines", md("## Search Results for \"Т.Ссылка\"\n```xml\n3: <b>\n```\n"), md(full), "a neighbour instead of the match")
        head = "| Check code | Severity | Count | Fix registered | Modules |\n| --- | --- | --- | --- | --- |\n"
        g = [f"| `c{i}` | MINOR | {9 - i} |  | 1 |\n" for i in range(3)]
        b = md("**Total:** 24 problems in 3 groups\n\n" + head + "".join(g))
        no("get_problem_summary", "top", md("**Total:** 24 problems in 3 groups\n\n" + head + g[1] + g[2] + "| *(1 other groups)* |  | 9 |  |  |\n"), b, "the bottom two groups")
        plain = data({"proposals": [{"displayString": "Курс(Валюта)"}, {"displayString": "Пересчитать()"}]})
        doc = lambda *ps: data({"proposals": [{"displayString": p, "documentation": "d"} for p in ps]})
        ok("get_content_assist", "extendedDocumentation", doc("Курс(Валюта)", "Пересчитать()"), plain)
        no("get_content_assist", "extendedDocumentation", doc("Курс()", "Пересчитать()"), plain, "a changed signature")
        no("get_content_assist", "extendedDocumentation", doc("Курс(Валюта)", "Курс(Валюта)", "Пересчитать()"), plain, "a repeated proposal")
        summary = "## Controlled property mismatches\n\n**Mismatches:** 0 · **Unavailable:** 0 · **Adopted objects scanned:** 1\n\n| Object | Property | Controlled | Base | Status |\n| --- | --- | --- | --- | --- |\n"
        ok("get_metadata_details", "controlledMismatches", md(summary + "| Configuration | modalityUseMode | Checked: DontUse | DontUse | MATCH |\n"), md("## Configuration\n"))
        no("get_metadata_details", "controlledMismatches", md(summary + "| Configuration |  |  |  |  |\n"), md("## Configuration\n"), "a row of empty cells")
        no("get_metadata_details", "controlledMismatches", md(summary + "| Configuration | modalityUseMode | Checked: DontUse | Use | MISMATCH |\n"), md("## Configuration\n"), "a mismatch the summary does not count")
        no("get_bm_activity", "maxFrames", data({"verdict": "idle", "uiThread": {"topFrames": "a, b, c"}}), data({"verdict": "idle"}), "stack frames as a string")
        ok("get_bm_activity", "maxFrames", data({"verdict": "idle"}), data({"verdict": "idle"}))
        no("get_tech_log", "profile", md("## locks\n"), md("## Profiles\n"), "the heading alone")
        xml = lambda history, *ev: md("```xml\n<config xmlns=\"http://v8.1c.ru/v8/tech-log\"><log history='%s'>%s</log></config>\n```\n" % (history, "".join(f'<event><eq property="name" value="{e}"/></event>' for e in ev)))
        ok("manage_tech_log", "historyHours", xml(13, "SDBL"), xml(1, "SDBL"))
        no("manage_tech_log", "historyHours", md(xml(1, "SDBL").text + '<!-- history="13" -->'), xml(1, "SDBL"), "13 only in a comment")
        ok("manage_tech_log", "profile", xml(1, "TLOCK", "TTIMEOUT", "TDEADLOCK"), xml(1, "SDBL"))
        no("manage_tech_log", "profile", md(xml(1, "EXCP").text + "\nTLOCK TTIMEOUT TDEADLOCK\n"), xml(1, "SDBL"), "lock events named outside the capture")
        topics = "| Topic | Fetch with |\n| --- | --- |\n| Setting the data type | section=#setting-the-data-type |\n"
        core = md("# modify_metadata\n\n## Parameters\n\nlong " * 30 + "\n## Guide\n\n" + topics)
        contents = "# modify_metadata\n\n## Sections\n\n| Section | Anchor |\n| --- | --- |\n"
        ok("get_tool_guide", "mode", md(contents + "| Parameters | #parameters |\n| Guide | #guide |\n| Setting the data type | #setting-the-data-type |\n"), core)
        no("get_tool_guide", "mode", md(contents + "| Parameters | #missing |\n| Parameters | #missing |\n| Parameters | #missing |\n"), core, "one section three times with a wrong anchor")
        no("get_tool_guide", "mode", md(contents + "| Parameters | #parameters |\n| Guide | #guide |\n| Setting the data type | #x |\n"), core, "an anchor that is not the topic's")
        no("get_tool_guide", "mode", md(contents + "| Parameters | #parameters |\n| Guide | #guide |\n"), core, "a topic left out")

    def test_lines_shown_are_lines_of_the_whole_answer(self) -> None:
        e = effect("search_in_code", "limit")
        lines = [f"CommonModule.Run Module:{i} [Procedure P]: Calc();" for i in range(1, 10)]
        b = md("Total: 9 matching lines in 2 files\n\n```text\n" + "\n".join(lines) + "\n```")
        self.assertTrue(e.test(md("Total: 9 (2 shown)\n\n```text\n" + "\n".join(lines[3:5]) + "\n```"), b))
        self.assertFalse(e.test(md("Total: 9 (2 shown)\n\n```text\n" + lines[0] + "\nCommonModule.Run Module:99 [Procedure P]: Calc();\n```"), b))
        self.assertFalse(e.test(md("Total: 9 (2 shown)\n\n```text\n" + lines[0] + "\n" + lines[0] + "\n```"), b))
        self.assertFalse(e.test(b, b))


if __name__ == "__main__":
    unittest.main()
