"""The effect of every parameter: a call with it must give an answer known in advance.

A row: P(tool, parameter, other arguments, value, test, "what is expected").
The test gets the answer a and the answer without the parameter b (b = None for required ones).
projectName is filled in automatically. A parameter missing here is marked "no check" in the report.
"""

from __future__ import annotations

import base64
import re
import struct
import xml.etree.ElementTree as ET
import zlib
from collections import Counter
from typing import Any, Callable, NamedTuple

from . import model as m
from .client import Answer

DEMO, EXT = "Demo", "DemoExt"
PRICES, CALLS, ORDERS, COMMON, TRICKY = ("CommonModule." + x for x in ("Цены", "Запуск", "РаботаСЗаказами", "ОбщегоНазначения", "Сложный"))
ORDER, FORM, LIST, SCHEMA = "Document.ЗаказПокупателя", "Document.ЗаказПокупателя.Form.ФормаДокумента", "Document.ЗаказПокупателя.Form.ФормаСписка", "Report.АнализПродаж.Template.ОсновнаяСхема"
BAD_QUERY = "ВЫБРАТЬ К.НетТакого ИЗ Справочник.Контрагенты КАК К"
LOG, TJ = "scan/ev/1Cv8Log", "scan/tj"

# The base call: it must return a meaningful answer.
BASE: dict[str, dict[str, Any]] = {
    "find_references": {"objectFqn": "Catalog.Контрагенты"}, "get_configuration_properties": {}, "get_content_assist": {"fqn": CALLS, "line": 2, "column": 7}, "get_metadata_details": {"objectFqns": [ORDER]}, "get_metadata_objects": {},
    "get_method_call_hierarchy": {"fqn": PRICES, "methodName": "Пересчитать"}, "get_module_structure": {"fqn": TRICKY}, "get_outgoing_structures": {"fqn": ORDERS}, "get_platform_documentation": {"typeName": "Array"}, "get_problem_summary": {}, "get_project_errors": {},
    "get_subsystem_content": {"subsystemFqn": "Subsystem.Продажи"}, "get_symbol_info": {"fqn": CALLS, "line": 2, "column": 8}, "get_tool_guide": {"toolName": "list_modules"}, "go_to_definition": {"symbol": "Цены.Пересчитать"}, "list_common_pictures": {}, "list_modules": {}, "list_projects": {},
    "list_subsystems": {}, "read_method_source": {"fqn": CALLS, "methodName": "Прямо"}, "read_module_source": {"fqn": CALLS}, "search_in_code": {"query": "Пересчитать"}, "search_in_dcs": {"query": "Номенклатура"}, "validate_query": {"queryText": "ВЫБРАТЬ К.ИНН ИЗ Справочник.Контрагенты КАК К"},
    "validate_form_model": {"fqn": FORM}, "validate_xdto_package": {"fqn": "XDTOPackage.ФорматОбмена"}, "get_markers": {}, "get_tags": {}, "get_objects_by_tags": {"tags": ["Важное"]}, "get_mcp_history": {}, "get_check_description": {"checkId": "common-module-type"}, "list_configurations": {},
    "list_breakpoints": {}, "get_applications": {}, "list_toolsets": {}, "get_bm_activity": {}, "get_server_status": {}, "get_edt_version": {}, "get_profiling_results": {}, "template_content": {"method": "read", "fqn": "CommonTemplate.МакетПечати"}, "sort_metadata": {"fqn": "Configuration.Catalogs", "mode": "list"},
    "project_checks": {"action": "list"}, "dcs": {"action": "get", "type": "schema", "fqn": SCHEMA}, "debug_status": {}, "get_form_layout_snapshot": {"fqn": FORM}, "get_template_screenshot": {"fqn": "CommonTemplate.МакетПечати"}, "export_common_picture": {"fqn": "CommonPicture.Логотип"},
    "get_event_log": {"logDir": LOG}, "get_tech_log": {"path": TJ}, "edt_dialog": {"action": "list"}, "semantic_index": {"action": "status"}, "business_process_route_map": {"action": "get", "fqn": "BusinessProcess.Согласование"}, "manage_tech_log": {"mode": "preview", "location": "scan/tl", "profile": "db"},
}


class P(NamedTuple):
    tool: str
    param: str
    rest: dict[str, Any]
    value: Any
    test: Callable
    want: str
    sev: str = "major"
    whole: dict[str, Any] | None = None  # arguments of the complete answer a page is a part of; given to the test as c


def rows(text: str, head: str = "") -> list[dict[str, str]]:
    """Rows of Markdown tables; head is the column that selects the table."""
    out: list[dict[str, str]] = []
    names: list[str] | None = None
    for line in text.splitlines():
        if not line.lstrip().startswith("|"):
            names = None
            continue
        cells = [c.strip().replace("\\|", "|").strip("`") for c in re.split(r"(?<!\\)\|", line.strip())[1:-1]]
        if names is None:
            names = cells
        elif not all(re.fullmatch(r":?-+:?", c or "-") for c in cells) and (not head or head in names):
            out.append(dict(zip(names, cells)))
    return out


def col(a: Answer, name: str) -> list[str]:
    return [r[name] for r in rows(a.t, name)]


def n(a: Answer) -> int:
    """The count an answer reports: its first number outside headings, tables, quotes and code, whatever the words around it."""
    block = False
    for line in a.text.splitlines():
        if line.startswith("```"):
            block = not block
        elif not block and not line.lstrip().startswith(("#", "|", ">")):
            hit = re.search(r"(?<!\w)\d+(?!\w)", line)
            if hit:
                return int(hit[0])
    raise ValueError("the answer reports no number")


def prose(a: Answer) -> list[str]:
    return [x for x in re.sub(r"```.*?```", "", a.text, flags=re.S).splitlines() if not x.lstrip().startswith("|")]


def says(a: Answer, k: int, b: Answer) -> bool:
    """The number k is on a line of a, outside tables and code, that the whole answer b does not have:
    a page states its total where it differs from the whole answer, not in statistics both share."""
    whole = set(prose(b))
    return any(re.search(rf"(?<!\w){k}(?!\w)", x) for x in prose(a) if x not in whole)


def bag(rs: list[dict[str, str]]) -> Counter:
    """Table rows as a multiset, without the running number: a repeated or replaced row is seen, an order nobody promised is not."""
    return Counter(tuple(sorted((k, v) for k, v in r.items() if k != "#")) for r in rs)


def within(a: list[dict[str, str]], b: list[dict[str, str]]) -> bool:
    return not bag(a) - bag(b)


def part(a: list[Any], b: list[Any]) -> bool:
    """Structured items of a page are items of the whole answer, repeats counted."""
    import json
    return not Counter(json.dumps(x, ensure_ascii=False, sort_keys=True) for x in a) - Counter(json.dumps(x, ensure_ascii=False, sort_keys=True) for x in b)


def frames(o: Any) -> list[Any]:
    """Every topFrames value of a BM activity answer, wherever a thread is, whatever its type."""
    if isinstance(o, dict):
        return ([o["topFrames"]] if "topFrames" in o else []) + [f for v in o.values() for f in frames(v)]
    return [f for v in o for f in frames(v)] if isinstance(o, list) else []


def png_ok(data: bytes) -> bool:
    """A whole PNG: the signature, chunks whose CRCs match, IHDR first, IEND last, image data that inflates."""
    if data[:8] != m.PNG[:8]:
        return False
    at, tags, idat = 8, [], b""
    while at + 12 <= len(data):
        size, tag = struct.unpack(">I4s", data[at:at + 8])
        body = data[at + 8:at + 8 + size]
        if len(body) != size or struct.unpack(">I", data[at + 8 + size:at + 12 + size] or b"\0\0\0\0")[0] != zlib.crc32(tag + body):
            return False
        tags.append(tag)
        idat += body if tag == b"IDAT" else b""
        at += 12 + size
    try:
        return at == len(data) and tags[:1] == [b"IHDR"] and tags[-1:] == [b"IEND"] and bool(zlib.decompress(idat))
    except zlib.error:
        return False


TL = "{http://v8.1c.ru/v8/tech-log}"


def capture(a: Answer) -> ET.Element | None:
    """The config element of the logcfg.xml a tech log preview shows, or None."""
    x = re.search(r"```xml\n(.*?)```", a.text, re.S)
    try:
        return ET.fromstring(x.group(1).strip().encode("utf-8")) if x else None
    except ET.ParseError:
        return None


def log(a: Answer) -> ET.Element:
    """The capture log element of a preview; an empty element when there is none."""
    c = capture(a)
    return (c.find(TL + "log") if c is not None else None) or ET.Element("none")


def events(a: Answer) -> list[ET.Element]:
    return log(a).findall(TL + "event")


def names(a: Answer) -> set[str]:
    """Event names the capture log selects."""
    return {q.get("value") for e in events(a) for q in e.findall(TL + "eq") if q.get("property") == "name"}


def has(a: Answer, tag: str) -> bool:
    c = capture(a)
    return c is not None and c.find(TL + tag) is not None


def slug(title: str) -> str:
    """The anchor the server gives a guide heading, before a suffix makes it unique."""
    return re.sub(r"\s", "-", re.sub(r"[^\w\-\s]", "", title.lower()))


def toc(a: Answer, b: Answer) -> bool:
    """The guide summary's contents: every ## heading and topic of the default answer, once, with its anchor."""
    got = [(r["Section"], r["Anchor"]) for r in rows(a.t, "Anchor")]
    topics = {r["Topic"]: "#" + r["Fetch with"].split("section=#", 1)[-1] for r in rows(b.t, "Topic")}
    core = set(re.findall(r"^## (.+?) *$", "\n".join(prose(b)), re.M))
    named = [t for t, _ in got]
    return (len(got) >= 3 and len(set(named)) == len(named) == len({x for _, x in got}) and set(named) == core | set(topics)
            and all(x == topics[t] if t in topics else re.fullmatch(re.escape("#" + slug(t)) + r"(-\d+)?", x) for t, x in got))


def png(a: Answer) -> bytes:
    """The picture itself: an image part, or the base64 of the selected variant (the server may encode it anew)."""
    try:
        return base64.b64decode(a.image or (a.d.get("selected") or {}).get("pngBase64") or "", validate=True)
    except (ValueError, TypeError):
        return b""


def numbered(a: Answer) -> list[str]:
    """Line numbers shown in the code blocks of a search answer (a match and its context lines)."""
    return [x.split(":", 1)[0] for x in code(a) if re.match(r"\d+: ", x)]


def groups(a: Answer) -> tuple[list[dict[str, str]], list[dict[str, str]]]:
    """Named groups of a grouped summary and its folded remainder, whose code cell reads like *(N other groups)*."""
    rs = rows(a.t, "Check code")
    return [r for r in rs if not r["Check code"].startswith("*")], [r for r in rs if r["Check code"].startswith("*")]


def stats(a: Answer) -> bool:
    """A history summary by tool over the whole matched history: rows with a tool and calls, adding up to the summary's total and to matched."""
    st = a.d.get("stats") if isinstance(a.d.get("stats"), dict) else {}
    rs = st.get("rows") or []
    return (bool(rs) and all(r.get("tool") and (r.get("calls") or 0) > 0 for r in rs)
            and (st.get("summary") or {}).get("totalCalls") == sum(r["calls"] for r in rs) == a.d.get("matched"))


def controlled(a: Answer) -> bool:
    """Controlled-property rows with every cell but Base filled, a known status, and the summary's counters matching them."""
    rs = rows(a.t, "Controlled")
    head = re.search(r"\*\*Mismatches:\*\* (\d+) · \*\*Unavailable:\*\* (\d+) · \*\*Adopted objects scanned:\*\* (\d+)", a.text)
    return (bool(rs and head) and {r["Object"] for r in rs} == {"Configuration"}
            and all(r["Property"] and r["Controlled"] and r["Status"] in ("MATCH", "MISMATCH", "UNCHECKED", "UNAVAILABLE") for r in rs)
            and [int(head.group(1)), int(head.group(2))] == [sum(r["Status"] == "MISMATCH" for r in rs), sum(r["Status"] == "UNAVAILABLE" for r in rs)]
            and int(head.group(3)) >= 1)


def sev(a: Answer, name: str) -> int:
    return next(int(r["Count"]) for r in rows(a.t, "Severity") if r["Severity"] == name)


def code(a: Answer) -> list[str]:
    """Lines of the code blocks."""
    return [x for blk in re.findall(r"```[^\n]*\n(.*?)```", a.t, re.S) for x in blk.splitlines() if x]


def refs(a: Answer) -> list[str]:
    """References: the list before the first subheading, then lists of code modules, whose rows have no ' - '.
    Other lists, such as event subscriptions that cover the object by a type set, are not references."""
    parts = a.text.split("\n### ")
    out = [x[2:] for x in parts[0].splitlines() if x.startswith("- ")]
    for p in parts[1:]:
        items = [x[2:] for x in p.splitlines() if x.startswith("- ")]
        if items and all(" - " not in i for i in items):
            out += items
    return out


def severities(a: Answer) -> int:
    """The sum of the per-severity counts; the bold total row is not counted."""
    return sum(int(r["Count"]) for r in rows(a.t, "Severity") if r.get("Count", "").isdigit())


def ev(a: Answer) -> list[str]:
    return [e.get("comment", "") for e in a.d["events"]]


def less(a: Answer, b: Answer) -> bool:
    return len(a.full()) < len(b.full())


def refuses(*words: str) -> Callable:
    return lambda a, b=None: a.error and all(w.lower() in a.text.lower() for w in words)


def doc(a: Answer) -> list[str]:
    return re.findall(r"^### (\S.*?) / ", a.text, re.M)


# A refusal is an allowed answer only here: everywhere else an answer with an error passes no check of a parameter.
MAY_REFUSE = {("get_form_layout_snapshot", "refresh")}


def passes(e: P, a: Answer, b: Answer | None, c: Answer | None = None) -> bool:
    """The rules every row shares, then the row: no error (but where a refusal is allowed) and not empty:
    a success with no text, data or image passes nothing, so a check of a shorter answer is not passed by none."""
    if a.error and (e.tool, e.param) not in MAY_REFUSE:
        return False
    if not a.error and not (a.text.strip() or a.data or a.image):
        return False
    return bool(e.test(a, b, c) if e.whole is not None else e.test(a, b))


def lineof(text: str, piece: str) -> int:
    return text[: text.index(piece)].count("\n") + 1


CALL_LINES = [2, 6, 7, lineof(m.M_CALLS, "цены.ПЕРЕ")]
EFFECTS = [
    # projects
    P("list_projects", "format", {}, "json", lambda a, b: {p["name"] for p in a.d["projects"]} >= {DEMO, EXT} and a.d["projects"][0]["state"], "projects as structured data with their state"),
    # objects
    P("get_metadata_objects", "metadataType", {}, "Справочники", lambda a, b: set(col(a, "Type")) == {"Catalog"} and len(col(a, "Name")) == 5, "five catalogs"),
    P("get_metadata_objects", "nameFilter", {}, "НОМЕН", lambda a, b: sorted(col(a, "Name")) == ["Номенклатура", "НоменклатураПрисоединенныеФайлы", "ЦеныНоменклатуры"], "three names with 'номен' in any letter case"),
    P("get_metadata_objects", "textFilter", {}, "присоединенные", lambda a, b: col(a, "Name") == ["НоменклатураПрисоединенныеФайлы"], "the object is also found by a synonym with the letter ё"),
    P("get_metadata_objects", "limit", {}, 3, lambda a, b: len(rows(a.t, "Name")) == 3 and within(rows(a.t, "Name"), rows(b.t, "Name")) and n(a) == n(b) == len(rows(b.t, "Name")) and "offset=3" in a.text, "three of the rows, the total number and the next page"),
    P("get_metadata_objects", "offset", {"limit": 3}, 3, lambda a, b, c: rows(a.t, "Name") == rows(c.t, "Name")[3:6] != [], "the fourth to sixth rows of the whole list", whole={}),
    P("get_metadata_objects", "language", {}, "ru", lambda a, b: "Заказ клиента" in a.text, "Russian synonyms"),
    P("get_metadata_details", "objectFqns", {}, ["Справочник.Договоры", "Catalog.Missing"], lambda a, b: "Сумма договора" in a.text and "Catalog.Missing" in a.text and "ERROR" in a.text, "the catalog card and an error row about the second name"),
    P("get_metadata_details", "full", {"objectFqns": [ORDER]}, True, lambda a, b: "AccumulationRegister.ТоварыНаСкладах" in a.text and not less(a, b), "register records and other properties"),
    P("get_metadata_details", "assignable", {"objectFqns": ["Catalog.Договоры.Attribute.Сумма"]}, True, lambda a, b: "indexing" in a.text and "DontIndex" in a.text, "properties that can be changed and their allowed values"),
    P("get_metadata_details", "language", {"objectFqns": ["Role.Менеджер"]}, "en", lambda a, b: "| Read |" in a.text and "| Чтение |" in b.text, "names of the rights in English"),
    P("get_metadata_details", "limit", {"objectFqns": ['XDTOPackage.ФорматОбмена.ObjectType."Заказ"']}, 1, lambda a, b: "Номер" in a.text and "Сумма" not in a.text and "Сумма" in b.text, "one property of the XDTO type"),
    P("get_metadata_details", "offset", {"objectFqns": ['XDTOPackage.ФорматОбмена.ObjectType."Заказ"']}, 1, lambda a, b: "Сумма" in a.text and "Номер" not in a.text.split("Properties", 1)[-1], "starting from the second property"),
    P("get_metadata_details", "roleObjectOffset", {"objectFqns": ["Role.Менеджер"]}, 1, lambda a, b: not [r for r in rows(a.t, "Right") if "Value" in r] and [r for r in rows(b.t, "Right") if "Value" in r] and rows(a.t, "Condition") == rows(b.t, "Condition") != [], "the rights of objects after the first one, the rest of the card kept"),
    P("get_metadata_details", "controlledMismatches", {"projectName": EXT, "objectFqns": ["Configuration"]}, True, lambda a, b: controlled(a) and not rows(b.t, "Controlled"), "rows about controlled properties of the extension, counted in its summary"),
    P("list_subsystems", "recursive", {}, False, lambda a, b: n(a) == 3 and n(b) == 6, "only the three top subsystems"),
    P("list_subsystems", "nameFilter", {}, "РОЗНИЦА", lambda a, b: col(a, "FQN") == ["Subsystem.Продажи.Subsystem.Розница"], "one nested subsystem"),
    P("list_subsystems", "limit", {}, 2, lambda a, b: len(rows(a.t, "FQN")) == 2 and within(rows(a.t, "FQN"), rows(b.t, "FQN")) and n(a) == n(b) == len(rows(b.t, "FQN")), "two of the rows and the total number"),
    P("list_subsystems", "language", {}, "ru", lambda a, b: "Продажи и клиенты" in a.text, "Russian synonyms"),
    P("get_subsystem_content", "subsystemFqn", {}, "Подсистема.Продажи.Подсистема.Розница", lambda a, b: "Склады" in a.text and "ЗаказПокупателя" not in a.text, "the content of the nested subsystem"),
    P("get_subsystem_content", "recursive", {"subsystemFqn": "Subsystem.Продажи"}, True, lambda a, b: "Document.Оплата" in a.text and "Document.Оплата" not in b.text, "the content of nested subsystems is added"),
    P("get_subsystem_content", "language", {"subsystemFqn": "Subsystem.Продажи"}, "ru", lambda a, b: "Заказ клиента" in a.text, "Russian synonyms"),
    P("list_common_pictures", "limit", {}, 1, lambda a, b: "Логотип" in a.text, "one picture"),
    P("list_common_pictures", "language", {}, "ru", lambda a, b: "Логотип" in a.text, "Russian synonyms"),
    P("export_common_picture", "fqn", {}, "ОбщаяКартинка.Логотип", lambda a, b: a.d["variants"][0]["sizeBytes"] == len(m.PNG), "the picture variant and its size"),
    P("export_common_picture", "variant", {"fqn": "CommonPicture.Логотип"}, "best", lambda a, b: png_ok(png(a)) and not png(b), "the picture itself"),
    P("get_objects_by_tags", "tags", {}, ["Важное"], lambda a, b: "Catalog.Контрагенты" in a.text and "Document.ЗаказПокупателя" in a.text and "Document.Оплата" not in a.text, "objects with the tag 'Важное'"),
    P("get_objects_by_tags", "limit", {"tags": ["Важное"]}, 1, lambda a, b: ("Catalog.Контрагенты" in a.text) != ("Document.ЗаказПокупателя" in a.text), "one object"),
    P("validate_xdto_package", "fqn", {}, "ПакетXDTO.ФорматОбмена", lambda a, b: "valid" in a.text, "the package is valid"),
    P("validate_xdto_package", "limit", {"fqn": "XDTOPackage.ФорматОбмена"}, 1, lambda a, b: "valid" in a.text, "the package is valid"),
    # modules
    P("list_modules", "metadataType", {}, "commonModules", lambda a, b: n(a) == 6 and n(b) == 43, "six common modules out of 43"),
    P("list_modules", "fqn", {}, "Документ.ЗаказПокупателя", lambda a, b: n(a) == 4, "four modules of the document"),
    P("list_modules", "nameFilter", {}, ".form.", lambda a, b: n(a) == 2, "two form modules"),
    P("list_modules", "limit", {}, 3, lambda a, b: len(rows(a.t, "fqn")) == 3 and within(rows(a.t, "fqn"), rows(b.t, "fqn")) and n(a) == n(b) == len(rows(b.t, "fqn")), "three of the modules and the total number"),
    P("read_module_source", "fqn", {}, PRICES, lambda a, b: source(a) == m.M_PRICES.rstrip("\n"), "the module text unchanged"),
    P("read_module_source", "moduleType", {"fqn": ORDER}, "МодульОбъекта", lambda a, b: "ОбработкаПроведения" in a.text and b.error, "the object module; without the type, a refusal with the list"),
    P("read_module_source", "startLine", {"fqn": PRICES}, 11, lambda a, b: source(a).split("\n")[0].startswith("Функция Пересчитать"), "starting from line 11"),
    P("read_module_source", "endLine", {"fqn": PRICES}, 1, lambda a, b: source(a) == "#Область ПрограммныйИнтерфейс", "one line"),
    P("read_method_source", "fqn", {"methodName": "Курс"}, PRICES, lambda a, b: "Функция Курс(Знач Валюта)" in a.text and "Пересчитать" not in a.text, "only this method"),
    P("read_method_source", "methodName", {"fqn": PRICES}, "курс", lambda a, b: "Функция Курс(Знач Валюта)" in a.text, "the method is found regardless of letter case"),
    P("read_method_source", "methodNames", {"fqn": PRICES}, ["Курс", "Missing"], lambda a, b: "Функция Курс" in a.text and "methodsNotFound" in a.text and "Missing" in a.text, "the found method and the list of those not found"),
    P("read_method_source", "moduleType", {"fqn": ORDER, "methodName": "ОбработкаПроведения"}, "ObjectModule", lambda a, b: "ОбработатьЗаказ" in a.text, "a method of the object module"),
    P("get_module_structure", "fqn", {}, TRICKY, lambda a, b: col(a, "Name") == ["ВыбратьПоУмолчанию", "EnglishName", "БезПробелов", "РазныеСтроки"], "four methods, without words from strings and comments"),
    P("get_module_structure", "moduleType", {"fqn": ORDER}, "ObjectModule", lambda a, b: col(a, "Name") == ["ОбработкаПроведения"], "a method of the object module"),
    P("get_module_structure", "responseFormat", {"fqn": TRICKY}, "detailed", lambda a, b: "Параметр" in a.text and "Parameters" in a.text and "Parameters" not in b.text, "the parameters column"),
    P("get_module_structure", "includeComments", {"fqn": PRICES, "responseFormat": "detailed"}, True, lambda a, b: "Возвращает курс валюты" in a.text and "Возвращает курс валюты" not in b.text, "method descriptions"),
    P("get_module_structure", "includeVariables", {"fqn": "CommonForm.ФормаВопроса"}, True, lambda a, b: "Счетчик" in a.text and "Счетчик" not in b.text, "a module variable"),
    # search
    P("search_in_code", "query", {"outputMode": "count"}, "ОБРАБОТАТЬЗАКАЗ", lambda a, b: n(a) == 3, "three lines regardless of letter case"),
    P("search_in_code", "caseSensitive", {"query": "пересчитать", "outputMode": "count"}, True, lambda a, b: n(a) == 0 and n(b) == 9, "no lines in lower case"),
    P("search_in_code", "isRegex", {"query": "Цены\\.Пере\\w+\\(\\)", "outputMode": "count"}, True, lambda a, b: n(a) == 6 and n(b) == 0, "six matches of the expression"),
    P("search_in_code", "limit", {"query": "Пересчитать", "outputMode": "lines"}, 2, lambda a, b: len(code(a)) == 2 and not Counter(code(a)) - Counter(code(b)) and n(a) == n(b) == len(code(b)), "two of the lines and the total number"),
    P("search_in_code", "maxResults", {"query": "Пересчитать", "outputMode": "lines"}, 2, lambda a, b: len(code(a)) == 2 and not Counter(code(a)) - Counter(code(b)) and n(a) == n(b) == len(code(b)), "two of the lines and the total number"),
    P("search_in_code", "offset", {"query": "Пересчитать", "outputMode": "files", "limit": 1}, 1, lambda a, b, c: rows(a.t, "fqn") == rows(c.t, "fqn")[1:2] != [] and PRICES in a.t, "the second file of the whole list", whole={"query": "Пересчитать", "outputMode": "files"}),
    P("search_in_code", "contextLines", {"query": "Возврат 1;"}, 0, lambda a, b: "Возврат 1;" in a.text and "Функция Курс" not in a.text and "Функция Курс" in b.text, "the matching line without its neighbours"),
    P("search_in_code", "outputMode", {"query": "Пересчитать"}, "files", lambda a, b: sorted(int(x) for x in col(a, "Matching lines")) == [1, 8], "two files with the number of matches"),
    P("search_in_code", "metadataType", {"query": "Процедура", "outputMode": "files", "limit": 200}, "commonForms", lambda a, b: "CommonForm.ФормаВопроса" in a.t and PRICES not in a.t, "only common forms"),
    P("search_in_code", "objects", {"query": "Пересчитать", "outputMode": "count"}, ["запуск"], lambda a, b: n(a) == 8 and n(b) == 9, "only the module Запуск"),
    P("search_in_code", "objectFqns", {"query": "Пересчитать", "outputMode": "count"}, ["ОбщийМодуль.Цены", "Catalog.Missing"], lambda a, b: n(a) == 1 and "Catalog.Missing" in a.text, "one module and the list of names not found"),
    P("search_in_code", "moduleTypes", {"query": "Процедура", "outputMode": "files", "limit": 200}, ["МодульМенеджера"], lambda a, b: set(col(a, "moduleType")) == {"ManagerModule"}, "only manager modules"),
    P("search_in_code", "includeTextTemplates", {"query": "маркершаблона", "outputMode": "count"}, True, lambda a, b: n(a) == 1 and n(b) == 0, "a match in a text template"),
    P("search_in_dcs", "query", {"outputMode": "count"}, "справочник.НОМЕНКЛАТУРА", lambda a, b: n(a) == 1, "one line"),
    P("search_in_dcs", "caseSensitive", {"query": "справочник.номенклатура", "outputMode": "count"}, True, lambda a, b: n(a) == 0 and n(b) == 1, "no matches in lower case"),
    P("search_in_dcs", "isRegex", {"query": "ВЫБРАТЬ\\s+Т", "outputMode": "count"}, True, lambda a, b: n(a) == 1 and n(b) == 0, "a match of the expression"),
    P("search_in_dcs", "outputMode", {"query": "Номенклатура"}, "files", lambda a, b: SCHEMA in a.text and "```" not in a.text, "a table of files"),
    P("search_in_dcs", "contextLines", {"query": "Т.Ссылка"}, 0, lambda a, b: len(numbered(a)) == 1 < len(numbered(b)) and [x for x in code(a) if re.match(r"\d+: ", x)] == [x for x in code(b) if x.startswith(numbered(a)[0] + ": ")] and "Т.Ссылка" in code(a)[-1], "the matching line without its neighbours"),
    P("search_in_dcs", "limit", {"query": "name", "outputMode": "lines"}, 1, lambda a, b: len(code(a)) == 1 < len(code(b)) and not Counter(code(a)) - Counter(code(b)) and n(a) == n(b) == len(code(b)), "one of the lines and the total number"),
    P("search_in_dcs", "offset", {"query": "name", "outputMode": "files"}, 1, lambda a, b: SCHEMA not in a.text and SCHEMA in b.text and n(a) == n(b) > 0, "nothing after the last file, the total number kept"),
    P("search_in_dcs", "objects", {"query": "Номенклатура", "outputMode": "count"}, ["Missing"], lambda a, b: n(a) == 0 and n(b) == 1, "no files"),
    P("search_in_dcs", "objectFqns", {"query": "Номенклатура", "outputMode": "count"}, ["Отчет.АнализПродаж"], lambda a, b: n(a) == 1, "the schema of this report"),
    # relations
    P("find_references", "objectFqn", {}, "ОбщийМодуль.Цены", lambda a, b: all(f"Line {x}" in a.text for x in CALL_LINES), "four lines with calls"),
    P("find_references", "limit", {"objectFqn": "Catalog.Контрагенты"}, 3, lambda a, b: len(refs(a)) == 3 < len(refs(b)) and not Counter(refs(a)) - Counter(refs(b)), "three of the references"),
    P("find_references", "scope", {"objectFqn": PRICES}, "metadata", lambda a, b: refs(a) and not Counter(refs(a)) - Counter(refs(b)) and all(" - " in r for r in refs(a)) and any(" - " not in r for r in refs(b)), "the references from metadata without those from code"),
    P("get_method_call_hierarchy", "fqn", {"methodName": "Пересчитать"}, "ОбщийМодуль.Цены", lambda a, b: [int(x) for x in col(a, "Line")][:4] == CALL_LINES, "four calls"),
    P("get_method_call_hierarchy", "methodName", {"fqn": COMMON}, "ОКРУГЛИТЬСУММУ", lambda a, b: "РассчитатьСумму" in a.text, "the calling method, the name in any letter case"),
    P("get_method_call_hierarchy", "moduleType", {"fqn": ORDER, "methodName": "ОбработкаПроведения", "direction": "callees"}, "ObjectModule", lambda a, b: "ОбработатьЗаказ" in a.text, "calls from the object module"),
    P("get_method_call_hierarchy", "direction", {"fqn": CALLS, "methodName": "ДваРаза"}, "callees", lambda a, b: n(a) == 3 and "ТекущаяДата" in a.text, "three outgoing calls"),
    P("get_method_call_hierarchy", "depth", {"fqn": COMMON, "methodName": "ОкруглитьСумму"}, 3, lambda a, b: {"ОбработатьЗаказ", "ОбработкаПроведения"} <= set(col(a, "Method")) and "ОбработкаПроведения" not in b.text, "the chain up to the posting handler"),
    P("get_method_call_hierarchy", "limit", {"fqn": PRICES, "methodName": "Пересчитать"}, 1, lambda a, b: len(rows(a.t, "Call Code")) == 1 and within(rows(a.t, "Call Code"), rows(b.t, "Call Code")) and n(a) == n(b) == len(rows(b.t, "Call Code")), "one of the calls and the total number"),
    P("get_method_call_hierarchy", "exactTotal", {"fqn": PRICES, "methodName": "Пересчитать", "limit": 1}, True, lambda a, b: n(a) == 4, "the exact number of calls", "minor"),
    P("get_method_call_hierarchy", "extApiPrefix", {"fqn": CALLS, "direction": "outgoing"}, "ОбщегоНаз", lambda a, b: any(r["Qualifier"] == "ОбщегоНазначения" and r["ExtAPI"] == "yes" for r in rows(a.t, "ExtAPI")) and "yes" not in b.text, "a mark on the module whose name starts this way"),
    P("get_outgoing_structures", "fqn", {}, "ОбщийМодуль.РаботаСЗаказами", lambda a, b: any(s["keys"] == ["Дата", "Сумма"] for s in a.d["structures"]), "the keys 'Дата' and 'Сумма'"),
    P("get_outgoing_structures", "method", {"fqn": ORDERS}, "отправитьвобмен", lambda a, b: a.d["structureCount"] == 1 < b.d["structureCount"], "only this method"),
    P("get_outgoing_structures", "qualifier", {"fqn": ORDERS}, "Missing", lambda a, b: a.d["structureCount"] == 0 < b.d["structureCount"], "no calls"),
    P("get_outgoing_structures", "limit", {"fqn": ORDERS}, 1, lambda a, b: len(a.d["structures"]) == a.d["structureCount"] == 1 < len(b.d["structures"]) and part(a.d["structures"], b.d["structures"]) and a.d["truncated"] is True, "one of the records and truncated"),
    P("get_outgoing_structures", "moduleType", {"fqn": ORDER}, "ObjectModule", lambda a, b: a.d["success"] and b.error, "the object module"),
    P("go_to_definition", "symbol", {}, "Справочник.Контрагенты", lambda a, b: "MetadataObject" in a.text and "Catalog.Контрагенты" in a.t, "the object and its modules"),
    P("go_to_definition", "fqn", {"symbol": "Курс"}, PRICES, lambda a, b: "Функция Курс" in a.text and b.error, "a method of the module; without fqn, a refusal"),
    P("go_to_definition", "moduleType", {"symbol": "ОбработкаПроведения", "fqn": ORDER}, "ObjectModule", lambda a, b: "ОбработатьЗаказ" in a.text, "a method of the object module"),
    P("go_to_definition", "includeSource", {"symbol": "Цены.Курс"}, False, lambda a, b: "qualifiedName: Цены.Курс" in a.text and "```" not in a.text and "```" in b.text, "the definition without the method text"),
    P("get_symbol_info", "fqn", {"line": 2, "column": 8}, CALLS, lambda a, b: "Пересчитать" in a.text and "сколько цен изменилось" in a.text, "the description of the called function"),
    P("get_symbol_info", "line", {"fqn": CALLS, "column": 2}, 11, lambda a, b: "МодульЦен" in a.text, "the variable in line 11"),
    P("get_symbol_info", "column", {"fqn": CALLS, "line": 2}, 3, lambda a, b: "Цены" in a.text and "Пересчитать" not in a.text, "the module, not the method"),
    P("get_symbol_info", "moduleType", {"fqn": ORDER, "line": 2, "column": 20}, "ObjectModule", lambda a, b: "ОбработатьЗаказ" in a.text, "a call in the object module"),
    P("get_content_assist", "fqn", {"line": 2, "column": 7}, CALLS, lambda a, b: {"Курс", "Пересчитать"} <= heads(a), "methods of the module Цены"),
    P("get_content_assist", "line", {"fqn": CALLS, "column": 7}, 25, lambda a, b: heads(a) and not {"Курс"} & heads(a), "another line gives other proposals"),
    P("get_content_assist", "column", {"fqn": CALLS, "line": 2}, 2, lambda a, b: "Пересчитать" not in heads(a) and a.d["totalProposals"] > 20, "the general list outside the module name"),
    P("get_content_assist", "limit", {"fqn": CALLS, "line": 2, "column": 7}, 2, lambda a, b: len(a.d["proposals"]) == a.d["returnedProposals"] == 2 and part(a.d["proposals"], b.d["proposals"]) and a.d["totalProposals"] == b.d["totalProposals"] == len(b.d["proposals"]), "two of the proposals and the total number"),
    P("get_content_assist", "offset", {"fqn": CALLS, "line": 2, "column": 7}, 2, lambda a, b: a.d["proposals"] == b.d["proposals"][2:] != [] and a.d["returnedProposals"] == len(a.d["proposals"]), "the proposals after the first two"),
    P("get_content_assist", "contains", {"fqn": CALLS, "line": 2, "column": 7}, "курс", lambda a, b: heads(a) == {"Курс"}, "only Курс"),
    P("get_content_assist", "moduleType", {"fqn": ORDER, "line": 2, "column": 18}, "ObjectModule", lambda a, b: "ОбработатьЗаказ" in heads(a), "methods of the module РаботаСЗаказами"),
    P("get_content_assist", "extendedDocumentation", {"fqn": CALLS, "line": 2, "column": 7}, True, lambda a, b: any(p.get("documentation") for p in a.d["proposals"]) and not any(p.get("documentation") for p in b.d["proposals"]) and part([{k: v for k, v in p.items() if k != "documentation"} for p in a.d["proposals"]], b.d["proposals"]) and len(a.d["proposals"]) == len(b.d["proposals"]), "the same proposals with descriptions", "minor"),
    # queries, forms, DCS
    P("validate_query", "queryText", {}, BAD_QUERY, lambda a, b: a.d["valid"] is False and "НетТакого" in a.full(), "an error: there is no field НетТакого"),
    P("validate_query", "fqn", {}, ORDERS, lambda a, b: a.d["foundCount"] == 1 and a.d["queries"][0]["valid"] is True, "the query of the module is validated"),
    P("validate_query", "method", {"fqn": ORDERS}, "РассчитатьСумму", lambda a, b: a.d.get("queries") == [] and b.d.get("queries"), "there are no queries in this method"),
    P("validate_query", "moduleType", {"fqn": ORDER}, "ObjectModule", lambda a, b: not a.error and b.error, "the object module"),
    P("validate_query", "includeFields", {"queryText": "ВЫБРАТЬ К.ИНН ИЗ Справочник.Контрагенты КАК К"}, True, lambda a, b: "ОсновнойДоговор" in a.full() and "ОсновнойДоговор" not in b.full(), "fields of the source"),
    P("validate_query", "dcsMode", {"queryText": "ВЫБРАТЬ К.ИНН ИЗ Справочник.Контрагенты КАК К {ГДЕ К.ИНН КАК ИНН}"}, True, lambda a, b: a.d["valid"] is True and a.d["dcsMode"] is True, "the DCS mode"),
    P("validate_form_model", "fqn", {}, "Документ.ЗаказПокупателя.Форма.ФормаСписка", lambda a, b: a.d["valid"] is True, "the form is valid"),
    P("get_form_layout_snapshot", "mode", {"fqn": FORM}, "full", lambda a, b: "mode: full" in a.text and not a.error, "the detailed mode"),
    P("get_form_layout_snapshot", "refresh", {"fqn": FORM}, True, lambda a, b: "success: true" in a.text or a.error, "the snapshot is rebuilt, or a refusal"),
    P("template_content", "fqn", {"method": "read"}, "ОбщийМакет.МакетПечати", lambda a, b: [x["name"] for x in a.d["template"]["areas"]] == ["Шапка", "Строка"], "the areas Шапка and Строка"),
    P("template_content", "areaName", {"method": "read", "fqn": "CommonTemplate.МакетПечати"}, "строка", lambda a, b: [c.get("text") or c.get("parameter") for c in a.d["template"]["cells"]] == ["Покупатель", "Контрагент"], "two cells of the area"),
    P("template_content", "limit", {"method": "read", "fqn": "CommonTemplate.МакетПечати"}, 1, lambda a, b: len(a.d["template"]["cells"]) == 1 < len(b.d["template"]["cells"]) and part(a.d["template"]["cells"], b.d["template"]["cells"]) and a.d["template"]["nextOffset"] == 1, "one of the cells and the next page"),
    P("template_content", "offset", {"method": "read", "fqn": "CommonTemplate.МакетПечати"}, 2, lambda a, b: [c.get("parameter") for c in a.d["template"]["cells"]] == ["Контрагент"], "the third cell"),
    P("template_content", "method", {"projectName": None}, "help", lambda a, b: "Methods" in a.full() and not a.error, "the help text"),
    P("get_template_screenshot", "fqn", {}, "CommonTemplate.МакетПечати", lambda a, b: len(a.image) > 100, "an image of the template"),
    P("dcs", "type", {"action": "get", "fqn": SCHEMA}, "dataSet", lambda a, b: "Продажи" in a.text, "the data set Продажи"),
    P("dcs", "action", {"type": "field", "fqn": SCHEMA}, "options", lambda a, b: "periodType" in a.text, "the reference of allowed values"),
    P("dcs", "fqn", {"action": "get", "type": "dynamicList"}, LIST + ".Attribute.Список", lambda a, b: f"{LIST}.Attribute.Список#/listSettings" in col(a, "Address"), "the dynamic list of the form with its list settings"),
    P("dcs", "format", {"action": "get", "type": "schema", "fqn": SCHEMA}, "xml", lambda a, b: "<DataCompositionSchema" in a.full(), "the schema XML"),
    P("dcs", "limit", {"action": "get", "type": "schema", "fqn": SCHEMA, "format": "xml"}, 200, lambda a, b: '"hasMore": true' in js(a) and '"hasMore": true' not in js(b), "a part of the XML and hasMore"),
    P("dcs", "offset", {"action": "get", "type": "schema", "fqn": SCHEMA, "format": "xml"}, 200, lambda a, b: a.d["xml"] and b.d["xml"][200:200 + len(a.d["xml"])] == a.d["xml"], "the XML from character 200"),
    # errors and checks
    P("get_project_errors", "severity", {}, "ERRORS", lambda a, b: 0 < n(a) < n(b) and "undefined-function" in a.text, "only errors"),
    P("get_project_errors", "checkId", {}, "undefined-function", lambda a, b: set(col(a, "Check code")) == {"undefined-function"}, "only this check"),
    P("get_project_errors", "objects", {}, ["CommonModule.Сложный"], lambda a, b: col(a, "Location") and all("Сложный" in x for x in col(a, "Location")), "only the module Сложный"),
    P("get_project_errors", "objectFqns", {}, [TRICKY, "Catalog.Missing"], lambda a, b: "Подождать" in a.full() and "Catalog.Missing" in a.full(), "issues of the module and the list of names not found"),
    P("get_project_errors", "modules", {}, [{"fqn": TRICKY}], lambda a, b: "Подождать" in a.text and "РаботаСЗаказами.Модуль" not in a.text, "issues of this module"),
    P("get_project_errors", "limit", {}, 2, lambda a, b: len(rows(a.t, "Check code")) == 2 and within(rows(a.t, "Check code"), rows(b.t, "Check code")) and n(a) == n(b), "two of the rows and the total number"),
    P("get_project_errors", "offset", {"limit": 4}, 2, lambda a, b: rows(a.t, "Check code")[:2] == rows(b.t, "Check code")[2:4] != [] and n(a) == n(b), "the third and fourth rows"),
    P("get_project_errors", "responseFormat", {"limit": 5}, "detailed", lambda a, b: "Has docs" in a.text and "Has docs" not in b.text, "the Has docs column"),
    P("get_problem_summary", "groupBy", {}, "check", lambda a, b: "common-module-type" in a.text and "common-module-type" not in b.text, "counts by check"),
    P("get_problem_summary", "top", {"groupBy": "check"}, 2, lambda a, b: groups(a)[0] == groups(b)[0][:2] and len(groups(b)[0]) > 2 and len(groups(a)[1]) == 1 and int(groups(a)[1][0]["Count"]) == n(a) - sum(int(r["Count"]) for r in groups(a)[0]), "two groups and the rest folded into one row"),
    P("get_problem_summary", "severity", {}, "ERRORS", lambda a, b: severities(a) == sev(a, "ERRORS") == sev(b, "ERRORS") > 0, "counts of errors only"),
    P("get_problem_summary", "checkId", {}, "undefined-function", lambda a, b: severities(a) == 1 < severities(b), "one issue"),
    P("get_problem_summary", "modules", {}, [{"fqn": TRICKY}], lambda a, b: 0 < severities(a) < severities(b), "counts for the module"),
    P("get_check_description", "checkId", {}, "common-module-type", lambda a, b: "common-module-type" in a.text, "the check description"),
    P("project_checks", "checkIds", {"action": "list"}, ["module-unused-local-variable"], lambda a, b: a.d["total"] == 1, "one check"),
    P("project_checks", "limit", {"action": "list"}, 2, lambda a, b: len(a.d["checks"]) == a.d["returned"] == 2 and part(a.d["checks"], b.d["checks"]) and a.d["total"] == b.d["total"] > 200, "two of the checks and the total number"),
    P("project_checks", "offset", {"action": "list", "limit": 2}, 2, lambda a, b, c: a.d["checks"] == c.d["checks"][2:4] != [], "the third and fourth checks of the whole list", whole={"action": "list", "limit": 4}),
    P("project_checks", "onlyCustomized", {"action": "list"}, True, lambda a, b: a.d["total"] == 0, "no customized checks"),
    P("project_checks", "action", {}, "profiles", lambda a, b: a.d["profiles"][0]["name"] == "Default", "profiles"),
    P("get_markers", "markerKind", {}, "bookmark", lambda a, b: n(a) == 0 and n(b) == 2, "no bookmarks, two task markers"),
    P("get_markers", "priority", {}, "high", lambda a, b: n(a) == 1 and "FIXME" in a.text, "one FIXME marker"),
    P("get_markers", "objects", {}, ["Цены"], lambda a, b: n(a) == 0 and n(b) == 2, "no task markers in this module"),
    P("get_markers", "objectFqns", {}, [ORDERS], lambda a, b: n(a) == 2, "two task markers of the module"),
    P("get_markers", "limit", {}, 1, lambda a, b: len(rows(a.t, "Type")) == 1 < len(rows(b.t, "Type")) and within(rows(a.t, "Type"), rows(b.t, "Type")), "one of the rows"),
    # help and server
    P("get_platform_documentation", "typeName", {}, "ТаблицаЗначений", lambda a, b: "ValueTable" in a.text and "CopyColumns" in a.text, "the type by its Russian name"),
    P("get_platform_documentation", "category", {"typeName": "СтрНайти"}, "builtin", lambda a, b: "StrFind" in a.text and b.error, "a global function"),
    P("get_platform_documentation", "memberName", {"typeName": "Array"}, "Добавить", lambda a, b: doc(a) == ["Add"], "one method"),
    P("get_platform_documentation", "memberType", {"typeName": "ValueTable"}, "property", lambda a, b: "## Properties" in a.text and "## Methods" not in a.text, "only properties"),
    P("get_platform_documentation", "limit", {"typeName": "ValueTable"}, 3, lambda a, b: len(re.findall(r"^### .*", a.text, re.M)) == 3 < len(re.findall(r"^### .*", b.text, re.M)) and not Counter(re.findall(r"^### .*", a.text, re.M)) - Counter(re.findall(r"^### .*", b.text, re.M)), "three of the records"),
    P("get_platform_documentation", "language", {"typeName": "Array", "responseFormat": "detailed"}, "ru", lambda a, b: "Добавляет" in a.text and "Добавляет" not in b.text, "the Russian description"),
    P("get_platform_documentation", "responseFormat", {"typeName": "Array"}, "detailed", lambda a, b: "Parameters" in a.text and "Parameters" not in b.text, "method parameters"),
    P("get_platform_documentation", "projectName", {"typeName": "Array"}, DEMO, lambda a, b: "Array" in a.text, "documentation for the project version"),
    P("get_tool_guide", "toolName", {}, "find_references", lambda a, b: "find_references" in a.text, "the guide of the tool"),
    P("get_tool_guide", "mode", {"toolName": "modify_metadata"}, "summary", lambda a, b: a.text.splitlines()[0] == b.text.splitlines()[0] == "# modify_metadata" and less(a, b) and toc(a, b), "the list of the guide's sections, each with its anchor"),
    P("get_tool_guide", "section", {"toolName": "list_modules"}, "Examples", lambda a, b: re.findall(r"^## (.+?) *$", a.text, re.M) == ["Examples"] and less(a, b), "one section"),
    P("get_tool_guide", "query", {"toolName": "list_modules"}, "truncation", lambda a, b: "truncation" in a.text.lower() and less(a, b), "places with this word"),
    P("get_mcp_history", "limit", {}, 1, lambda a, b: len(a.d["records"]) == a.d["returned"] == 1 < a.d["matched"], "one record of those matched"),
    P("get_mcp_history", "tool", {}, "list_projects", lambda a, b: {r["tool"] for r in a.d["records"]} == {"list_projects"}, "only this tool"),
    P("get_mcp_history", "status", {}, "error", lambda a, b: a.d["records"] and {r["status"] for r in a.d["records"]} == {"error"}, "only errors"),
    P("get_mcp_history", "minDurationMs", {}, 10 ** 7, lambda a, b: a.d["matched"] == 0, "there are no calls that long"),
    P("get_mcp_history", "sinceMs", {}, 4 * 10 ** 12, lambda a, b: a.d["matched"] == 0, "no records from the future"),
    P("get_mcp_history", "untilMs", {}, 1, lambda a, b: a.d["matched"] == 0, "no records before 1970"),
    P("get_mcp_history", "includeBodies", {"limit": 1}, True, lambda a, b: "requestJson" in a.full() and "requestJson" not in b.full(), "request texts"),
    P("get_mcp_history", "includeStats", {"limit": 1}, True, lambda a, b: bool(stats(a)) and not b.d.get("stats"), "a summary by tool whose rows add up to its total"),
    P("get_bm_activity", "sampleMs", {}, 0, lambda a, b: a.d["sampleMs"] == 0, "without waiting"),
    P("get_bm_activity", "maxFrames", {"sampleMs": 0}, 1, lambda a, b: "verdict" in a.d and all(isinstance(f, list) and len(f) <= 1 for f in frames(a.d)), "at most one frame in every stack", "minor"),
    P("edt_dialog", "action", {}, "list", lambda a, b: a.d["dialogs"] == [], "no open dialogs"),
    P("list_breakpoints", "projectName", {}, DEMO, lambda a, b: a.d["success"], "breakpoints of the project"),
    P("list_configurations", "type", {}, "client", lambda a, b: a.d["success"], "client launch configurations"),
    # logs
    P("get_event_log", "logDir", {}, LOG, lambda a, b: len(ev(a)) == 5, "five records"),
    P("get_event_log", "severity", {"logDir": LOG}, ["Ошибка"], lambda a, b: ev(a) == ["Файл не найден"], "one error"),
    P("get_event_log", "user", {"logDir": LOG}, ["Петров"], lambda a, b: ev(a) == ["Файл не найден"], "the record of the user Петров"),
    P("get_event_log", "from", {"logDir": LOG}, "2026-07-05", lambda a, b: len(ev(a)) == 4, "four records since July 5"),
    P("get_event_log", "to", {"logDir": LOG}, "2026-07-04", lambda a, b: len(ev(a)) == 1, "one record of July 4, the whole day is included"),
    P("get_event_log", "event", {"logDir": LOG}, "_$Data$_.Update", lambda a, b: ev(a) == ["Изменён заказ", "Примечание"], "two records about a change"),
    P("get_event_log", "eventContains", {"logDir": LOG}, "ЗАГРУЗКА", lambda a, b: ev(a) == ["Файл не найден"], "the exchange event"),
    P("get_event_log", "metadataContains", {"logDir": LOG}, "документ", lambda a, b: ev(a) == ["Изменён заказ", "Примечание"], "records about documents"),
    P("get_event_log", "commentContains", {"logDir": LOG}, "ИЗМЕНЁН", lambda a, b: ev(a) == ["Изменён заказ"], "the record with this word"),
    P("get_event_log", "session", {"logDir": LOG}, "7", lambda a, b: ev(a) == ["Примечание"], "the record of session 7"),
    P("get_event_log", "limit", {"logDir": LOG}, 2, lambda a, b: len(a.d["events"]) == a.d["returned"] == 2 and part(a.d["events"], b.d["events"]) and a.d["matched"] == len(b.d["events"]) == 5, "two of the five records"),
    P("get_event_log", "offset", {"logDir": LOG}, 4, lambda a, b: ev(a) == ["Примечание"], "the last record"),
    P("get_event_log", "order", {"logDir": LOG}, "date_desc", lambda a, b: ev(a) == ev(b)[::-1], "the reverse order"),
    P("get_tech_log", "path", {"mode": "events"}, TJ, lambda a, b: len(col(a, "Event")) == 5, "five events"),
    P("get_tech_log", "mode", {"path": TJ}, "events", lambda a, b: col(a, "Event") == ["CALL", "DBMSSQL", "EXCP", "TLOCK", "TDEADLOCK"], "events in order"),
    P("get_tech_log", "event", {"path": TJ, "mode": "events"}, "EXCP", lambda a, b: col(a, "Event") == ["EXCP"], "only exceptions"),
    P("get_tech_log", "minDurationMs", {"path": TJ, "mode": "events"}, 1000, lambda a, b: col(a, "Event") == ["CALL", "TLOCK"], "longer than a second"),
    P("get_tech_log", "from", {"path": TJ, "mode": "events"}, "2026-07-05T14:31:00", lambda a, b: col(a, "Event") == ["TLOCK", "TDEADLOCK"], "since 14:31"),
    P("get_tech_log", "to", {"path": TJ, "mode": "events"}, "2026-07-05T14:30:01", lambda a, b: col(a, "Event") == ["CALL"], "until 14:30:01"),
    P("get_tech_log", "session", {"path": TJ, "mode": "events"}, "6", lambda a, b: col(a, "Event") == ["TLOCK", "TDEADLOCK"], "session 6"),
    P("get_tech_log", "contains", {"path": TJ, "mode": "events", "property": "Descr"}, "Деление", lambda a, b: col(a, "Event") == ["EXCP"], "the event with this text"),
    P("get_tech_log", "property", {"path": TJ, "mode": "events", "contains": "Деление"}, "Descr", lambda a, b: col(a, "Event") == ["EXCP"], "the search in this property"),
    P("get_tech_log", "limit", {"path": TJ, "mode": "events"}, 2, lambda a, b: len(col(a, "Event")) == 2 and within(rows(a.t, "Event"), rows(b.t, "Event")) and len(col(b, "Event")) == 5 and says(a, 5, b), "two of the five events and their total"),
    P("get_tech_log", "offset", {"path": TJ, "mode": "events"}, 4, lambda a, b: col(a, "Event") == ["TDEADLOCK"], "the last event"),
    P("get_tech_log", "problem", {"mode": "describe"}, "slow-db", lambda a, b: "slow-db" in a.text and len(a.text) < len(b.text), "the description of one problem"),
    P("get_tech_log", "profile", {"mode": "describe"}, "locks", lambda a, b: re.search(r"^## locks *\n+\*\*Meaning:\*\* \S.{20,}", a.text, re.M) and a.text != b.text, "the description of the profile"),
    P("manage_tech_log", "profile", {"mode": "preview", "location": "scan/tl"}, "locks", lambda a, b: {"TLOCK", "TTIMEOUT", "TDEADLOCK"} <= names(a) and "TLOCK" not in names(b), "lock events in the capture"),
    P("manage_tech_log", "thresholdMs", {"mode": "preview", "location": "scan/tl", "profile": "slow-calls"}, 777, lambda a, b: {"CALL", "SCALL"} <= names(a) and all([q.get("value") for q in e.findall(TL + "ge") if q.get("property") == "durationus"] == ["777000"] for e in events(a) if e.find(TL + "eq").get("value") in ("CALL", "SCALL")), "the threshold of 777 ms on every call event"),
    P("manage_tech_log", "infobase", {"mode": "preview", "location": "scan/tl", "profile": "db"}, "ПробнаяБаза", lambda a, b: bool(events(a)) and all(any(q.get("property") == "p:processName" and q.get("value") == "ПробнаяБаза" for q in e.findall(TL + "eq")) for e in events(a)) and "ПробнаяБаза" not in ET.tostring(log(b), encoding="unicode"), "a filter by infobase on every event"),
    P("manage_tech_log", "historyHours", {"mode": "preview", "location": "scan/tl", "profile": "db"}, 13, lambda a, b: log(a).get("history") == "13" != log(b).get("history"), "13 hours of history in the configuration"),
    P("manage_tech_log", "extraEvents", {"mode": "preview", "location": "scan/tl", "profile": "db"}, "TTIMEOUT", lambda a, b: names(a) == names(b) | {"TTIMEOUT"} != names(b), "the event is added to the capture"),
    P("manage_tech_log", "plans", {"mode": "preview", "location": "scan/tl", "profile": "db"}, True, lambda a, b: has(a, "plansql") and not has(b, "plansql") and names(a) == names(b), "query plans"),
    P("manage_tech_log", "dbmsLocks", {"mode": "preview", "location": "scan/tl", "profile": "locks"}, True, lambda a, b: has(a, "dbmslocks") and not has(b, "dbmslocks") and names(a) == names(b), "DBMS locks"),
    P("manage_tech_log", "rotationMb", {"mode": "preview", "location": "scan/tl", "profile": "db"}, 77, lambda a, b: log(a).get("rotationsize") == "77" != log(b).get("rotationsize"), "the file size"),
]


def js(a: Answer) -> str:
    import json
    return json.dumps(a.data, ensure_ascii=False)


def heads(a: Answer) -> set[str]:
    return {re.split(r"[( :]", p["displayString"])[0] for p in a.d["proposals"]}


def source(a: Answer) -> str:
    return re.search(r"```bsl\n(.*?)\n?```", a.text, re.S)[1].rstrip("\n")  # type: ignore[index]
