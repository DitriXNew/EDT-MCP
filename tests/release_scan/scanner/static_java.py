"""Where each tool, its parameters and its guide live in the plugin sources."""

from __future__ import annotations

import re
from pathlib import Path
from typing import Any

from .units import READS

SRC = "mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server"
GUIDES = "mcp/bundles/com.ditrix.edt.mcp.server/guides"
COMMON = {"McpKeys", "ToolResult", "JsonUtils", "JsonSchemaBuilder", "IMcpTool", "ProjectContext", "Activator", "MarkdownUtils", "Pagination", "BslText", "ToolAnnotations", "McpConstants", "FrontMatter", "ReadToolExecution"}


def run(root: Path, tools: dict[str, dict]) -> dict[str, Any]:
    files = {p.stem: p for p in (root / SRC).rglob("*.java")}
    text = {p: p.read_text(encoding="utf-8", errors="replace") for p in files.values()}
    keys = {m[1]: m[2] for t in text.values() for m in re.finditer(r'String (\w+) = "([\w./ -]+)"', t)}
    rel = lambda p: str(p.relative_to(root)).replace("\\", "/")  # noqa: E731
    tests = root / "tests/e2e/tools"
    out: dict[str, Any] = {}
    for p, t in text.items():
        m = re.search(r'NAME = "(\w+)"', t)
        if not m or m[1] not in tools or not re.search(r"class \w+Tool\b", t):
            continue
        name = m[1]
        line = lambda rx, t=t: (t[: g.start()].count("\n") + 1) if (g := re.search(rx, t)) else 0  # noqa: E731
        used = [files[c] for c in dict.fromkeys(re.findall(r"^import com\.ditrix\.edt\.mcp\.server\.[\w.]*?(\w+);", t, re.M)) if c in files and c not in COMMON]
        chain = [{"name": p.stem, "file": rel(p), "line": line(rf"class {p.stem}\b"), "end": t.count("\n") + 1, "depth": 0}]
        own = [q for q in used if "/tools/" in q.as_posix()] + [q for q in used if "/tools/" not in q.as_posix()]
        for q in own[:14]:
            g = re.search(rf"(?:class|interface|record|enum) {q.stem}\b", text[q])
            chain.append({"name": q.stem, "file": rel(q), "line": text[q][: g.start()].count("\n") + 1 if g else 1, "end": text[q].count("\n") + 1, "depth": 1})
        params = {}
        for x in tools[name]["params"]:
            consts = [k for k, v in keys.items() if v == x]
            at = 0
            for rx in [rf'"{x}"', *[rf"\b{c}\b" for c in consts]]:
                at = line(rx)
                if at:
                    break
            params[x] = {"at": f"{rel(p)}:{at}" if at else None, "read": bool(at)}
        guide = root / GUIDES / f"{name}.md"
        test = tests / f"test_{name}.py"
        out[name] = {"origin": p.stem, "handler": {"file": rel(p), "line": line(r"public String execute\(") or chain[0]["line"]}, "chain": chain, "params": params, "tables": {s: {} for s in READS.get(name, [])},
                     "tests": len(re.findall(r"^def test_", test.read_text(encoding="utf-8", errors="replace"), re.M)) if test.is_file() else 0, "docs": [rel(guide)] if guide.is_file() else []}
    return {"tools": out}
