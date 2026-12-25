"""Protocol: sessions, foreign origins, broken messages, hints, resources, the second output mode."""

from __future__ import annotations

import http.client
import json
import time
import urllib.error
import urllib.request
from typing import Any

from .client import OPENER, PROTOCOL, Client, read, within
from .lab import Lab


def raw(url: str, body: Any, head: dict[str, str], method: str = "POST", limit: float = 10) -> tuple[int, str]:
    data = body if isinstance(body, (bytes, type(None))) else json.dumps(body, ensure_ascii=False).encode()
    h = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream", **head}
    end = time.monotonic() + limit
    try:
        with within(limit):
            try:
                with OPENER.open(urllib.request.Request(url, data, h, method=method), timeout=limit) as r:
                    return r.status, read(r, end, limit)[:4000]
            except urllib.error.HTTPError as e:
                with e:
                    return e.code, read(e, end, limit)[:4000]
    except (OSError, http.client.HTTPException) as e:  # an answer that does not end in time is a result, not a scanner crash
        return 0, repr(e)


def run(lab: Lab, port: int) -> None:
    c = Client(port)
    init = c.open()
    s = {"Mcp-Session-Id": c.session, "MCP-Protocol-Version": PROTOCOL}
    ping = {"jsonrpc": "2.0", "id": 1, "method": "ping"}

    def put(key: str, title: str, ok: bool, got: Any, want: str, sent: str, sev: str = "major") -> None:
        lab.add(f"http.{key}", title, ok, tool="HTTP", area="contract", sev=sev, cause=f"http-{key}", expected=want, actual=f"HTTP {got[0]} {got[1][:500]}" if isinstance(got, tuple) else str(got)[:700], call={"code": sent}, table="Workspace")
    put("init", "initialize answers with the usage instructions", "instructions" in init and init.get("serverInfo", {}).get("name") == "edt-mcp-server", init, "serverInfo and instructions", "initialize")
    for key, title, args, want, sent in (("origin", "A foreign Origin is refused", (ping, {**s, "Origin": "http://evil.example"}), 403, "ping with Origin: http://evil.example"), ("host", "A foreign Host is refused", (ping, {**s, "Host": "evil.example"}), 403, "ping with Host: evil.example"),
                                         ("nosession", "A request without a session is refused", (ping, {}), 400, "ping without Mcp-Session-Id"), ("badsession", "An unknown session is refused", (ping, {**s, "Mcp-Session-Id": "x"}), 404, "ping with a foreign session")):
        g = raw(c.url, args[0], args[1])
        put(key, title, g[0] == want, g, f"HTTP {want}", sent, "crit" if key in ("origin", "host") else "major")
    g = raw(c.url, ping, {**s, "MCP-Protocol-Version": "1999-01-01"})
    put("version", "An unknown protocol version is refused", g[0] == 400, g, "HTTP 400, as the MCP specification requires", "ping with MCP-Protocol-Version: 1999-01-01", "minor")
    g = raw(c.url, b'{"jsonrpc":', s)
    put("badjson", "Broken JSON: code -32700", "-32700" in g[1], g, "error -32700", '{"jsonrpc":')
    g = raw(c.url, {"jsonrpc": "2.0", "id": 1, "method": "no/such"}, s)
    put("method", "Unknown method: code -32601", "-32601" in g[1], g, "error -32601", "no/such")
    g = raw(c.url, {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "list_modules", "arguments": "text"}}, s)
    put("arguments", "arguments is not an object: the call is refused", "-32602" in g[1] or '"isError":true' in g[1], g, "a refusal", 'tools/call list_modules with arguments: "text"', "minor")
    r = c.rpc("resources/list").get("result", {}).get("resources", [])
    uris = {x["uri"] for x in r}
    put("resources", "The guide of every tool is among the resources", all(f"guide://{t}" in uris for t in c.tools), sorted(t for t in c.tools if f"guide://{t}" not in uris) or "all present", "guide:// for every tool", "resources/list")
    p = Client(port, path="/mcp/plaintext")
    p.open()
    a = p.call("list_projects", {"format": "json"})
    put("plaintext", "The plaintext mode returns JSON as text", '"projects"' in a.text, a.text, "the full JSON in the answer text", "/mcp/plaintext list_projects format=json")
