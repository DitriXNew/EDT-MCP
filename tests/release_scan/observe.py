#!/usr/bin/env python3
"""Asks one running EDT everything the scan compares and writes the answers down. Started by scan.py, not by hand.

One process per EDT: the e2e harness keeps its session, timeouts and abort latch in module globals, and a call that
never ends can only be stopped together with its process. Every fact is a JSON line written at once, so scan.py sees
what was asked last when it has to stop this process.

It changes nothing but the two projects it imports: a tool is called only when this build itself declares it
read-only, or the e2e suite or MIXED below names the arguments that make the call a read.
"""

from __future__ import annotations

import argparse
import hashlib
import http.client
import json
import sys
import time
from pathlib import Path

from scanner import fixture
from scanner.answer import Reader
from scanner.compare import sealed
from scanner.digest import digest
from scanner.e2e import harness, ratchet

HERE = Path(__file__).resolve().parent
DEMO, EXTENSION = "Demo", "DemoExt"
READY = 420  # seconds for an imported project to become ready
SETTLE, QUIET = 240, 3  # seconds to wait for the background checks; equal readings in a row that mean they are done
# Tools that also write, by the argument that makes them read. harness.READ_ONLY_MODEL_ACTIONS covers the model writers.
MIXED = {"template_content": ("method", {"read", "help"}), "project_checks": ("action", {"list", "profiles"})}
FIXTURE_IMPORT = "import_configuration_from_xml"  # the one write the scan makes, into the workspace it owns


class Stop(Exception):
    """The observation cannot go on; the argument is a reason code of scanner/publish.py."""


class Malformed(ValueError):
    """The answer is not the JSON-RPC envelope of the request."""


def strict(post):
    """harness._post that also checks the envelope: a foreign or two-faced answer must not pass for an empty one."""
    def checked(method, params):
        raw = post(method, params)
        if not isinstance(raw, dict) or raw.get("jsonrpc") != "2.0" or raw.get("id") != harness._REQUEST_ID or ("result" in raw) == ("error" in raw):
            raise Malformed(method)
        if "result" in raw and not isinstance(raw["result"], dict) or "error" in raw and not isinstance(raw["error"], dict):
            raise Malformed(method)
        return raw
    return checked


def tools() -> dict[str, dict]:
    """Every tool of tools/list, all pages: {name: the entry as the server sent it}."""
    found, params, seen = {}, {}, set()
    while True:
        page = harness._post("tools/list", params).get("result") or {}
        if not isinstance(page.get("tools"), list) or not all(isinstance(t, dict) and isinstance(t.get("name"), str) for t in page["tools"]):
            raise Malformed("tools/list")
        found.update({t["name"]: t for t in page["tools"]})
        cursor = page.get("nextCursor")
        if not cursor:
            return found
        if cursor in seen:
            raise Malformed("tools/list")
        seen.add(cursor)
        params = {"cursor": cursor}


def admitted(post, listed: dict[str, dict]):
    """harness._post that sends no tools/call the build does not admit as a read, the fixture import aside.

    Every call goes through it: the probes and also what the harness asks on its own, such as readiness, background
    jobs and the ownership probe."""
    def gated(method, params):
        if method == "tools/call" and isinstance(params, dict):
            tool, args = params.get("name"), params.get("arguments") or {}
            if tool != FIXTURE_IMPORT and not (tool in listed and isinstance(args, dict) and may_call(tool, args, listed[tool])):
                raise Stop("call-not-read-only")
        return post(method, params)
    return gated


def may_call(tool: str, args: dict, entry: dict) -> bool:
    key, reads = MIXED.get(tool, ("", ()))
    return (entry.get("annotations") or {}).get("readOnlyHint") is True or harness._is_read_only_model_action(tool, args) or args.get(key) in reads


def askable(probe: dict, listed: dict[str, dict]) -> bool:
    """This build has the tool and every parameter of the probe, and the call reads. What is missing shows in the contract."""
    entry = listed.get(probe["tool"])
    known = ((entry or {}).get("inputSchema") or {}).get("properties") or {}
    return entry is not None and set(probe["args"]) <= set(known) and may_call(probe["tool"], probe["args"], entry)


def tree(folders: list[Path]) -> str:
    """A digest of every file the scan put into the workspace."""
    h = hashlib.sha256()
    for folder in folders:
        for path in sorted(p for p in folder.rglob("*") if p.is_file()):
            h.update(f"{path.relative_to(folder.parent)}\0{hashlib.sha256(path.read_bytes()).hexdigest()}\n".encode("utf-8", "surrogateescape"))
    return h.hexdigest()[:12]


class Observer:
    def __init__(self, args: argparse.Namespace):
        self.ws, self.files, self.raw = args.workspace, args.files, args.evidence
        self.out = open(args.out, "a", encoding="utf-8")
        self.probes = json.loads(args.probes.read_text(encoding="utf-8"))
        box = str(self.ws.parent)
        self.replace = [(box, "<box>"), (json.dumps(box)[1:-1], "<box>"), (box.replace("\\", "/"), "<box>"),
                        (harness.workspace_id(str(self.ws)), "<workspace>"), (f":{harness.MCP_PORT}/", ":<port>/")]
        self.known = fixture.ids()
        self.logged: dict[str, int] = {}

    def tell(self, kind: str, **facts: object) -> None:
        self.out.write(json.dumps({"kind": kind, **facts}, ensure_ascii=False) + "\n")
        self.out.flush()

    def new_errors(self) -> list[str]:
        """The error entries of the plugin written to the EDT log since the last look."""
        now, _ = ratchet._collect_our_errors(str(self.ws), None)
        fresh = [message for message, count in now.items() if count > self.logged.get(message, 0)]
        self.logged = {m: max(now.get(m, 0), self.logged.get(m, 0)) for m in now.keys() | self.logged.keys()}  # a rotated log forgets
        return fresh

    def ask(self, tool: str, args: dict, call=None) -> tuple[str, object]:
        """(outcome, result): the answer of the server, or how it failed to answer."""
        try:
            result = harness.follow_pending((call or harness.call)(tool, args), tool)
        except (Malformed, json.JSONDecodeError):
            return "malformed", None
        except (harness.E2ECallTimeout, TimeoutError):
            return "no-answer", None
        except (OSError, http.client.HTTPException):
            return "no-connection", None
        except harness.E2ESkip:
            return "skipped", None
        except AssertionError:  # harness.validate_output_schema: the answer breaks the schema the tool advertises
            return "schema-violation", None
        except harness.E2EAssertion:  # a background job that ended without a result or an error
            return "malformed", None
        if result.rpc_error:
            return "protocol-error", result
        if result.is_error or isinstance(result.structured, dict) and result.structured.get("success") is False:
            return "refused", result
        return "ok", result

    def step(self, name: str, tool: str, args: dict, call=None) -> object:
        """A call that prepares the fixture. Its answer is not compared; what it logs is."""
        self.tell("call", id=name, tool=tool)
        outcome, result = self.ask(tool, args, call)
        self.keep(name, outcome, result)
        self.tell("step", id=name, tool=tool, outcome=outcome, log=[digest(m) for m in self.new_errors()])
        if outcome in ("no-answer", "no-connection"):
            raise Stop(outcome)
        return result if outcome == "ok" else None

    def keep(self, name: str, outcome: str, result: object) -> None:
        """--evidence: the answer as it came, for the person at this machine. Never published."""
        if self.raw:
            text = json.dumps(result.raw, ensure_ascii=False, indent=1) if result is not None else outcome
            (self.raw / (name.replace("/", "_") + ".json")).write_text(text, encoding="utf-8")

    def own(self) -> None:
        """The server that answers must be the EDT started on the scan's workspace: it writes the scan's token to that log."""
        ratchet.RUN_STARTED_AT = harness.RUN_STARTED_AT = 0  # the workspace is new: every entry in it is of this run
        token = ratchet._emit_log_probe()
        for _ in range(10):
            if ratchet._collect_our_errors(str(self.ws), token)[1]:
                return
            time.sleep(1)
        raise Stop("not-our-server")

    def load(self, project: str, folder: str, **more: str) -> None:
        args = {"projectName": project, "importPath": harness.rooted(self.files / folder), "waitSeconds": 45, **more}
        result = self.step(f"fixture/{project}", "import_configuration_from_xml", args, lambda _tool, a: harness.import_xml_call(a))
        if result is None or harness.wait_for_named_projects_ready([project], READY, project).get(project) != "ready":
            raise Stop("fixture-not-loaded")

    def settle(self) -> None:
        """Until the background checks stop adding markers and writing files."""
        last, same, end = None, 0, time.monotonic() + SETTLE
        while same < QUIET:
            if time.monotonic() > end:
                raise Stop("fixture-not-settled")
            self.tell("call", id="fixture/settle", tool="get_problem_summary")
            outcome, result = self.ask("get_problem_summary", {"projectName": DEMO})
            if outcome != "ok":
                raise Stop("fixture-not-settled" if outcome == "refused" else outcome)
            now = (Reader(self.replace, self.known).read(result.result), tree(self.projects()))
            same, last = (same + 1 if now == last else 0), now
            time.sleep(2)

    def projects(self) -> list[Path]:
        return [self.ws / DEMO, self.ws / EXTENSION, self.files]

    def run(self) -> None:
        harness._post = strict(harness._post)
        hello = harness.initialize().get("result") or {}
        version = (hello.get("serverInfo") or {}).get("version")
        if isinstance(version, str):
            self.replace.append((version, "<version>"))  # differs between any two builds
        listed = tools()
        self.tell("tools", tools=sealed(listed))
        harness._post = admitted(harness._post, listed)
        self.own()
        self.load(DEMO, "cf", platformVersion="8.5.1")
        self.load(EXTENSION, "cfe", baseProjectName=DEMO)
        settings = self.ws / DEMO / ".settings"
        settings.mkdir(exist_ok=True)
        (settings / "metadata-tags.yaml").write_bytes((self.files / "metadata-tags.yaml").read_bytes())
        if harness.wait_for_named_projects_ready([DEMO, EXTENSION], READY).get(DEMO) != "ready":
            raise Stop("fixture-not-loaded")
        self.settle()
        before = tree(self.projects())
        for turn in (1, 2):  # an answer that differs between two turns of one build cannot tell two builds apart
            for probe in self.probes:
                if not askable(probe, listed):
                    self.tell("probe", turn=turn, id=probe["id"], tool=probe["tool"], outcome="not-offered")
                    continue
                self.tell("call", id=probe["id"], tool=probe["tool"])
                outcome, result = self.ask(probe["tool"], probe["args"])
                self.keep(f"{turn}/{probe['id']}", outcome, result)
                after = tree(self.projects())
                facts = Reader(self.replace, self.known).read(result.result, probe.get("form", ""), frozenset(probe.get("varies", []))) if result is not None else {"facts": [], "wording": ""}
                self.tell("probe", turn=turn, id=probe["id"], tool=probe["tool"], outcome=outcome, wrote=after != before,
                          log=[digest(m) for m in self.new_errors()], **facts)
                before = after
                if outcome == "no-connection" or harness.calls_aborted():
                    raise Stop("no-answer" if outcome == "no-answer" else "no-connection")
        self.own()  # the same server to the end


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("--workspace", "--files", "--probes", "--out"):
        ap.add_argument(name, type=Path, required=True)
    ap.add_argument("--evidence", type=Path)
    seen = Observer(ap.parse_args())
    try:
        seen.run()
    except Stop as e:
        seen.tell("stop", code=str(e))
    except (Malformed, json.JSONDecodeError):
        seen.tell("stop", code="malformed")
    except (harness.E2ECallTimeout, TimeoutError):
        seen.tell("stop", code="no-answer")
    except (OSError, http.client.HTTPException):
        seen.tell("stop", code="no-connection")
    except (AssertionError, harness.E2EAssertion):
        seen.tell("stop", code="fixture-not-loaded")
    else:
        seen.tell("end")
    finally:
        seen.out.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
