"""The worker and the watchdog over it, against a server that answers as the plugin does, or fails to."""

from __future__ import annotations

import argparse
import http.server
import json
import socketserver
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

import observe
from scanner import collect, edt
from scanner.e2e import harness, ratchet

TEXT = {"type": "string"}
CANARY = "CANARY-7f3a"


def entry(name: str, *parameters: str, read_only: bool = True) -> dict:
    return {"name": name, "description": CANARY, "annotations": {"readOnlyHint": read_only}, "inputSchema": {"type": "object", "properties": {p: TEXT for p in parameters}}}


def said(text: str, **more: object) -> dict:
    return {"content": [{"type": "text", "text": text}], **more}


class Plugin(http.server.ThreadingHTTPServer):
    """A server that writes its log into `ws` and creates the projects it is asked to import."""

    daemon_threads = True

    def __init__(self, ws: Path):
        super().__init__(("127.0.0.1", 0), Handler)
        self.ws, self.log = ws, ws / ".metadata" / ".log"
        self.log.parent.mkdir(parents=True)
        self.log.touch()
        self.tools = [entry("get_project_errors", "projectName"), entry("import_configuration_from_xml", "projectName", "importPath", read_only=False),
                      entry("list_projects", "format"), entry("get_problem_summary", "projectName"), entry("get_job_status", "jobId", "waitSeconds"),
                      entry("ask", "q"), entry("write", "q", read_only=False)]
        self.calls: list[tuple[str, dict]] = []
        self.answers: dict = {}  # tool → what to answer instead: a result, or a function of the handler
        self.raw = None          # a function of (handler, message) that takes over the whole exchange
        self.url = f"http://127.0.0.1:{self.server_port}"
        threading.Thread(target=self.serve_forever, daemon=True).start()

    def handle_error(self, request: object, client_address: object) -> None:
        pass  # a client that was stopped

    def write_log(self, severity: int, message: str) -> None:
        with open(self.log, "a", encoding="utf-8") as out:
            out.write(f"!ENTRY com.ditrix.edt.mcp.server {severity} 0 {time.strftime('%Y-%m-%d %H:%M:%S')}.000\n!MESSAGE {message}\n")

    def answer(self, tool: str, args: dict) -> dict:
        if tool in self.answers:
            given = self.answers[tool]
            return given(args) if callable(given) else given
        if tool == "get_project_errors":
            self.write_log(2, f"Failed tools/call: get_project_errors - Project not found: {args['projectName']}")
            return said("Project not found", isError=True)
        if tool == "import_configuration_from_xml":
            (self.ws / args["projectName"]).mkdir(exist_ok=True)
            return said("**Imported:** yes")
        if tool == "list_projects":
            rows = [{"name": p.name, "state": "ready"} for p in self.ws.iterdir() if p.name != ".metadata"]
            return said("{}", structuredContent={"projects": rows})
        return said(f"**Answer:** {tool}")


class Handler(http.server.BaseHTTPRequestHandler):
    server: Plugin
    protocol_version = "HTTP/1.1"

    def log_message(self, *args: object) -> None:
        pass

    def send(self, body: object, status: int = 200) -> None:
        data = body if isinstance(body, bytes) else json.dumps(body, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self) -> None:
        self.send(b"ok")

    def do_POST(self) -> None:
        message = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        s = self.server
        if s.raw and s.raw(self, message):
            return
        method, params = message["method"], message.get("params") or {}
        if "id" not in message:
            return self.send(b"", 202)
        result: dict = {}
        if method == "initialize":
            result = {"serverInfo": {"name": "p", "version": "1.2.3"}}
        elif method == "tools/list":
            at = int(params.get("cursor", 0))
            result = {"tools": s.tools[at:at + 2], **({"nextCursor": str(at + 2)} if at + 2 < len(s.tools) else {})}
        elif method == "tools/call":
            s.calls.append((params["name"], params["arguments"]))
            result = s.answer(params["name"], params["arguments"])
        self.send({"jsonrpc": "2.0", "id": message["id"], "result": result})


ASK = [{"id": "ask", "tool": "ask", "args": {"q": "1"}}]


class Case(unittest.TestCase):
    def setUp(self) -> None:
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.box = Path(folder.name).resolve()
        (self.box / "files").mkdir()
        (self.box / "files" / "metadata-tags.yaml").write_text("tags: []\n", encoding="utf-8")
        self.server = Plugin(self.box / "ws")
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def observe(self, probes: list[dict] = ASK) -> dict:
        """The worker's own run() on the harness of this process, its pauses cut out."""
        (self.box / "probes.json").write_text(json.dumps(probes), encoding="utf-8")
        lines = self.box / "observed.jsonl"
        lines.write_text("", encoding="utf-8")
        args = argparse.Namespace(workspace=self.box / "ws", files=self.box / "files", probes=self.box / "probes.json", out=lines, evidence=None)
        keep = {name: getattr(harness, name) for name in ("_post", "_SESSION_ID", "_OUTPUT_SCHEMAS", "_TIMED_OUT", "_FIXTURES_FROZEN", "RUN_STARTED_AT")}
        with mock.patch.dict("os.environ", {"EDT_MCP_ALLOWED_ROOTS": f"scan={self.box / 'files'}"}), \
                mock.patch.multiple(harness, MCP_URL=self.server.url + "/mcp", MCP_PORT=str(self.server.server_port), CALL_TIMEOUT=1.0, BUILDING_RETRY_TIMEOUT=0), \
                mock.patch.object(ratchet, "RUN_STARTED_AT", 0), mock.patch.object(time, "sleep"), mock.patch.object(sys, "argv", ["observe.py", *(
                    x for k, v in vars(args).items() if v is not None for x in (f"--{k}", str(v)))]):
            try:
                self.assertEqual(observe.main(), 0)
            finally:
                for name, value in keep.items():
                    setattr(harness, name, value)
        return collect.record(lines, "", lambda: True)


class Answers(Case):
    def test_a_whole_observation(self) -> None:
        seen = self.observe()
        self.assertTrue(seen["complete"], seen)
        self.assertEqual(len(seen["tools"]), 7, "every page of tools/list")
        self.assertEqual((seen["probes"]["ask"]["outcome"], len(seen["probes"]["ask"]["facts"])), ("ok", 1))
        self.assertEqual([c for c in self.server.calls if c[0] == "ask"], [("ask", {"q": "1"})] * 2)
        self.assertNotIn(CANARY, json.dumps(seen))

    def test_how_a_call_can_end(self) -> None:
        def silent(handler: Handler, message: dict) -> bool:
            if (message.get("params") or {}).get("name") != "ask":
                return False
            time.monotonic()
            threading.Event().wait(3)
            return True

        def reply(body: object, status: int = 200) -> object:
            def answer(handler: Handler, message: dict) -> bool:
                if (message.get("params") or {}).get("name") != "ask":
                    return False
                handler.send(body(message) if callable(body) else body, status)
                return True
            return answer
        whole = lambda m, **more: {"jsonrpc": "2.0", "id": m["id"], **more}  # noqa: E731
        for name, raw, want in [
            ("a JSON-RPC error", reply(lambda m: whole(m, error={"code": -32000, "message": CANARY})), "protocol-error"),
            ("not JSON", reply(b"<html>"), "malformed"),
            ("JSON cut short", reply(b'{"jsonrpc": "2.0", "id": 1, "resu'), "malformed"),
            ("an answer to another request", reply(lambda m: {"jsonrpc": "2.0", "id": -1, "result": said("x")}), "malformed"),
            ("a result and an error", reply(lambda m: whole(m, result=said("x"), error={})), "malformed"),
            ("neither", reply(whole), "malformed"),
        ]:
            with self.subTest(name):
                self.server.raw = raw
                seen = self.observe()
                self.assertEqual(seen["probes"]["ask"]["outcome"], want)
                self.assertNotIn(CANARY, json.dumps(seen))
        self.server.raw = None
        for name, result, want in [("a refusal", said("no", isError=True), "refused"), ("a refusal in JSON", said("{}", structuredContent={"success": False, "error": "x"}), "refused")]:
            with self.subTest(name):
                self.server.answers["ask"] = result
                self.assertEqual(self.observe()["probes"]["ask"]["outcome"], want)
        self.server.answers = {}
        self.server.raw = silent
        seen = self.observe()
        self.assertEqual((seen["complete"], seen["stop"], seen["at"]), (False, "no-answer", "ask"))

    def test_an_answer_that_breaks_its_own_schema(self) -> None:
        next(t for t in self.server.tools if t["name"] == "ask")["outputSchema"] = {"type": "object", "required": ["n"], "properties": {"n": {"type": "integer"}}}
        self.server.answers["ask"] = said("{}", structuredContent={"n": "one"})
        self.assertEqual(self.observe()["probes"]["ask"]["outcome"], "schema-violation")

    def test_a_job_is_followed_to_its_answer(self) -> None:
        # as BackgroundJobs renders them: the pending answer and the finished job
        self.server.answers["ask"] = said("---\nstatus: running\njobId: job-1\n---\n\nThe search goes on.\n")
        self.server.answers["get_job_status"] = said("# Background job: done\n\n| Field | Value |\n|---|---|\n| jobId | job-1 |\n\n## Result\n\n**Answer:** found\n")
        direct = {"ask": said("**Answer:** found\n")}
        pending = self.observe()
        self.server.answers = direct
        self.assertEqual(pending["probes"]["ask"], self.observe()["probes"]["ask"])

    def test_a_write_and_an_error_entry_are_told_with_the_call_that_made_them(self) -> None:
        def answer(args: dict) -> dict:
            (self.box / "ws" / "Demo" / "a.txt").write_text(str(time.time_ns()), encoding="utf-8")
            self.server.write_log(4, f"swallowed {CANARY}")
            return said("**Answer:** ask")
        self.server.answers["ask"] = answer
        seen = self.observe([{"id": "before", "tool": "list_projects", "args": {}}, *ASK])
        self.assertEqual([(p["wrote"], len(p["log"])) for p in seen["probes"].values()], [(False, 0), (True, 1)])
        self.assertNotIn(CANARY, json.dumps(seen))


class Boundary(Case):
    def test_only_a_reading_call_is_made(self) -> None:
        seen = self.observe([{"id": "w", "tool": "write", "args": {"q": "1"}}, {"id": "p", "tool": "ask", "args": {"nope": "1"}}, {"id": "g", "tool": "gone", "args": {}}])
        self.assertEqual({p["outcome"] for p in seen["probes"].values()}, {"not-offered"})
        self.assertFalse({"write", "ask", "gone"} & {c[0] for c in self.server.calls})

    def test_the_catalogue_reads(self) -> None:
        """Every call of the catalogue is one this check lets through on the tools of this checkout."""
        listed = {t["name"]: t for t in json.loads((collect.E2E / "tools_list.golden.json").read_text(encoding="utf-8"))}
        probes = json.loads((collect.ROOT / "probes.json").read_text(encoding="utf-8"))
        self.assertEqual([p["id"] for p in probes if not observe.askable(p, listed)], [])
        self.assertEqual(len({p["id"] for p in probes}), len(probes))
        self.assertLessEqual({k for p in probes for k in p}, {"id", "tool", "args", "form", "varies"})

    def test_nothing_is_imported_into_a_server_that_does_not_own_the_workspace(self) -> None:
        self.server.log = self.box / "elsewhere.log"
        seen = self.observe()
        self.assertEqual((seen["complete"], seen["stop"]), (False, "not-our-server"))
        self.assertNotIn("import_configuration_from_xml", {c[0] for c in self.server.calls})

    def test_a_setup_call_the_build_does_not_admit_as_a_read_is_never_sent(self) -> None:
        self.server.tools = [entry("get_problem_summary", "projectName", read_only=False) if t["name"] == "get_problem_summary" else t for t in self.server.tools]
        seen = self.observe()
        self.assertEqual((seen["complete"], seen["stop"]), (False, "call-not-read-only"))
        self.assertNotIn("get_problem_summary", {c[0] for c in self.server.calls})
        self.assertNotIn("ask", {c[0] for c in self.server.calls})

    def test_nothing_is_asked_of_a_project_that_did_not_load(self) -> None:
        self.server.answers["import_configuration_from_xml"] = said("**Error:** x", isError=True)
        seen = self.observe()
        self.assertEqual((seen["stop"], seen["at"], seen["probes"]), ("fixture-not-loaded", "fixture/Demo", {}))

    def test_an_import_that_goes_on_as_a_job_is_waited_for(self) -> None:
        def start(args: dict) -> dict:
            (self.box / "ws" / args["projectName"]).mkdir(exist_ok=True)
            return said("---\nstatus: running\njobId: job-1\n---\n\nPending\n")
        self.server.answers["import_configuration_from_xml"] = start
        self.server.answers["get_job_status"] = said("# Background job: done\n\n| Field | Value |\n|---|---|\n| jobId | job-1 |\n\n## Result\n\n**Imported:** yes\n")
        self.assertTrue(self.observe()["complete"])

    def test_edt_gets_no_destructive_consent_and_no_token(self) -> None:
        with mock.patch.dict("os.environ", {"EDT_MCP_DESTRUCTIVE_CONSENT": "allow", "GH_TOKEN": "x", "GITHUB_TOKEN": "x", "GIT_DIR": "x"}), \
                mock.patch.object(edt, "launcher", return_value=Path("1cedt")), mock.patch.object(edt.subprocess, "Popen") as started:
            edt.Edt(Path("home"), self.box / "new")
        env = started.call_args.kwargs["env"]
        self.assertFalse({"EDT_MCP_DESTRUCTIVE_CONSENT", "GH_TOKEN", "GITHUB_TOKEN", "GIT_DIR"} & set(env))


class Initialize(unittest.TestCase):
    def test_it_is_the_start_of_an_attempt_with_one_option_more(self) -> None:
        """Anything else in the command or the environment, and EDT resolves its bundles again in the first attempt."""
        with tempfile.TemporaryDirectory() as folder, mock.patch.object(edt, "launcher", return_value=Path("eclipse")), \
                mock.patch.object(edt, "free_port", return_value=1), mock.patch.object(edt.subprocess, "Popen") as started:
            for box in (Path(folder) / "a", Path(folder) / "b"):
                edt.Edt(Path("home"), box, only_initialize=box.name == "a")
        first, second = ((c.args[0], c.kwargs["env"]) for c in started.call_args_list)
        box = lambda name: json.dumps(str(Path(folder) / name))[1:-1]  # noqa: E731  (as it is written inside JSON)
        said = lambda what: json.loads(json.dumps(what).replace(box("a"), "<box>").replace(box("b"), "<box>"))  # noqa: E731
        self.assertEqual([part for part in said(first[0]) if part != "-initialize"], said(second[0]))
        self.assertLess(first[0].index("-initialize"), first[0].index("-vmargs"))
        self.assertEqual(said(first[1]), said(second[1]))

    def test_one_that_fails_is_left_to_the_attempt(self) -> None:
        for end in (None, subprocess.TimeoutExpired("eclipse", 1)):
            with self.subTest(end), mock.patch.object(collect, "Edt") as started:
                started.return_value.proc.wait.side_effect = end
                collect.initialize(Path("home"), None, time.monotonic() + 60)
                started.return_value.stop.assert_called_once_with()
                self.assertFalse(started.call_args.args[1].exists())


class Watchdog(Case):
    """A server that sends a byte now and then never runs into a socket timeout: the worker is stopped from outside."""

    def watched(self, stall: float, end: float) -> dict:
        started = argparse.Namespace(box=self.box, ws=self.box / "ws", files=self.box / "files", port=self.server.server_port, roots=f"scan={self.box / 'files'}",
                                     alive=lambda: edt.healthy(self.server.server_port, 2))
        with mock.patch.object(collect, "STALL", stall):
            return collect.observed(started, time.monotonic() + end, None)  # type: ignore[arg-type]

    def test_a_trickling_answer(self) -> None:
        def trickle(handler: Handler, message: dict) -> bool:
            handler.send_response(200)
            handler.send_header("Content-Length", "1000000")
            handler.end_headers()
            try:
                while True:
                    handler.wfile.write(b" ")
                    handler.wfile.flush()
                    time.sleep(0.1)
            except OSError:
                return True
        self.server.raw = trickle
        began = time.monotonic()
        self.assertEqual(self.watched(2, 60)["stop"], "no-answer")
        self.assertLess(time.monotonic() - began, 40)
        self.assertEqual(self.watched(60, 2)["stop"], "time-budget")

    def test_a_health_answer_that_never_ends(self) -> None:
        class Slow(socketserver.StreamRequestHandler):
            def handle(self) -> None:
                try:
                    self.wfile.write(b"HTTP/1.1 200 OK\r\n")
                    while True:
                        self.wfile.write(b"X-A: b\r\n")
                        time.sleep(0.1)
                except OSError:
                    pass
        with socketserver.ThreadingTCPServer(("127.0.0.1", 0), Slow) as server:
            server.daemon_threads = True
            server.block_on_close = False
            threading.Thread(target=server.serve_forever, daemon=True).start()
            began = time.monotonic()
            self.assertFalse(edt.healthy(server.server_address[1], 1))
            self.assertLess(time.monotonic() - began, 5)
            server.shutdown()

    def test_a_worker_that_breaks_is_the_scanners_failure(self) -> None:
        lines = self.box / "o.jsonl"
        lines.write_text('{"kind": "call", "id": "ask", "tool": "ask"}\n{"kind": "pro', encoding="utf-8")
        worker = subprocess.Popen([sys.executable, "-c", "raise SystemExit(1)"])
        why = collect.watch(worker, lines, time.monotonic() + 30, 30)
        seen = collect.record(lines, why, lambda: True)
        self.assertEqual((seen["complete"], seen["stop"], seen["at"]), (False, "scanner-failed", "ask"))

    def test_a_lost_connection_to_a_dead_server_is_the_servers_failure(self) -> None:
        lines = self.box / "o.jsonl"
        lines.write_text('{"kind": "call", "id": "ask", "tool": "ask"}\n{"kind": "stop", "code": "no-connection"}\n', encoding="utf-8")
        self.assertEqual(collect.record(lines, "", lambda: False)["stop"], "server-down")
        self.assertEqual(collect.record(lines, "", lambda: True)["stop"], "no-connection")


if __name__ == "__main__":
    unittest.main()
