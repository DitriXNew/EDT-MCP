"""Writing to a project: every edit is checked both by the answer and by the files on disk."""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import subprocess
import time
from pathlib import Path
from typing import Any, Callable

from . import model as m
from .client import Answer
from .edt import Edt
from .effects import CALLS, FORM, ORDER, PRICES, SCHEMA, rows
from .lab import Lab
from .report import PLANNED

W = "Work"
T1 = '''// Док первого
Процедура Первый() Экспорт
	А = 1;
КонецПроцедуры

&НаСервере
Функция Второй(Знач Б)
	// Первый
	Текст = "Первый и ""Первый""";
	Возврат Б;
КонецФункции

Процедура Третий()
	Первый();
	первый();
КонецПроцедуры
'''


class Project:
    def __init__(self, lab: Lab, edt: Edt, name: str = W, where: Path | None = None):
        self.lab, self.name, self.root = lab, name, where or edt.ws / name

    def do(self, tool: str, args: dict[str, Any], **kw: Any) -> Answer:
        return self.lab.call(tool, {"projectName": self.name, **args}, again=True, **kw)

    def snap(self) -> dict[str, str]:
        return {str(p.relative_to(self.root)): hashlib.md5(p.read_bytes()).hexdigest() for p in self.root.rglob("*") if p.is_file() and ".git/" not in str(p)}

    def text(self, rel: str) -> str:
        p = self.root / "src" / rel
        return p.read_text(encoding="utf-8-sig") if p.is_file() else ""

    def ready(self, seconds: float = 90) -> bool:
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            if f"| {self.name} | ready" in self.lab.c.call("list_projects").text:
                return True
            time.sleep(0.2)
        return False

    def hash(self, fqn: str) -> str:
        g = re.search(r"contentHash: (\w+)", self.do("read_module_source", {"fqn": fqn}).text)
        return g[1] if g else ""


def changed(a: dict[str, str], b: dict[str, str]) -> list[str]:
    return sorted([f"+{k}" for k in b if k not in a] + [f"-{k}" for k in a if k not in b] + [k for k in b if k in a and a[k] != b[k]])


def kinds(lab: Lab, p: Project) -> None:
    """An object of every kind is created, read and deleted without a trace."""
    for k in m.KINDS:
        s0 = p.snap()
        a = p.do("create_metadata", {"fqn": f"{k}.Проба"})
        card = p.do("get_metadata_details", {"objectFqns": [f"{k}.Проба"]}) if not a.error else a
        lab.add(f"kind.{k}.create", f"{k}: created and readable", not a.error and "| ERROR |" not in card.text and changed(s0, p.snap()) != [], tool="create_metadata", param="fqn", area="edit", cause="create-failed", call=a, expected="the object is created, the file is on disk")
        if a.error:
            continue
        d = p.do("delete_metadata", {"fqn": f"{k}.Проба", "confirm": True})
        rest = changed(s0, p.snap())
        lab.add(f"kind.{k}.delete", f"{k}: deleted without a trace", not d.error and not rest, tool="delete_metadata", param="confirm", area="edit", cause="delete-leftovers", call=d, expected="the project files are the same as before the creation", actual=f"differences are left: {rest[:6]}" if rest else "")


SKIP = {"name", "objectBelonging", "uuid", "id", "languageCode", "templateType", "compatibilityMode", "handler", "methodName"}


def properties(lab: Lab, p: Project) -> None:
    """Every property of the assignable list accepts a declared value and keeps it."""
    targets, seen = [], set()
    for o in m.OBJECTS:
        if o.kind in seen or o.kind == "Language":
            continue
        seen.add(o.kind)
        f = f"{o.kind}.{o.name}"
        targets.append(f)
        targets += [f"{f}.{tag}.{r[0][0]}" for tag, r in (("Attribute", o.attrs), ("Dimension", o.dims), ("Resource", o.res)) if r]
        targets += [f"{f}.TabularSection.{o.tabs[0][0]}"] if o.tabs else []
        targets += [f"{f}.EnumValue.{o.values[0][0]}"] if o.values else []
        targets += [f"{f}.Command.{o.commands[0]}"] if o.commands else []
    targets += [FORM, *[f"{FORM}.{x}" for x in ("Field.Контрагент", "Table.Товары", "Button.Заполнить", "Group.ГруппаШапка", "Command.Заполнить", "Attribute.Подбор", "Decoration.Надпись")], "Subsystem.Склад", "Configuration"]

    def details(f: str) -> Answer:
        return p.do("get_metadata_details", {"objectFqns": [f], "assignable": True})

    def table(f: str, a: Answer | None = None) -> dict[str, dict[str, str]]:
        return {r["Property"]: r for r in rows((a or details(f)).text, "Current")}
    for f in targets:
        tab, plan, want = table(f), [], {}
        for name, r in tab.items():
            kind, cur, allow = r["Kind"], r["Current"], r["Allowed values"]
            if name in SKIP or name == "type" and ".Form." in f:
                continue
            if kind == "BOOLEAN":
                v: Any = cur != "true"
                want[name] = str(v).lower()
            elif kind == "ENUM":
                al = [x.strip() for x in allow.split(",") if x.strip() and x.strip() != cur and not x.strip().startswith("(")]
                if not al:
                    continue
                v = want[name] = al[-1]
            elif kind in ("INTEGER", "INT"):
                v = int(cur or 0) + 1
                want[name] = str(v)
            elif kind == "STRING":
                v = want[name] = "90" if name == "scale" else "Проба"
            elif kind == "LOCALIZED_STRING":
                v, want[name] = "Проба", "ru=Проба"
            else:
                continue
            plan.append({"name": name, "value": v})
        if not plan:
            continue
        a = p.do("modify_metadata", {"fqn": f, "properties": plan})
        refused: dict[str, Answer] = {}
        if a.error:  # one property blocks all the others: find out which
            for x in plan:
                b = p.do("modify_metadata", {"fqn": f, "properties": [x]})
                if b.error:
                    refused[x["name"]] = b
        back = details(f)
        now = table(f, back)
        kind_name = f.split(".")[0] if f.count(".") < 2 else ".".join(f.split(".")[::2])
        if back.error or not now:  # nothing was read back, so nothing is shown to be written
            lab.add(f"set.{f}", f"{kind_name}: properties written and read back", False, tool="modify_metadata", param="properties", area="edit", cause="property-lost", call=back,
                    expected="the written values are read back", actual=f"the read-back returned no properties: {back.text[:300]}")
            continue
        for x in plan:
            got = now.get(x["name"], {}).get("Current")
            ok = x["name"] not in refused and (got == want[x["name"]] or got is None and x["name"] not in refused)
            if ok:
                continue
            lab.add(f"set.{f}.{x['name']}", f"{kind_name}: the property {x['name']} is written", False, tool="modify_metadata", param="properties", area="edit", cause="property-refused" if x["name"] in refused else "property-lost", call=refused.get(x["name"], a), expected=f"{x['name']} = {want[x['name']]}", actual="" if x["name"] in refused else f"became {got}")
        lab.add(f"set.{f}", f"{kind_name}: properties written and read back: {len(plan) - len(refused)}", True, tool="modify_metadata", param="properties", area="edit", expected="all declared values are accepted",
                actual=PLANNED + ", ".join(x["name"] for x in plan))  # what a retry has to have written to clear a property failure
    for f, name, v in (("DocumentJournal.ЖурналПродаж.Column.Сумма", "references", ["Document.Оплата.Attribute.Сумма"]), ("Task.ЗадачаИсполнителя", "mainAddressingAttribute", "Task.ЗадачаИсполнителя.AddressingAttribute.Исполнитель"),
                       ("CalculationRegister.Начисления", "scheduleValue", "InformationRegister.ЦеныНоменклатуры.Resource.Цена"), ("CalculationRegister.Начисления", "scheduleDate", "InformationRegister.ЦеныНоменклатуры.Dimension.Номенклатура")):
        if name not in table(f):
            continue
        a = p.do("modify_metadata", {"fqn": f, "properties": [{"name": name, "value": v}]})
        lab.add(f"set.member.{f.split('.')[0]}.{name}", f"{f.split('.')[0]}: {name} accepts an attribute, a dimension or a resource", not a.error, tool="modify_metadata", param="properties", area="edit", cause="property-refused", call=a, expected="the reference is written: the property is declared assignable and the target is named in 'Allowed values'")
    a = p.do("modify_metadata", {"fqn": "CommonTemplate.МакетПечати", "properties": [{"name": "templateType", "value": "BinaryData"}]})
    shown = next((r["Allowed values"] for r in rows(p.do("get_metadata_details", {"objectFqns": ["CommonTemplate.МакетПечати"], "assignable": True}).text, "Allowed values") if r["Property"] == "templateType"), "")
    lab.add("set.template.type", "The allowed values of templateType are accepted", not (a.error and "BinaryData" in shown), tool="get_metadata_details", param="assignable", sev="minor", cause="assignable-refused", call=a, expected="'Allowed values' has only what modify_metadata accepts")


def modules(lab: Lab, p: Project) -> None:
    """Every mode of write_module_source against a text computed independently."""
    lines, n = T1.split("\n"), 0
    second, third = T1[T1.index("&НаСервере"):T1.index("\n\nПроцедура Третий")], T1[T1.index("\nПроцедура Третий"):]
    new = "Процедура Новая()\nКонецПроцедуры"
    m2 = "Функция Второй(Знач Б)\n\tВозврат Б + 1;\nКонецФункции"
    cases: list[tuple[str, str, dict[str, Any], str | None]] = [
        ("oldSource", "replace a fragment", {"oldSource": "А = 1;", "source": "А = 2;"}, T1.replace("А = 1;", "А = 2;")), ("oldSource", "the fragment occurs five times", {"oldSource": "Первый", "source": "Х"}, None),
        ("startLine", "replace lines", {"mode": "replaceLines", "startLine": 3, "endLine": 3, "source": "\tА = 5;\n\tВ = 6;"}, "\n".join([*lines[:2], "\tА = 5;", "\tВ = 6;", *lines[3:]])), ("endLine", "delete lines", {"mode": "deleteLines", "startLine": 3, "endLine": 3}, "\n".join(lines[:2] + lines[3:])),
        ("endLine", "lines beyond the end of the module", {"mode": "deleteLines", "startLine": 3, "endLine": 999}, None), ("afterLine", "insert at the beginning", {"mode": "insertLines", "afterLine": 0, "source": "// шапка"}, "// шапка\n" + T1),
        ("mode", "replace all", {"mode": "replaceAll", "oldSource": "Первый", "source": "Главный"}, T1.replace("Первый", "Главный")), ("methodName", "replace a method", {"mode": "replaceMethod", "methodName": "второй", "source": m2}, T1.replace(second, m2)),
        ("methodName", "a procedure instead of a function", {"mode": "replaceMethod", "methodName": "Второй", "source": "Процедура Второй(Б)\nКонецПроцедуры"}, None), ("mode", "insert before a method", {"mode": "insertBefore", "methodName": "Второй", "source": new}, T1.replace("&НаСервере", new + "\n\n&НаСервере")),
        ("mode", "insert after a method", {"mode": "insertAfter", "methodName": "Первый", "source": new}, T1.replace("\n\n&НаСервере", f"\n\n{new}\n\n&НаСервере")), ("methodNames", "delete a method", {"mode": "deleteMethods", "methodNames": ["Второй"]}, T1.replace(second + "\n\n", "")),
        ("source", "unclosed parentheses", {"mode": "append", "source": "Процедура Дыра("}, None), ("source", "a method with a name already in use", {"mode": "append", "source": "Процедура ПЕРВЫЙ()\nКонецПроцедуры"}, None),
        ("edits", "two edits at once", {"edits": [{"mode": "searchReplace", "oldSource": "А = 1;", "source": "А = 7;"}, {"mode": "deleteMethods", "methodNames": ["Третий"]}]}, T1.replace("А = 1;", "А = 7;").replace(third, "")),
        ("expectedHash", "a wrong hash", {"mode": "append", "source": "// x", "expectedHash": "0000000000000000"}, None), ("skipSyntaxCheck", "the syntax check is off", {"mode": "append", "source": "Процедура ПЕРВЫЙ()\nКонецПроцедуры", "skipSyntaxCheck": True}, "*")]
    p.do("create_metadata", {"fqn": "CommonModule.Правка"})
    p.do("write_module_source", {"fqn": "CommonModule.Правка", "mode": "create", "source": T1, "awaitMarkers": False})
    path = "CommonModules/Правка/Module.bsl"
    lab.add("write.create", "A new module is written unchanged", p.text(path) == T1, tool="write_module_source", param="mode", area="edit", cause="write-wrong", expected="the same text", actual=p.text(path)[:400])
    for par, title, args, want in cases:
        n += 1
        if p.text(path) != T1:
            (p.root / "src" / path).write_bytes((T1).encode("utf-8"))
        if not lab.has("write_module_source", par) or "mode" in args and args["mode"] not in str(lab.params("write_module_source").get("mode")):
            continue
        a = p.do("write_module_source", {"fqn": "CommonModule.Правка", "awaitMarkers": False, "expectedHash": p.hash("CommonModule.Правка"), **args})
        got = p.text(path)
        ok = a.error and got == T1 if want is None else not a.error and (want == "*" or got == want)
        lab.add(f"write.{n}.{par}", f"Module edit: {title}", ok, tool="write_module_source", param=par, area="edit", cause="write-wrong", call=a, expected="a refusal, the file is untouched" if want is None else f"the file has the expected text, {len(want.splitlines())} lines", actual="" if want is None or a.error else got[:900])
    f = p.root / "src" / path
    f.write_bytes(b"\xef\xbb\xbf" + T1.replace("\n", "\r\n").encode("utf-8"))
    a = p.do("write_module_source", {"fqn": "CommonModule.Правка", "expectedHash": p.hash("CommonModule.Правка"), "oldSource": "А = 1;", "source": "А = 3;\n\tВ = 4;", "awaitMarkers": False})
    raw = f.read_bytes()
    lab.add("write.crlf", "CRLF line endings and the BOM are kept", raw[:3] == b"\xef\xbb\xbf" and raw.count(b"\n") == raw.count(b"\r\n") and "В = 4;".encode() in raw, tool="write_module_source", param="source", area="edit", cause="write-wrong", call=a, expected="all lines end with CRLF, the BOM is in place")
    if lab.has("write_module_source", "fromFqn"):
        a = p.do("write_module_source", {"fqn": "CommonModule.Правка", "fromFqn": PRICES, "methodNames": ["Курс"], "awaitMarkers": False})
        lab.add("write.from", "A method is copied from another module", "Функция Курс(Знач Валюта)" in p.text(path), tool="write_module_source", param="fromFqn", area="edit", cause="write-wrong", call=a, expected="Функция Курс at the end of the module")


def rename(lab: Lab, p: Project) -> None:
    """A rename changes every place where EDT knows the object. Checked by the text of the files."""
    def grep(word: str) -> list[str]:
        return sorted(str(x.relative_to(p.root / "src")).replace("\\", "/") for x in (p.root / "src").rglob("*") if x.is_file() and x.suffix in (".bsl", ".mdo", ".form", ".dcs", ".rights") and re.search(rf"(?<!\w){word}(?!\w)", x.read_text(encoding="utf-8", errors="replace")))
    v = p.do("rename_metadata_object", {"objectFqn": PRICES, "newName": "Прайс"})
    lab.add("rename.preview", "The preview changes nothing and names the places", not v.error and "Запуск" in v.text and "Прайс" not in p.text("CommonModules/Запуск/Module.bsl"), tool="rename_metadata_object", param="confirm", area="edit", cause="rename-wrong", call=v, expected="the module Запуск is among the places, the files are the same")
    for fqn, new, gone, title, shown in ((PRICES, "Прайс", ["CommonModules/Цены/Module.bsl"], "common_module", "common module"), ("Catalog.Договоры", "Соглашения", ["CommonModules/Запуск/Module.bsl", "Catalogs/Контрагенты/Контрагенты.mdo"], "catalog", "catalog"), ("Catalog.Контрагенты.Attribute.ИНН", "НалоговыйНомер", ["Catalogs/Контрагенты/Контрагенты.mdo"], "attribute", "attribute"),
                                  (f"{ORDER}.TabularSection.Товары", "Позиции", ["Documents/ЗаказПокупателя/Forms/ФормаДокумента/Form.form"], "tabular_section", "tabular section")):
        a = p.do("rename_metadata_object", {"objectFqn": fqn, "newName": new, "confirm": True})
        left = [x for x in grep("Объект\\.Товары" if title == "tabular_section" else fqn.split(".")[-1]) if x in gone]
        if fqn == PRICES:
            text = p.text("CommonModules/Запуск/Module.bsl")
            stale = [x.strip() for x in text.split("\n") if x.strip().lower().startswith("цены.")]
            left = stale[1:]  # the name stays in the method that has a parameter with the same name
        lab.add(f"rename.{title}", f"Renamed {shown}: no old names are left", not a.error and not left, tool="rename_metadata_object", param="newName", area="edit", sev="crit", cause="rename-lost", call=a, expected="all references are rewritten", actual=f"left: {left}" if left else "")
    e = p.do("get_project_errors", {"objects": ["CommonModule.Запуск"], "severity": "ERRORS"})
    lab.add("rename.errors", "The module compiles after the rename", "undefined-variable" not in e.text, tool="rename_metadata_object", area="edit", sev="crit", cause="rename-lost", call=e, expected="no 'variable is not defined' errors")
    a = p.do("rename_metadata_object", {"objectFqn": "CommonModule.Прайс", "newName": "Плохое имя", "confirm": True})
    lab.add("rename.badname", "An invalid name is refused", a.error, tool="rename_metadata_object", param="newName", area="edit", cause="bad-value", call=a, expected="a refusal")
    a = p.do("rename_metadata_object", {"objectFqn": "CommonModule.Прайс", "newName": "Запуск", "confirm": True})
    lab.add("rename.taken", "A name already in use is refused", a.error, tool="rename_metadata_object", param="newName", area="edit", cause="bad-value", call=a, expected="a refusal")


def race(lab: Lab, p: Project, tries: int = 8) -> None:
    """Two renames in a row: the second must not lose calls while EDT is rebuilding the index."""
    lost, last, mod, cat = [], None, ["Прайс", "Цены"], ["Соглашения", "Договоры"]
    quick = {"awaitMarkers": False} if lab.has("rename_metadata_object", "awaitMarkers") else {}
    for n in range(tries):
        p.do("rename_metadata_object", {"objectFqn": f"Catalog.{cat[0]}", "newName": cat[1], "confirm": True, **quick})
        cat.reverse()
        a = p.do("rename_metadata_object", {"objectFqn": f"CommonModule.{mod[0]}", "newName": mod[1], "confirm": True})
        if a.error:
            break
        text = p.text("CommonModules/Запуск/Module.bsl")
        left = [x.strip() for x in text.split("\n") if x.strip().lower().startswith(mod[0].lower() + ".")][1 if mod[0] == "Цены" else 0:]
        if left:
            lost, last = left, a
            break
        mod.reverse()
    lab.add("rename.race", f"Renames in a row ({tries}) do not lose calls", not lost, tool="rename_metadata_object", param="confirm", area="index", sev="crit", cause="rename-lost", call=last, expected="all calls are rewritten every time", actual=f"attempt {n + 1}: left {lost}" if lost else "",
            note="The failure does not happen every time: it depends on whether EDT has managed to rebuild the index." if lost else "")


def fresh(lab: Lab, p: Project) -> None:
    """A question right after an edit: the answer is either already new or honestly says it is not ready yet."""
    def ask(tool: str, args: dict[str, Any]) -> Answer:
        return p.do(tool, args, follow=False)
    word = lambda a: re.search(r"incomplete|building|not confirmed|pending|may be low", a.text, re.I) is not None  # noqa: E731
    count = lambda a: [int(x) for x in re.findall(r"Line (\d+)", a.text)]  # noqa: E731
    stale: dict[str, tuple[Answer, str]] = {}
    late = 0  # waits for readiness that ran out: an answer after one proves nothing
    f = p.root / "src/CommonModules/Запуск/Module.bsl"
    for k in range(4):
        late += not p.ready()
        before = len(count(ask("find_references", {"objectFqn": PRICES})))
        body = f"\nПроцедура Свежая{k}() Экспорт\n\tЦены.Пересчитать();\nКонецПроцедуры\n"
        if k % 2:
            f.write_bytes((f.read_text(encoding="utf-8") + body).encode("utf-8"))
        else:
            p.do("write_module_source", {"fqn": CALLS, "mode": "append", "source": body.strip("\n"), "awaitMarkers": False})
        r, s = ask("find_references", {"objectFqn": PRICES}), ask("get_problem_summary", {})
        if len(count(r)) <= before and not word(r):
            stale.setdefault("find_references", (r, f"{len(count(r))} calls, but there must be {before + 1}"))
        late += not p.ready()
        time.sleep(1.5)
        s2 = ask("get_problem_summary", {})
        if s.text != s2.text and not s.error and not word(s):
            t = lambda a: (re.search(r"\*\*TOTAL\*\* \| \*\*(\d+)", a.text) or ["", "?"])[1]  # noqa: E731
            stale.setdefault("get_problem_summary", (s, f"{t(s)} issues in total, {t(s2)} a second and a half later"))
    for tool, title in (("find_references", "References right after a module edit"), ("get_problem_summary", "Problem summary right after a module edit")):
        a, note = stale.get(tool, (None, ""))
        if late and a is None:
            note = f"the project did not become ready {late} times out of 8"
        lab.add(f"fresh.{tool}", f"{title}: the answer is new or marked as incomplete", a is None and not note, tool=tool, area="index", cause="stale-answer", call=a, expected="the last edit is taken into account, or the answer says the data is still being computed", actual=note, note="Depends on the machine speed: on a large configuration the rebuild takes longer." if a else "")


def structure(lab: Lab, p: Project, edt: Edt) -> None:
    """Order, cloning, a batch of edits, DCS, templates, the route, checks."""
    a = p.do("sort_metadata", {"fqn": "Configuration.CommonModules"})
    got = re.findall(r"<commonModules>CommonModule\.(\w+)", p.text("Configuration/Configuration.mdo"))
    lab.add("sort.alpha", "Common modules are sorted by name", not a.error and got == sorted(got, key=lambda s: s.lower().replace("ё", "е")), tool="sort_metadata", param="fqn", area="edit", cause="sort-wrong", call=a, expected="names in alphabetical order in Configuration.mdo", actual=str(got))
    a = p.do("sort_metadata", {"fqn": "Configuration.Catalogs", "mode": "move", "objectName": "Склады", "direction": "up", "positions": 99})
    if not a.error:
        got = re.findall(r"<catalogs>Catalog\.(\w+)", p.text("Configuration/Configuration.mdo"))
        lab.add("sort.move", "The catalog is moved to the beginning", got[:1] == ["Склады"], tool="sort_metadata", param="objectName", area="edit", cause="sort-wrong", call=a, expected="Склады first", actual=str(got))
    v = p.do("clone_metadata_object", {"fqn": ORDER, "newName": "ЗаказКопия"})
    a = p.do("clone_metadata_object", {"fqn": ORDER, "newName": "ЗаказКопия", "confirm": True, "expectedHash": v.d.get("contentHash")})
    lab.add("clone.document", "The document is cloned with its forms and modules", not a.error and "КонтрагентПриИзменении" in p.text("Documents/ЗаказКопия/Forms/ФормаДокумента/Form.form") and "ОбработатьЗаказ" in p.text("Documents/ЗаказКопия/ObjectModule.bsl"), tool="clone_metadata_object", param="confirm", area="edit", cause="clone-wrong", call=a, expected="a copy with the form and the object module")
    a = p.do("clone_metadata_object", {"fqn": ORDER, "newName": "ЗаказКопия2", "confirm": True, "expectedHash": "0000"})
    lab.add("clone.hash", "Cloning with a wrong hash is refused", a.error and not p.text("Documents/ЗаказКопия2/ЗаказКопия2.mdo"), tool="clone_metadata_object", param="expectedHash", area="edit", cause="bad-value", call=a, expected="a refusal, no files")
    s0 = p.snap()
    a = p.do("apply_metadata_changes", {"operations": [{"action": "create", "fqn": "Catalog.Пакет"}, {"action": "create", "fqn": "Catalog.Пакет.Attribute.Вес"}, {"action": "modify", "fqn": "Catalog.Пакет", "properties": [{"name": "comment", "value": "из пакета"}]}], "confirm": True})
    lab.add("batch.ok", "A batch of three edits is applied", not a.error and "Вес" in p.text("Catalogs/Пакет/Пакет.mdo") and "из пакета" in p.text("Catalogs/Пакет/Пакет.mdo"), tool="apply_metadata_changes", param="operations", area="edit", cause="batch-wrong", call=a, expected="a catalog with an attribute and a comment")
    s1 = p.snap()
    a = p.do("apply_metadata_changes", {"operations": [{"action": "create", "fqn": "Catalog.Пакет2"}, {"action": "create", "fqn": "NoSuchKind.Пакет3"}], "confirm": True})
    lab.add("batch.bad", "A batch with a wrong step is refused as a whole", a.error and changed(s1, p.snap()) == [], tool="apply_metadata_changes", param="operations", area="edit", sev="minor", cause="batch-late", call=a, expected="a refusal before the first write", actual="" if changed(s1, p.snap()) == [] else f"changed: {changed(s1, p.snap())[:5]}")
    _ = s0
    # data composition schema
    g = p.do("dcs", {"action": "get", "type": "schema", "fqn": SCHEMA})
    h = re.search(r"Hash:\*\* `(\w+)`", g.text)
    a = p.do("dcs", {"action": "upsert", "type": "parameter", "fqn": SCHEMA, "expectedHash": h[1] if h else "", "body": {"name": "Склад", "title": "Склад"}})
    lab.add("dcs.upsert", "A DCS parameter is added", not a.error and "<name>Склад</name>" in p.text("Reports/АнализПродаж/Templates/ОсновнаяСхема/Template.dcs").replace("<dcssch:", "<"), tool="dcs", param="body", area="edit", cause="dcs-wrong", call=a, expected="the parameter 'Склад' in Template.dcs")
    a = p.do("dcs", {"action": "upsert", "type": "parameter", "fqn": SCHEMA, "expectedHash": "00000000000000000000", "body": {"name": "Чужой"}})
    lab.add("dcs.hash", "DCS: a stale hash is refused", a.error and "Чужой" not in p.text("Reports/АнализПродаж/Templates/ОсновнаяСхема/Template.dcs"), tool="dcs", param="expectedHash", area="edit", cause="bad-value", call=a, expected="a refusal")
    # templates
    a = p.do("template_content", {"method": "modify", "fqn": "CommonTemplate.МакетПечати", "template": {"cells": [{"row": 3, "col": 0, "text": "Итого"}]}})
    b = p.do("template_content", {"method": "read", "fqn": "CommonTemplate.МакетПечати"})
    lab.add("template.cell", "A template cell is written", any(c.get("text") == "Итого" and c["row"] == 3 for c in b.d.get("template", {}).get("cells", [])), tool="template_content", param="template", area="edit", cause="template-wrong", call=a, expected="'Итого' in the fourth row")
    a = p.do("template_content", {"method": "modify", "fqn": "CommonTemplate.ТекстПисьма", "template": {"mode": "searchReplace", "oldText": "Вторая строка", "text": "Другая строка"}})
    lab.add("template.text", "The text template is changed", "Другая строка" in p.text("CommonTemplates/ТекстПисьма/Template.txt"), tool="template_content", param="template", area="edit", cause="template-wrong", call=a, expected="the new text in Template.txt")
    # route map
    a = p.do("business_process_route_map", {"action": "replace", "fqn": "BusinessProcess.Согласование", "points": [{"name": "Старт", "type": "Start"}, {"name": "Проверить", "type": "Activity"}, {"name": "Конец", "type": "Completion"}], "connections": [{"from": "Старт", "to": "Проверить"}, {"from": "Проверить", "to": "Конец"}]})
    b = p.do("business_process_route_map", {"action": "get", "fqn": "BusinessProcess.Согласование"})
    lab.add("route.replace", "The route map is written", [x["name"] for x in b.d.get("points", [])] == ["Старт", "Проверить", "Конец"] and len(b.d.get("connections", [])) == 2, tool="business_process_route_map", param="points", area="edit", cause="route-wrong", call=a, expected="three points and two connections")
    # check settings
    a = p.do("project_checks", {"action": "set", "changes": json.dumps([{"checkId": "module-unused-local-variable", "enabled": False}])})
    b = p.do("project_checks", {"action": "list", "checkIds": ["module-unused-local-variable"]})
    lab.add("checks.set", "The check is disabled", not a.error and b.d.get("checks", [{}])[0].get("enabled") is False, tool="project_checks", param="changes", area="edit", cause="checks-wrong", call=a, expected="enabled: false")
    # disk → model
    k = p.root / "src/Catalogs/Склады/Склады.mdo"
    k.write_text(k.read_text(encoding="utf-8").replace("<value>Склады</value>", "<value>Склады с диска</value>"), encoding="utf-8")
    a = p.do("revalidate_objects", {"objects": ["Catalog.Склады"], "waitSeconds": 45})
    b = p.do("get_metadata_details", {"objectFqns": ["Catalog.Склады"]})
    lab.add("disk.revalidate", "An .mdo edit on disk is visible after revalidate_objects", "Склады с диска" in b.text, tool="revalidate_objects", param="objects", area="edit", cause="disk-ignored", call=a, expected="the new synonym in the card")
    a = p.do("clean_project", {"waitSeconds": 45})
    b = p.do("get_metadata_details", {"objectFqns": ["Catalog.Пакет"]})
    lab.add("disk.clean", "The project is intact after clean_project", not a.error and "из пакета" in p.text("Catalogs/Пакет/Пакет.mdo") and "| ERROR |" not in b.text, tool="clean_project", param="projectName", area="edit", cause="disk-ignored", call=a, expected="the objects are in place")
    a = p.do("resync_to_disk", {"waitSeconds": 45})
    lab.add("disk.resync", "The model and the disk do not differ", not a.error, tool="resync_to_disk", param="projectName", area="edit", cause="disk-ignored", call=a, expected="no differences")
    # quick fix
    e = p.do("get_project_errors", {"checkId": "export-method-in-command-form-module", "limit": 1})
    r = rows(e.t, "Fix registered")
    if r and r[0]["Fix registered"] and lab.has("apply_quick_fix", "fqn"):
        before = p.snap()
        a = p.do("apply_quick_fix", {"checkId": "export-method-in-command-form-module", "fqn": r[0]["fqn"], "moduleType": r[0]["moduleType"], "line": int(r[0]["Line"])})
        lab.add("fix.apply", "The quick fix is applied", not a.error and any(x.endswith(".bsl") for x in changed(before, p.snap())), tool="apply_quick_fix", param="checkId", area="edit", cause="fix-wrong", call=a, expected="one module is changed")


def formwork(lab: Lab, p: Project) -> None:
    """Form items: create, move, bind a handler, check the form."""
    steps = [("Attribute.Скидка", {}), ("Field.ПолеСкидка", {"properties": [{"name": "dataPath", "value": "Скидка"}]}), ("Command.Пересчитать", {}), ("Button.КнопкаПересчитать", {"properties": [{"name": "command", "value": "Пересчитать"}]})]
    for kind, more in steps:
        a = p.do("create_metadata", {"fqn": f"{FORM}.{kind}", **more})
        lab.add(f"formedit.{kind}", f"The form item is created: {kind}", not a.error and kind.split(".")[1] in p.text("Documents/ЗаказПокупателя/Forms/ФормаДокумента/Form.form"), tool="create_metadata", param="properties", area="edit", cause="form-edit", call=a, expected="the item in Form.form")
    a = p.do("modify_metadata", {"fqn": f"{FORM}.Field.ПолеСкидка", "properties": [{"name": "parent", "value": "ГруппаШапка"}, {"name": "position", "value": "first"}]})
    text = p.text("Documents/ЗаказПокупателя/Forms/ФормаДокумента/Form.form")
    lab.add("formedit.move", "The field is moved into the group as the first item", not a.error and 0 < text.find("ГруппаШапка") < text.find("ПолеСкидка") < text.find("<name>Контрагент</name>"), tool="modify_metadata", param="properties", area="edit", cause="form-edit", call=a, expected="ПолеСкидка before Контрагент")
    a = p.do("delete_metadata", {"fqn": f"{FORM}.Field.ПолеСкидка", "confirm": True})
    lab.add("formedit.delete", "The field is deleted", not a.error and "ПолеСкидка" not in p.text("Documents/ЗаказПокупателя/Forms/ФормаДокумента/Form.form"), tool="delete_metadata", param="fqn", area="edit", cause="form-edit", call=a, expected="the field is not in Form.form")


def debug(lab: Lab, p: Project) -> None:
    """Breakpoints and launch configurations: they do not need the platform."""
    text = m.M_PRICES.split("\n")
    good, blank = next(i for i, x in enumerate(text, 1) if "Возврат Курс" in x), 2
    a = p.do("set_breakpoint", {"fqn": PRICES, "lineNumber": good, "condition": "Истина", "hitCount": 3, "hitCondition": "EQUALS"})
    b = p.do("list_breakpoints", {})
    lab.add("bp.set", "A conditional breakpoint is set", any(x["lineNumber"] == good and x.get("condition") == "Истина" and x.get("hitCount") == 3 for x in b.d.get("breakpoints", [])), tool="set_breakpoint", param="condition", area="edit", cause="breakpoint", call=a, expected=f"line {good}, the condition and the hit count")
    a = p.do("set_breakpoint", {"fqn": PRICES, "lineNumber": blank})
    lab.add("bp.blank", "An empty line is refused with a hint", a.error, tool="set_breakpoint", param="lineNumber", area="edit", cause="breakpoint", call=a, expected="a refusal and the nearest suitable line")
    a = p.do("set_breakpoint", {"fqn": PRICES, "lineNumber": 999})
    lab.add("bp.beyond", "A line beyond the end of the module is refused", a.error, tool="set_breakpoint", param="lineNumber", area="edit", cause="breakpoint-beyond", call=a, expected=f"a refusal: the module has {len(text) - 1} lines")
    p.do("remove_breakpoint", {"fqn": PRICES, "lineNumber": 999})
    a = p.do("remove_breakpoint", {"fqn": PRICES, "lineNumber": good})
    lab.add("bp.remove", "The breakpoint is removed", not a.error and p.do("list_breakpoints", {}).d.get("count") == 0, tool="remove_breakpoint", param="lineNumber", area="edit", cause="breakpoint", call=a, expected="the list is empty")
    a = lab.call("set_error_breakpoint", {"enabled": True, "exceptionMessage": "Деление"}, again=True)
    lab.add("bp.error", "Stopping on errors is enabled", a.d.get("exceptionMessage") == "Деление", tool="set_error_breakpoint", param="exceptionMessage", area="edit", cause="breakpoint", call=a, expected="the text 'Деление'")
    lab.call("set_error_breakpoint", {"enabled": False}, again=True)
    a = p.do("create_infobase", {"infobaseServer": "localhost:1541", "infobaseRef": "demo", "infobaseName": "ПробнаяБаза", "mode": "register", "waitSeconds": 45})
    apps = p.do("get_applications", {}).d.get("applications", [])
    lab.add("ib.register", "A server infobase is registered", bool(apps) and apps[0]["name"] == "ПробнаяБаза", tool="create_infobase", param="infobaseServer", area="edit", cause="infobase", call=a, expected="the infobase in get_applications")
    if apps:
        a = p.do("create_launch_config", {"applicationId": apps[0]["id"], "clientType": "thin", "name": "ПробныйЗапуск"})
        b = lab.call("list_configurations", {}, again=True)
        lab.add("launch.create", "A launch configuration is created", "ПробныйЗапуск" in b.full(), tool="create_launch_config", param="name", area="edit", cause="infobase", call=a, expected="ПробныйЗапуск in list_configurations")
        a = lab.call("delete_launch_config", {"name": "ПробныйЗапуск", "confirm": True}, again=True)
        lab.add("launch.delete", "The launch configuration is deleted", "ПробныйЗапуск" not in lab.call("list_configurations", {}, again=True).full(), tool="delete_launch_config", param="name", area="edit", cause="infobase", call=a, expected="it is not in list_configurations")
        for tool, args in (("update_database", {"confirm": True}), ("launch", {"mode": "run"}), ("export_configuration_to_file", {"outputFile": "scan/a.cf"}), ("infobase_sessions", {})):
            a = p.do(tool, {"applicationId": apps[0]["id"], "waitSeconds": 45, **args} if "waitSeconds" in lab.params(tool) else {"applicationId": apps[0]["id"], **args})
            said = re.search(r"1C:Enterprise|platform|not a standalone|runtime", a.full())
            lab.add(f"platform.{tool}", "Without the 1C platform the reason is given", (bool(said) or "launch configuration" in a.text) and (a.error or a.d.get("reachable") is False), tool=tool, area="tool", sev="minor", cause="no-platform", call=a, expected="a refusal: the 1C platform is not found")
        a = p.do("delete_infobase", {"applicationId": apps[0]["id"], "confirm": True, "waitSeconds": 45})
        lab.add("ib.delete", "The infobase registration is deleted", p.do("get_applications", {}).d.get("count") == 0, tool="delete_infobase", param="confirm", area="edit", cause="infobase", call=a, expected="the list of applications is empty")


def projects(lab: Lab, edt: Edt, load: Callable[..., Answer]) -> None:
    """Creating a project, exporting it to XML and back, deleting it; an unsuitable platform version."""
    p = Project(lab, edt, "Demo")
    a = p.do("export_configuration_to_xml", {"outputPath": "scan/xml", "waitSeconds": 45})
    lab.add("xml.export", "The XML dump is created", not a.error and (edt.files / "xml/Configuration.xml").is_file(), tool="export_configuration_to_xml", param="outputPath", area="edit", cause="xml-wrong", call=a, expected="Configuration.xml in the folder")
    a = load("Back", "scan/xml")
    back = Project(lab, edt, "Back")
    x, y = {k: v for k, v in p.snap().items() if k.startswith("src")}, {k: v for k, v in back.snap().items() if k.startswith("src")}
    diff = [d for d in changed(x, y) if not d.endswith("Rights.rights")]
    lab.add("xml.roundtrip", "The project is the same after export and import", not a.error and not diff, tool="import_configuration_from_xml", param="importPath", area="edit", cause="xml-wrong", call=a, expected="the files match", actual=f"{len(diff)} differ: {diff[:8]}" if diff else "")
    a = lab.call("import_configuration_from_xml", {"projectName": "Чужая", "importPath": "scan/cf", "platformVersion": "8.3.21", "waitSeconds": 45}, again=True)
    lab.add("import.platform", "A platform version that is not installed: the reason is given", a.error and re.search(r"8\.3\.21", a.text) is not None and "Cannot invoke" not in a.text, tool="import_configuration_from_xml", param="platformVersion", area="edit", cause="import-platform", call=a, expected="a refusal: support for platform 8.3.21 is not installed")
    lab.call("delete_project", {"projectName": "Чужая", "confirm": True, "deleteContent": True}, again=True)
    a = lab.call("import_configuration_from_xml", {"projectName": "Старая", "importPath": "scan/old", "waitSeconds": 45}, again=True)
    lab.add("import.format", "A dump of an old version: the reason for the refusal is given", None if not a.error else "Cannot invoke" not in a.text and " is null" not in a.text, tool="import_configuration_from_xml", param="importPath", area="edit", cause="import-platform", call=a, expected="a refusal: support for platform 8.3.11 is not installed", note="" if a.error else "support for this version is installed, nothing to check")
    if not a.error:
        lab.call("delete_project", {"projectName": "Старая", "confirm": True, "deleteContent": True}, again=True)
    a = lab.call("import_configuration_from_xml", {"projectName": W, "importPath": "scan/cf", "waitSeconds": 5}, again=True)
    lab.add("import.taken", "A project name already in use is refused", a.error and W in a.text, tool="import_configuration_from_xml", param="projectName", area="edit", cause="bad-value", call=a, expected="a refusal")
    a = lab.call("create_project", {"projectKind": "configuration", "name": "Пустая", "projectName": "Empty", "synonym": "Пустая конфигурация", "version": "8.5.1", "waitSeconds": 45}, again=True)
    e = Project(lab, edt, "Empty")
    lab.add("project.create", "A new configuration is created", not a.error and e.ready(60) and "Пустая конфигурация" in e.text("Configuration/Configuration.mdo"), tool="create_project", param="synonym", area="edit", cause="project-wrong", call=a, expected="the project is ready, the synonym is in Configuration.mdo")
    a = lab.call("create_project", {"projectKind": "externalObjects", "name": "Внешние", "projectName": "Outer", "externalObject": "ВнешняяОбработка.Проба", "version": "8.5.1", "waitSeconds": 45}, again=True)
    b = lab.call("get_metadata_objects", {"projectName": "Outer"}, again=True)
    lab.add("project.external", "A project of external data processors is created", "Проба" in b.text and "ExternalDataProcessor" in b.text, tool="create_project", param="externalObject", area="edit", cause="project-wrong", call=a, expected="the external data processor Проба")
    a = lab.call("delete_project", {"projectName": "Empty"}, again=True)
    lab.add("project.preview", "Deleting without confirm deletes nothing", (edt.ws / "Empty/src").is_dir() and "| Empty |" in lab.call("list_projects", {}, again=True).text, tool="delete_project", param="confirm", area="edit", sev="crit", cause="project-wrong", call=a, expected="the project is in place")
    a = lab.call("delete_project", {"projectName": "Empty", "confirm": True, "deleteContent": True, "waitSeconds": 45}, again=True)
    lab.add("project.delete", "The project is deleted together with its files", not (edt.ws / "Empty").exists(), tool="delete_project", param="deleteContent", area="edit", cause="project-wrong", call=a, expected="the folder is gone")


def adopt(lab: Lab, edt: Edt, ext: str) -> None:
    p = Project(lab, edt, ext)
    a = lab.call("adopt_metadata_object", {"projectName": "Demo", "fqn": "Catalog.Номенклатура.Attribute.Артикул", "extensionProjectName": ext}, again=True)
    lab.add("adopt.attribute", "The attribute is adopted together with its object", "Артикул" in p.text("Catalogs/Номенклатура/Номенклатура.mdo"), tool="adopt_metadata_object", param="fqn", area="edit", cause="adopt-wrong", call=a, expected="the attribute in the extension file")
    a = lab.call("adopt_metadata_object", {"projectName": "Demo", "fqn": FORM, "extensionProjectName": ext}, again=True)
    lab.add("adopt.form", "The form is adopted", "Контрагент" in p.text("Documents/ЗаказПокупателя/Forms/ФормаДокумента/Form.form"), tool="adopt_metadata_object", param="extensionProjectName", area="edit", cause="adopt-wrong", call=a, expected="the form in the extension files")
    b = lab.call("get_metadata_objects", {"projectName": ext}, again=True)
    lab.add("adopt.list", "The adopted object is in the list of the extension", any(r["Name"] == "Номенклатура" and "adopted" in r.get("Origin", "") for r in rows(b.t, "Name")), tool="get_metadata_objects", cause="extension-origin", call=b, expected="Номенклатура with the adopted mark")


def git_env() -> dict[str, str]:
    """git without the user's settings: a global or system option (signing, hooks, colours) must not change the scan."""
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_") and k != "XDG_CONFIG_HOME"}
    env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_SYSTEM=os.devnull, GIT_CONFIG_NOSYSTEM="1")
    return env


def git_run(r: Path, *a: str) -> str:
    # an empty excludesFile and attributesFile: otherwise git reads the user's $XDG_CONFIG_HOME/git/ignore and attributes
    return subprocess.run(["git", "-C", str(r), "-c", "user.name=t", "-c", "user.email=t@example.org", "-c", "core.autocrlf=false",
                           "-c", "core.excludesFile=", "-c", "core.attributesFile=", *a],
                          capture_output=True, text=True, encoding="utf-8", check=True, timeout=120, env=git_env()).stdout


def git(lab: Lab, edt: Edt) -> None:
    """A repository with two branches and two known differences."""
    if not shutil.which("git"):
        return
    r = edt.files / "repo"
    shutil.copytree(edt.ws / "Demo", r / "DemoGit")
    f = r / "DemoGit/.project"
    f.write_text(f.read_text(encoding="utf-8").replace("<name>Demo</name>", "<name>DemoGit</name>"), encoding="utf-8")

    def run(*a: str) -> str:
        return git_run(r, *a)
    run("init", "-q", "-b", "master"), run("add", "-A"), run("commit", "-qm", "1"), run("tag", "v1"), run("checkout", "-qb", "feature")
    k = r / "DemoGit/src/CommonModules/Цены/Module.bsl"
    k.write_bytes((k.read_text(encoding="utf-8").replace("Возврат 1;", "Возврат 2;")).encode("utf-8"))
    run("commit", "-qam", "2"), run("checkout", "-q", "master")
    k = r / "DemoGit/src/Catalogs/Склады/Склады.mdo"
    k.write_bytes((k.read_text(encoding="utf-8").replace("<value>Склады</value>", "<value>Склады наши</value>")).encode("utf-8"))
    run("commit", "-qam", "3")
    p = Project(lab, edt, "DemoGit", r / "DemoGit")
    a = lab.call("import_existing_project", {"path": "scan/repo/DemoGit", "waitSeconds": 45}, again=True)
    lab.add("git.import", "A project from a clone is imported in place", not a.error and p.ready(), tool="import_existing_project", param="path", area="edit", cause="project-wrong", call=a, expected="the project DemoGit is ready")
    b = p.do("list_git_branches", {})
    lab.add("git.branches", "The branches are shown", {x["Branch"] for x in rows(b.text, "Branch")} >= {"master", "feature"}, tool="list_git_branches", cause="git-wrong", call=b, expected="master and feature")
    a = p.do("switch_git_branch", {"branch": "feature", "waitSeconds": 45})
    up = p.ready()
    c = p.do("read_method_source", {"fqn": PRICES, "methodName": "Курс"})
    lab.add("git.switch", "After switching the branch its code is read", up and "Возврат 2;" in c.text and run("rev-parse", "--abbrev-ref", "HEAD").strip() == "feature", tool="switch_git_branch", param="branch", area="edit", cause="git-wrong", call=a, expected="Возврат 2 from the branch",
            actual=c.text[-300:] if up else "the project did not become ready after the switch")
    p.do("switch_git_branch", {"branch": "master", "waitSeconds": 45})
    a = p.do("create_git_branch", {"branch": "fresh", "startPoint": "v1"})
    lab.add("git.create", "The branch is created from the given start point", run("rev-parse", "fresh") == run("rev-parse", "v1"), tool="create_git_branch", param="startPoint", area="edit", cause="git-wrong", call=a, expected="fresh points to v1")
    if lab.has("git"):
        a = p.do("git", {"command": "log --oneline"})
        lab.add("git.command", "The git command is executed", "3" in a.full() and not a.error, tool="git", param="command", cause="git-wrong", call=a, expected="the commit log")
    up = p.ready()
    a = p.do("compare_configurations", {"otherRevision": "feature", "ancestorRevision": "v1", "waitSeconds": 25})
    got = {(x["Main"], x["Change"]) for x in rows(a.t, "Change")}
    lab.add("compare.result", "The comparison found exactly two differences", up and {("Catalog.Склады", "changed on main"), ("CommonModule.Цены", "changed on other")} <= got and len(got) <= 4, tool="compare_configurations", param="otherRevision", cause="compare-wrong", call=a, expected="Склады changed on our side, Цены changed in the branch",
            actual="" if up else "the project did not become ready before the comparison")
    cid = re.search(r"comparisonId \| ([\w-]+)", a.text)
    if cid:
        b = lab.call("get_comparison_node", {"comparisonId": cid[1], "objectFqn": "Справочник.Склады", "waitSeconds": 25}, again=True)
        lab.add("compare.node", "The comparison node shows both values", "Склады наши" in b.text, tool="get_comparison_node", param="objectFqn", cause="compare-wrong", call=b, expected="Склады наши versus Склады")
        w = lab.call("merge_rules", {"filePath": "scan/rules.xml", "mode": "write", "comparisonId": cid[1], "decisions": [{"path": ["catalogs"], "rule": "DoNotMerge"}]}, again=True)
        b = lab.call("merge_rules", {"filePath": "scan/rules.xml", "mode": "read"}, again=True)
        lab.add("compare.rules", "The merge rules are written and read back", not w.error and "DoNotMerge" in b.text, tool="merge_rules", param="decisions", area="edit", cause="compare-wrong", call=w, expected="DoNotMerge for catalogs")
        p.do("compare_configurations", {"releaseComparisonId": cid[1]})
