"""Independent module parser: the file outline, call graph and references are compared with it."""

from __future__ import annotations

import re

END = re.compile(r"(?i)\b(КонецПроцедуры|КонецФункции|EndProcedure|EndFunction)\b")
DECL = re.compile(r"(?im)^[ \t\ufeff]*(?:Асинх[ \t]+|Async[ \t]+)?(Процедура|Функция|Procedure|Function)[ \t]+(\w+)\s*\(")


def strip(t: str) -> str:
    """Strings and comments are replaced with spaces of the same length."""
    out, i, n, instr = list(t), 0, len(t), False
    while i < n:
        c = t[i]
        if instr:
            if c == '"':
                if t[i + 1:i + 2] == '"':
                    out[i] = out[i + 1] = " "
                    i += 2
                    continue
                instr = False
            elif c == "\n":
                j = i + 1
                while j < n and t[j] in " \t":
                    j += 1
                if t[j:j + 1] != "|":
                    instr = False
            else:
                out[i] = " "
        elif c == '"':
            instr = True
        elif t[i:i + 2] == "//":
            while i < n and t[i] != "\n":
                out[i] = " "
                i += 1
            continue
        i += 1
    return "".join(out)


def methods(text: str) -> list[dict]:
    s, out = strip(text), []
    for d in DECL.finditer(s):
        end = s.index(")", d.end())
        inner = s[d.end():end]
        params = [re.sub(r"(?i)^\s*(Знач|Val)\s+", "", p).split("=")[0].strip() for p in inner.split(",")] if inner.strip() else []
        stop = END.search(s, end)
        out.append({"name": d[2], "last": s.count("\n", 0, stop.start()) if stop else -1, "kind": "function" if d[1].lower() in ("функция", "function") else "procedure", "line": s.count("\n", 0, d.start(2)), "params": params,
                    "export": bool(re.match(r"\s*(Экспорт|Export)\b", s[end + 1:end + 40], re.I))})
    return out


def regions(text: str) -> list[tuple[str, int]]:
    s = strip(text)
    return [(r[1], s.count("\n", 0, r.start(1))) for r in re.finditer(r"(?im)^[ \t]*#(?:Область|Region)[ \t]+(\w+)", s)]
