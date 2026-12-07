"""Extract one document per BSL method declaration from a 1C configuration tree.

Accepts an EDT project (has src/Configuration/Configuration.mdo) or a Designer XML dump
(has Configuration.xml). Writes out/<corpus>/docs.jsonl and out/<corpus>/meta.json.

This is a regex spike for Phase 0A: the plugin itself will use EDT's parser (card section 1).
"""
import argparse
import json
import re
import sys
from collections import Counter, defaultdict
from pathlib import Path

DECL = re.compile(r"^\s*(?:Асинх\s+|Async\s+)?(Процедура|Функция|Procedure|Function)\s+([^\s(]+)\s*\(", re.I)
END = re.compile(r"^\s*(КонецПроцедуры|КонецФункции|EndProcedure|EndFunction)\b", re.I)
EXPORT = re.compile(r"\)\s*(Экспорт|Export)\b", re.I)
REGION = re.compile(r"^\s*#\s*(Область|Region)\s+(\S+)", re.I)
END_REGION = re.compile(r"^\s*#\s*(КонецОбласти|EndRegion)\b", re.I)
ANNOTATION = re.compile(r"^\s*&")
COMMENT = re.compile(r"^\s*//(.*)$")
SECTION = re.compile(
    r"^\s*(Параметры|Parameters|Возвращаемое\s+значение|Returns|Return\s+value|Пример|Примеры|Example|Examples"
    r"|Варианты\s+вызова|Call\s+options)\s*:?\s*$",
    re.I,
)
DEPRECATED = re.compile(r"^\s*(Устарела|Устарел|Deprecated|Obsolete)\b", re.I)
SEPARATOR = re.compile(r"^[\s/\-=*]*$")

PUBLIC_REGIONS = {"программныйинтерфейс", "public"}
INTERNAL_REGIONS = {"служебныйпрограммныйинтерфейс", "internal"}

# Folder name -> Russian manager prefix as it is written in code (the English one is the folder name).
MANAGER_RU = {
    "Catalogs": "Справочники", "Documents": "Документы", "DocumentJournals": "ЖурналыДокументов",
    "Enums": "Перечисления", "Reports": "Отчеты", "DataProcessors": "Обработки",
    "ChartsOfCharacteristicTypes": "ПланыВидовХарактеристик", "ChartsOfAccounts": "ПланыСчетов",
    "ChartsOfCalculationTypes": "ПланыВидовРасчета", "InformationRegisters": "РегистрыСведений",
    "AccumulationRegisters": "РегистрыНакопления", "AccountingRegisters": "РегистрыБухгалтерии",
    "CalculationRegisters": "РегистрыРасчета", "BusinessProcesses": "БизнесПроцессы", "Tasks": "Задачи",
    "ExchangePlans": "ПланыОбмена", "Constants": "Константы", "FilterCriteria": "КритерииОтбора",
    "SettingsStorages": "ХранилищаНастроек",
}
OBJECT_FILES = {"ObjectModule.bsl", "RecordSetModule.bsl", "ValueManagerModule.bsl"}


def detect(root):
    root = Path(root)
    if (root / "src" / "Configuration" / "Configuration.mdo").exists():
        mdo = (root / "src" / "Configuration" / "Configuration.mdo").read_text(encoding="utf-8-sig")
        m = re.search(r"<scriptVariant>(\w+)</scriptVariant>", mdo)
        # A missing <scriptVariant> is the first enum literal, English.
        return "edt", root / "src", (m.group(1) if m else "English")
    if (root / "Configuration.xml").exists():
        xml = (root / "Configuration.xml").read_text(encoding="utf-8-sig")
        m = re.search(r"<ScriptVariant>(\w+)</ScriptVariant>", xml)
        return "xml", root, (m.group(1) if m else "English")
    sys.exit(f"Not a configuration root (no src/Configuration/Configuration.mdo or Configuration.xml): {root}")


def normalize_path(rel, fmt):
    """Map a Designer XML module path to the EDT layout."""
    parts = rel.split("/")
    if fmt == "xml":
        if parts[0] == "Ext":
            parts = ["Configuration"] + parts[1:]
        parts = [p for i, p in enumerate(parts) if not (p == "Ext" or (p == "Form" and i > 0 and parts[i - 1] == "Ext"))]
    return "/".join(parts)


def module_kind(path):
    parts = path.split("/")
    if parts[0] == "CommonModules":
        return "common"
    if parts[0] == "CommonForms" or "Forms" in parts:
        return "form"
    if parts[-1] == "ManagerModule.bsl":
        return "manager"
    if parts[-1] in OBJECT_FILES:
        return "object"
    return "other"


def call_prefix(path, kind, script):
    parts = path.split("/")
    if kind == "common":
        return parts[1]
    if kind == "manager":
        prefix = MANAGER_RU.get(parts[0], parts[0]) if script == "Russian" else parts[0]
        return f"{prefix}.{parts[1]}"
    return ".".join(p for p in parts[:-1]) + "." + parts[-1][:-4]


def parse_comment(lines):
    """Split doc-comment lines into description / parameters / returns."""
    sections = defaultdict(list)
    current = "description"
    for raw in lines:
        if SEPARATOR.match(raw):
            continue
        text = raw[1:] if raw.startswith(" ") else raw
        m = SECTION.match(text)
        if m:
            head = m.group(1).lower()
            if head.startswith(("параметр", "parameter")):
                current = "parameters"
            elif head.startswith(("возвращ", "return")):
                current = "returns"
            else:
                current = "other"
            continue
        sections[current].append(text.rstrip())
    return {k: "\n".join(v).strip() for k, v in sections.items()}


def extract_module(text, path, kind, script, bodies=False):
    lines = text.split("\n")
    regions = []
    docs = []
    ordinals = Counter()
    i = 0
    while i < len(lines):
        line = lines[i]
        if (m := REGION.match(line)):
            regions.append(m.group(2))
            i += 1
            continue
        if END_REGION.match(line):
            if regions:
                regions.pop()
            i += 1
            continue
        m = DECL.match(line)
        if not m:
            i += 1
            continue
        name = m.group(2)
        # Signature: up to the line that closes the parameter list.
        sig_lines, j, depth = [], i, 0
        while j < len(lines) and j < i + 60:
            sig_lines.append(lines[j].strip())
            depth += lines[j].count("(") - lines[j].count(")")
            if depth <= 0:
                break
            j += 1
        signature = re.sub(r"\s+", " ", " ".join(sig_lines)).strip()
        exported = bool(EXPORT.search(signature))
        # Doc comment: contiguous // lines above, annotations skipped.
        k = i - 1
        while k >= 0 and ANNOTATION.match(lines[k]):
            k -= 1
        comment = []
        while k >= 0 and (cm := COMMENT.match(lines[k])):
            comment.insert(0, cm.group(1))
            k -= 1
        end = j
        while end < len(lines) and not END.match(lines[end]):
            end += 1
        sections = parse_comment(comment)
        description = sections.get("description", "")
        region_low = [r.lower() for r in regions]
        ordinal = ordinals[name.lower()]
        ordinals[name.lower()] += 1
        docs.append({
            "key": f"{path}::{name}#{ordinal}",
            "module_path": path,
            "module_kind": kind,
            "name": name,
            "call_path": f"{call_prefix(path, kind, script)}.{name}",
            "signature": signature,
            "exported": exported,
            "visibility": ("publicApi" if PUBLIC_REGIONS & set(region_low)
                           else "internalApi" if INTERNAL_REGIONS & set(region_low)
                           else "exported" if exported else "private"),
            "regions": regions[:],
            "description": description,
            "parameters": sections.get("parameters", ""),
            "returns": sections.get("returns", ""),
            "has_comment": bool(description or sections.get("parameters") or sections.get("returns")),
            "deprecated": bool(DEPRECATED.match(description)) or any(r in ("устаревшиепроцедурыифункции", "deprecated") for r in region_low),
            "start_line": i + 1,
            "end_line": end + 1,
            **({"_body": "\n".join(lines[j:end])} if bodies and exported else {}),
        })
        i = end + 1
    return docs


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("root", help="configuration root (EDT project or Designer XML dump)")
    ap.add_argument("corpus", help="corpus id, e.g. jet, erp, irp")
    ap.add_argument("--out", default=str(Path(__file__).resolve().parent.parent / "out"))
    ap.add_argument("--bodies", action="store_true", help="also write bodies.jsonl (exported methods' bodies, keyword-only)")
    args = ap.parse_args()

    fmt, base, script = detect(args.root)
    out_dir = Path(args.out) / args.corpus
    out_dir.mkdir(parents=True, exist_ok=True)
    stats = Counter()
    bf = open(out_dir / "bodies.jsonl", "w", encoding="utf-8") if args.bodies else None
    with open(out_dir / "docs.jsonl", "w", encoding="utf-8") as f:
        for p in sorted(base.rglob("*.bsl")):
            path = normalize_path(p.relative_to(base).as_posix(), fmt)
            kind = module_kind(path)
            text = p.read_text(encoding="utf-8-sig", errors="replace").replace("\r\n", "\n")
            stats["modules"] += 1
            for d in extract_module(text, path, kind, script, args.bodies):
                body = d.pop("_body", None)
                if bf and body is not None:
                    bf.write(json.dumps({"key": d["key"], "body": body}, ensure_ascii=False) + "\n")
                d["corpus"] = args.corpus
                d["script"] = "ru" if script == "Russian" else "en"
                f.write(json.dumps(d, ensure_ascii=False) + "\n")
                stats["methods"] += 1
                stats[f"{kind}:{'exported' if d['exported'] else 'private'}"] += 1
                if d["exported"] and d["has_comment"]:
                    stats["exported_commented"] += 1
    if bf:
        bf.close()
    meta = {"corpus": args.corpus, "root": str(Path(args.root).resolve()), "format": fmt,
            "script": script, "stats": dict(stats)}
    (out_dir / "meta.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(meta, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
