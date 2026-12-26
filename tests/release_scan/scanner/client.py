"""MCP client over HTTP: one session, one request at a time, answers parsed into text, structure and an error flag."""

from __future__ import annotations

import contextlib
import http.client
import json
import re
import socket
import threading
import time
import urllib.error
import urllib.request
from typing import Any, Iterator

from .names import PATH, address

PROTOCOL = "2025-11-25"
_LIVE = threading.local()  # the sockets opened under within() on this thread


class _Connection(http.client.HTTPConnection):
    def connect(self) -> None:
        super().connect()
        hold = getattr(_LIVE, "hold", None)
        if hold is not None:
            hold.append(self.sock)


class _Handler(urllib.request.HTTPHandler):
    def http_open(self, req: urllib.request.Request) -> http.client.HTTPResponse:
        return self.do_open(_Connection, req)


OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}), _Handler())  # the server is our own, no proxy needed


@contextlib.contextmanager
def within(limit: float) -> Iterator[None]:
    """The whole exchange by a deadline, the response headers included: a header that trickles in byte by byte
    restarts the socket timeout, so a timer shuts the request's sockets down when the time is up."""
    hold: list[socket.socket] = []
    fired = threading.Event()

    def stop() -> None:
        fired.set()
        for s in list(hold):
            try:
                s.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
    saved, _LIVE.hold = getattr(_LIVE, "hold", None), hold
    timer = threading.Timer(limit, stop)
    timer.daemon = True
    timer.start()
    try:
        yield
        if fired.is_set():  # http.client may take the shut socket's EOF for the end of the headers
            raise TimeoutError(f"the answer did not end in {limit:.0f} s")
    except (OSError, http.client.HTTPException, ValueError) as e:
        if fired.is_set() and not isinstance(e, TimeoutError):
            raise TimeoutError(f"the answer did not end in {limit:.0f} s") from e
        raise
    finally:
        timer.cancel()
        _LIVE.hold = saved
BUSY = re.compile(r"(?i)project is building|still being computed|project is restarting|not ready yet")
JOB = re.compile(r"\*\*Pending:\*\*|# Background job: running")
JOB_ID = re.compile(r"jobId[\"'`:* ]+([0-9A-Za-z][0-9A-Za-z._-]{5,})")


def canon(text: str) -> str:
    return PATH.sub(lambda m: address(m[0]), text)


class Answer:
    def __init__(self, raw: dict[str, Any], seconds: float = 0.0):
        self.raw, self.seconds = raw, seconds
        res = raw.get("result") or {}
        self.rpc = raw.get("error")
        self.error = bool(res.get("isError")) or bool(self.rpc)
        self.silent = bool(self.rpc) and self.rpc.get("code") == "silent"
        self.data = res.get("structuredContent")
        parts = []
        self.image = b""
        for c in res.get("content") or []:
            r = c.get("resource") or {}
            parts.append(c.get("text") or r.get("text") or "")
            if r.get("blob") or c.get("data"):
                self.image = (r.get("blob") or c.get("data")).encode()
        self.text = "\n".join(p for p in parts if p) or (str(self.rpc.get("message")) if self.rpc else "")

    @property
    def d(self) -> dict[str, Any]:
        return self.data if isinstance(self.data, dict) else {}

    @property
    def t(self) -> str:
        """The text with module addresses brought to one form: CommonModules/X/Module.bsl → CommonModule.X Module."""
        return canon(self.text)

    def full(self) -> str:
        """Text and structure together: wherever the server put the answer, it is here."""
        extra = json.dumps(self.data, ensure_ascii=False) if self.data is not None else ""
        return self.text + ("\n" + extra if extra and extra != self.text else "")


def socket_of(r: Any) -> socket.socket | None:
    """The socket under a response: HTTPResponse, then its buffered reader, then the socket reader."""
    x = r
    for _ in range(5):
        if isinstance(x, socket.socket):
            return x
        x = getattr(x, "fp", None) or getattr(x, "raw", None) or getattr(x, "_sock", None)
        if x is None:
            return None
    return None


def read(r: Any, end: float, limit: float) -> str:
    """The whole body by a deadline. The socket timeout restarts on every byte, and read1 can block inside the chunk
    framing, so a timer shuts the socket down at the deadline instead of a check between reads."""
    sock, fired = socket_of(r), threading.Event()

    def stop() -> None:
        fired.set()
        try:
            sock.shutdown(socket.SHUT_RDWR)  # type: ignore[union-attr]
        except OSError:
            pass
    timer = threading.Timer(max(0.0, end - time.monotonic()), stop) if sock else None
    if timer:
        timer.daemon = True
        timer.start()
    late = f"the answer did not end in {limit:.0f} s"
    body = b""
    try:
        while True:
            chunk = r.read1(65536)
            if fired.is_set() or time.monotonic() > end:
                raise TimeoutError(late)
            if not chunk:
                want = r.headers.get("Content-Length") or ""
                if want.isdigit() and len(body) < int(want):  # read1 hands over what came, without a word
                    raise http.client.IncompleteRead(body, int(want) - len(body))
                return body.decode("utf-8", "replace")
            body += chunk
    except (OSError, http.client.HTTPException, ValueError) as e:
        if fired.is_set() and not isinstance(e, TimeoutError):
            raise TimeoutError(late) from e
        raise
    finally:
        if timer:
            timer.cancel()


class Cut(OSError):
    """The connection ended before a complete reply."""


class Hung(ConnectionError):
    """Two calls in a row without an answer: going on would only hit the job time limit."""


class Client:
    def __init__(self, port: int, timeout: float = 120, path: str = "/mcp"):
        self.url, self.timeout = f"http://127.0.0.1:{port}{path}", timeout
        self.session, self.n = "", 0
        self.unanswered = 0  # calls in a row without an answer
        self.deadline = float("inf")  # time.monotonic() after which the scan is stopped as hung
        self.probe = 10.0  # seconds for the health probe
        self.lock = threading.Lock()
        self.tools: dict[str, dict] = {}

    def post(self, message: dict[str, Any], timeout: float | None = None) -> tuple[int, dict[str, str], str]:
        head = {"Content-Type": "application/json; charset=utf-8", "Accept": "application/json, text/event-stream", "MCP-Protocol-Version": PROTOCOL}
        if self.session:
            head["Mcp-Session-Id"] = self.session
        req = urllib.request.Request(self.url, json.dumps(message).encode("utf-8"), head)
        limit = timeout or self.timeout
        end = time.monotonic() + limit
        with within(limit):
            try:
                with OPENER.open(req, timeout=limit) as r:
                    return r.status, dict(r.headers), read(r, end, limit)
            except urllib.error.HTTPError as e:
                with e:
                    return e.code, dict(e.headers), read(e, end, limit)

    def rpc(self, method: str, params: dict[str, Any] | None = None, timeout: float | None = None) -> dict[str, Any]:
        with self.lock:
            self.n += 1
            n = self.n
        start = time.monotonic()
        if start > self.deadline:
            raise Hung(f"{method}: the scan ran past its time limit")
        try:
            status, head, text = self.post({"jsonrpc": "2.0", "id": n, "method": method, "params": params or {}}, timeout)
            reply = self.reply(status, text)
        except (OSError, http.client.HTTPException) as e:  # a hung call or an answer cut off midway is a check result
            self.unanswered += 1
            text = f"No answer in {time.monotonic() - start:.0f} s: {e}"
            # but a second one in a row is, unless a new connection is answered: one pause of the machine
            # can delay two calls at once
            if self.unanswered >= 2 and not self.answers_anew():
                raise Hung(f"{method} {json.dumps(params or {}, ensure_ascii=False)[:300]}: {text}") from e
            return {"error": {"code": "silent", "message": text}}
        self.unanswered = 0
        sid = next((v for k, v in head.items() if k.lower() == "mcp-session-id"), "")
        if sid:
            self.session = sid
        return reply

    @staticmethod
    def reply(status: int, text: str) -> dict[str, Any]:
        """The JSON-RPC reply in a body. A body without one is no answer, whatever the HTTP status."""
        text = text.strip()
        if text.startswith("{"):
            try:
                d = json.loads(text)
            except ValueError:
                raise Cut(f"HTTP {status}, the answer ended before the reply was complete: {text[-200:]}") from None
            if isinstance(d, dict) and ("result" in d or "error" in d):
                return d
            raise Cut(f"HTTP {status}, the answer is not a JSON-RPC reply: {text[:200]}")
        for line in reversed(text.splitlines()):
            if line.startswith("data:"):
                try:
                    d = json.loads(line[5:].strip() or "null")
                except ValueError:
                    continue
                if isinstance(d, dict) and ("result" in d or "error" in d):
                    return d
        raise Cut(f"HTTP {status}, the answer has no reply: {text[:200]}")

    def answers_anew(self) -> bool:
        try:
            with within(self.probe), OPENER.open(self.url.rsplit("/", 1)[0] + "/health", timeout=self.probe) as r:
                return r.status == 200
        except urllib.error.HTTPError as e:
            e.close()
            return False
        except (urllib.error.URLError, OSError):
            return False

    def open(self) -> dict[str, Any]:
        self.session = ""
        r = self.rpc("initialize", {"protocolVersion": PROTOCOL, "capabilities": {}, "clientInfo": {"name": "edt-mcp-release-scan", "version": "1"}})
        self.post({"jsonrpc": "2.0", "method": "notifications/initialized", "params": {}})
        self.tools = {t["name"]: t for t in self.rpc("tools/list").get("result", {}).get("tools", [])}
        return r.get("result", {})

    def call(self, tool: str, args: dict[str, Any] | None = None, timeout: float | None = None, follow: bool = True) -> Answer:
        t = time.monotonic()
        a = Answer(self.rpc("tools/call", {"name": tool, "arguments": args or {}}, timeout), 0)
        while follow and a.error and BUSY.search(a.text) and time.monotonic() < t + 60:  # EDT is recomputing the model and asks to retry
            time.sleep(0.4)
            a = Answer(self.rpc("tools/call", {"name": tool, "arguments": args or {}}, timeout), 0)
        limit = t + (timeout or self.timeout)
        while follow and not a.error and tool != "get_job_status" and time.monotonic() < limit:  # long operations answer with a job id
            running = JOB.search(a.text) or (isinstance(a.data, dict) and a.data.get("status") == "running" and a.data.get("jobId"))
            m = JOB_ID.search(a.full())
            if not running or not m:
                break
            job = Answer(self.rpc("tools/call", {"name": "get_job_status", "arguments": {"jobId": m[1], "waitSeconds": 20}}, 60))
            if "Background job: running" not in job.text and "Background job: queued" not in job.text:
                a = job
                break
        a.seconds = time.monotonic() - t
        return a
