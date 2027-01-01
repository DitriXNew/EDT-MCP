"""One attempt: a new EDT with a build, observed by a process of its own, and what it left as one record."""

from __future__ import annotations

import hashlib
import json
import os
import platform
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from . import compare, fixture
from .edt import START, Edt, NoLauncher, NoServer, build_of, bundles_of, java_of, stop_tree

ROOT = Path(__file__).resolve().parents[1]
E2E = ROOT.parent / "e2e"
CALL = 180  # seconds one HTTP exchange may be silent: MCP_CALL_TIMEOUT of the harness
RETRY = 120  # seconds the harness repeats a call refused because the project is building
# The longest silence of a healthy worker: a call, its repeats and the background job it became. A server that sends
# a byte now and then never runs into CALL, so the worker is stopped from outside.
STALL = 2 * CALL + RETRY + 30


def scanner_id() -> str:
    """What asks the questions and reads the answers. Two observations compare only when this is the same."""
    own = [p for p in ROOT.rglob("*") if p.suffix in (".py", ".json", ".sha256") and not p.name.startswith("test_") and not {"cache", "results", "__pycache__"} & set(p.relative_to(ROOT).parts)]
    h = hashlib.sha256()
    for path in [*sorted(own), E2E / "harness.py", E2E / "tools" / "test_edt_log_ratchet.py"]:
        h.update(f"{path.relative_to(ROOT.parent).as_posix()}\0".encode() + path.read_bytes().replace(b"\r\n", b"\n") + b"\0")
    return h.hexdigest()[:16]


def identity(home: Path, java: Path | None) -> dict:
    """Everything but the build under test that shapes the answers."""
    return {"scanner": scanner_id(), "edt": build_of(home), "bundles": bundles_of(home), "java": java_of(java), "machine": f"{platform.system()}-{platform.machine()}"}


def usable(saved: object, wanted: dict) -> bool:
    """Whether a kept observation can stand for a scan made now: a whole one, made the same way."""
    if not isinstance(saved, dict) or saved.get("complete") is not True or not isinstance(saved.get("identity"), dict):
        return False
    planned = {p["id"] for p in json.loads((ROOT / "probes.json").read_text(encoding="utf-8"))}
    return {k: saved["identity"].get(k) for k in wanted} == wanted and isinstance(saved.get("probes"), dict) and set(saved["probes"]) == planned \
        and isinstance(saved.get("tools"), dict) and bool(saved["tools"])


def new_box() -> Path:
    """A new temporary folder whose name differs from run to run in digits only: the log ratchet folds digits."""
    while True:
        box = Path(tempfile.gettempdir()).resolve() / f"release-scan-{time.time_ns()}"
        try:
            box.mkdir(mode=0o700)
            return box
        except FileExistsError:
            continue


def initialize(home: Path, java: Path | None, end: float) -> None:
    """Lets a freshly installed EDT resolve its bundles before the first attempt.

    The start that resolves them fills the registry of extensions in another order than the later ones, and what EDT
    does depends on that order: it imports the objects an extension adopts without their properties. The first attempt
    would differ from the rest. What was resolved is kept only for a start with the same command and environment, a
    locale included, so this is the start of an attempt with one option more."""
    box = new_box()
    edt = None
    try:
        edt = Edt(home, box, java, only_initialize=True)
        edt.proc.wait(max(0, min(START, end - time.monotonic())))
    except (NoLauncher, subprocess.TimeoutExpired):
        pass  # the attempt that follows meets the same and tells it
    finally:
        if edt:
            edt.stop()
        shutil.rmtree(box, ignore_errors=True)


def attempt(home: Path, java: Path | None, end: float, evidence: Path | None = None) -> dict:
    """{"complete": bool, "tools", "probes", "steps"} and, for an attempt cut short, "stop": code, "at": probe, "tool"."""
    box = new_box()
    edt = None
    try:
        for last in (False, True):
            try:
                edt = Edt(home, box, java)
                edt.wait(min(START, end - time.monotonic()))
                break
            except NoLauncher:
                return cut("build-not-found")
            except NoServer:
                if time.monotonic() > end:
                    return cut("time-budget")
                edt.stop()  # type: ignore[union-attr]
                if last or not edt.port_taken():  # type: ignore[union-attr]
                    return cut("server-not-started")
                shutil.rmtree(box / "ws", ignore_errors=True)  # another process took the port: once more on a new one
        fixture.write(edt.files)  # type: ignore[union-attr]
        return observed(edt, end, evidence)  # type: ignore[arg-type]
    finally:
        if edt:
            edt.stop()
            if evidence:
                keep_logs(edt, evidence)
        shutil.rmtree(box, ignore_errors=True)


def cut(code: str, at: str = "", tool: str = "", **facts: object) -> dict:
    return {"complete": False, "stop": code, "at": at, "tool": tool, **facts}


def keep_logs(edt: Edt, evidence: Path) -> None:
    for log in [edt.log, *(edt.ws / ".metadata").glob("*.log"), edt.ws / ".metadata" / ".log"]:
        if log.is_file():
            shutil.copy(log, evidence / ("edt" + log.name if log.name.startswith(".") else log.name))


def observed(edt: Edt, end: float, evidence: Path | None) -> dict:
    lines = edt.box / "observed.jsonl"
    lines.touch()
    env = {k: v for k, v in os.environ.items() if not k.startswith(("MCP_", "EDT_MCP_", "E2E_"))}
    env.update(MCP_HOST="127.0.0.1", MCP_PORT=str(edt.port), MCP_CALL_TIMEOUT=str(CALL), E2E_BUILDING_RETRY_TIMEOUT=str(RETRY), EDT_MCP_EDT_WORKSPACE=str(edt.ws),
               EDT_MCP_ALLOWED_ROOTS=edt.roots, PYTHONDONTWRITEBYTECODE="1", PYTHONIOENCODING="utf-8", NO_PROXY="127.0.0.1", no_proxy="127.0.0.1")
    cmd = [sys.executable, str(ROOT / "observe.py"), "--workspace", str(edt.ws), "--files", str(edt.files), "--probes", str(ROOT / "probes.json"), "--out", str(lines)]
    if evidence:
        evidence.mkdir(parents=True, exist_ok=True)
        cmd += ["--evidence", str(evidence)]
    with open(edt.box / "worker.log", "wb") as log:  # never printed: a traceback may quote an answer
        worker = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=log, stderr=log, env=env, start_new_session=os.name != "nt")
    try:
        why = watch(worker, lines, end, STALL)
    finally:
        stop_tree(worker)
        if evidence:
            shutil.copy(edt.box / "worker.log", evidence)
    return record(lines, why, edt.alive)


def watch(worker: subprocess.Popen, lines: Path, end: float, stall: float) -> str:
    """Waits for the worker; the reason code when it had to be stopped, or an empty string."""
    size, moved = -1, time.monotonic()
    while worker.poll() is None:
        now = time.monotonic()
        if lines.stat().st_size != size:
            size, moved = lines.stat().st_size, now
        if now > end:
            return "time-budget"
        if now - moved > stall:
            return "no-answer"
        time.sleep(0.5)
    return "" if worker.returncode == 0 else "scanner-failed"


def record(lines: Path, why: str, alive: object) -> dict:
    """The worker's lines as one observation. Without its last line the attempt is cut short, whatever came before."""
    tools, steps, turns, asked, stop, whole = {}, {}, {}, {}, "", False
    for line in lines.read_text(encoding="utf-8").splitlines():
        try:
            fact = json.loads(line)
        except ValueError:
            break  # the worker was stopped in the middle of a line
        kind = fact.pop("kind")
        if kind == "tools":
            tools = fact["tools"]
        elif kind == "call":
            asked = fact
        elif kind == "step":
            steps[fact["id"]] = {"tool": fact["tool"], "outcome": fact["outcome"], "log": fact["log"]}
        elif kind == "probe":
            turns.setdefault(fact["id"], []).append(fact)
        elif kind == "stop":
            stop = fact["code"]
        whole = kind == "end"
    probes = {i: compare.merge(t) for i, t in turns.items() if len(t) == 2}
    if whole and not why:
        return {"complete": True, "tools": tools, "steps": steps, "probes": probes}
    code = why or stop or "scanner-failed"
    if code in ("no-answer", "no-connection", "malformed") and not alive():  # type: ignore[operator]
        code = "server-down"
    return cut(code, asked.get("id", ""), asked.get("tool", ""), tools=tools, steps=steps, probes=probes)
