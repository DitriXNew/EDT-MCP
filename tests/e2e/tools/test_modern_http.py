"""Black-box coverage for sessionless Streamable HTTP on the plugin endpoint."""

import hashlib
import json
import re
import urllib.request
import uuid

from harness import (
    MODERN_VERSION, SLOW_TOOL, assert_no_diff, assert_ok, call, e2e_test, modern_request, modern_rpc,
    running_calls, wait_until,
)


def _frontmatter(text):
    """The frontmatter subset the bundled skills use: `key: value` lines and one level of `  key: value` maps."""
    fields, nested = {}, None
    for line in text[4:text.index("\n---\n")].split("\n"):
        if line.startswith("  ") and nested is not None:
            key, value = line[2:].split(": ", 1)
            nested[key] = value
        elif line.endswith(":"):
            nested = fields[line[:-1]] = {}
        else:
            key, value = line.split(": ", 1)
            fields[key], nested = value, None
    return fields


@e2e_test(tool="_modern_http", kind="read")
def test_discover_and_load_skills_without_opt_in():
    discovery = modern_rpc("server/discover")
    assert MODERN_VERSION in discovery["supportedVersions"]
    assert discovery["capabilities"]["extensions"]["io.modelcontextprotocol/skills"] == {}
    assert discovery["capabilities"]["resources"] == {"listChanged": False}
    assert "skill://" in discovery["instructions"]
    skills = modern_rpc("skills/list")["skills"]
    resources = {r["uri"] for r in modern_rpc("resources/list")["resources"]}
    assert len(skills) == 6
    assert {s["frontmatter"]["name"] for s in skills} == {
        "edt-bsl-code", "edt-long-operations", "edt-run-and-debug", "edt-metadata-changes", "edt-work-through-tools",
        "edt-module-address"}
    for skill in skills:
        uri = skill["uri"]
        assert uri == "skill://%s/SKILL.md" % skill["frontmatter"]["name"]
        assert uri in resources
        assert modern_rpc("skills/get", {"uri": uri})["skill"] == skill
        file, = modern_rpc("resources/read", {"uri": uri})["contents"]
        assert file["uri"] == uri
        data = file["text"].encode()
        assert data.startswith(b"---\nname: ")
        assert skill["frontmatter"] == _frontmatter(file["text"])
        assert skill["frontmatter"]["metadata"]["edt-mcp-tools"].split()
        assert skill["resources"] == [{"uri": uri, "size": len(data),
                                       "digest": "sha256:" + hashlib.sha256(data).hexdigest()}]
    assert_no_diff()


@e2e_test(tool="_modern_http", kind="read")
def test_missing_resource_identifies_requested_uri():
    for uri in ("skill://missing/SKILL.md", "guide://missing", "fixture://missing"):
        req = modern_request("resources/read", {"uri": uri})
        with urllib.request.urlopen(req, timeout=30) as response:
            assert response.status == 200
            answer = json.load(response)
        assert answer["id"] == json.loads(req.data)["id"]
        assert answer["error"]["code"] == -32602
        assert answer["error"]["data"] == {"uri": uri}
    assert_no_diff()


@e2e_test(tool="_modern_http", kind="read")
def test_initialize_cannot_open_a_stateless_session():
    mismatch = modern_rpc("initialize", headers={"Mcp-Method": "tools/list"}, status=400)
    assert mismatch["code"] == -32020 and "Mcp-Method" in mismatch["message"]
    assert modern_rpc("initialize", status=404)["code"] == -32601
    assert_no_diff()


@e2e_test(tool="_modern_http", kind="read")
def test_stateless_tool_and_refusals():
    params = {"name": "get_edt_version", "arguments": {}}
    response = modern_rpc("tools/call", params)
    assert not response.get("isError")
    assert re.search(r"\d+\.\d+", response["content"][0]["text"])
    for header in ("Mcp-Name", "Mcp-Method"):
        error = modern_rpc("tools/call", params, headers={header: "wrong"}, status=400)
        assert error["code"] == -32020 and header in error["message"]
    version = modern_rpc("server/discover", version="2099-01-01", status=400)
    assert version["code"] == -32022 and version["data"]["requested"] == "2099-01-01"
    assert MODERN_VERSION in version["data"]["supported"]
    assert modern_rpc("ping", status=404)["code"] == -32601
    assert_no_diff()


@e2e_test(tool="_modern_http", kind="read")
def test_closing_post_cancels_the_wait():
    marker = "modern-" + uuid.uuid4().hex
    params = {"name": SLOW_TOOL, "arguments": {"applicationId": marker, "timeout": 20, "projectName": marker}}
    req = modern_request("tools/call", params, request_id=marker)

    def running():
        return bool(running_calls(SLOW_TOOL, marker))

    def interrupted():
        history = call("get_mcp_history", {"tool": SLOW_TOOL, "limit": 1000, "includeBodies": True})
        assert_ok(history, "read cancelled POST")
        rows = [r for r in history.structured["records"] if marker in (r.get("requestJson") or "")]
        return len(rows) == 1 and rows[0].get("interrupted") is True

    try:
        with urllib.request.urlopen(req, timeout=10) as stream:
            assert stream.status == 200 and stream.headers.get_content_type() == "text/event-stream"
            assert stream.readline().startswith(b":")
            wait_until("modern tool to start", running, 5)
        wait_until("interrupted history before timeout", interrupted, 8)
        assert running(), "the wait must end before the EDT operation finishes"
    finally:
        wait_until("the background operation to finish", lambda: not running(), 35)
    assert_no_diff()
