import pytest

from bench.extract import extract_module, parse_comment

PATH = "CommonModules/Модуль/Module.bsl"


def extract(text, bodies=False):
    return extract_module(text, PATH, "common", "Russian", bodies)


def by_name(docs):
    return {d["name"]: d for d in docs}


def test_string_with_paren_in_parameters():
    docs = by_name(extract('Функция Ф(Знач Разделитель = ")",\n\tБ = "а""б(") Экспорт\n\tВозврат 1;\nКонецФункции\n'
                           'Функция Г(Знач Р = "(") Экспорт\n\tВозврат 1;\nКонецФункции\n'))
    assert docs["Ф"]["exported"]
    assert docs["Ф"]["signature"] == 'Функция Ф(Знач Разделитель = ")", Б = "а""б(") Экспорт'
    assert docs["Ф"]["end_line"] == 4
    assert docs["Г"]["exported"]
    assert docs["Г"]["signature"] == 'Функция Г(Знач Р = "(") Экспорт'


def test_export_after_multiline_signature():
    docs = by_name(extract(
        "Procedure P(A,\n\tB = Undefined, // a comment with ( and Export\n\tC = \"x)\") Export\nEndProcedure\n"
        "Procedure Q(A)\nExport\nEndProcedure\n"))
    assert docs["P"]["exported"]
    assert docs["P"]["signature"] == 'Procedure P(A, B = Undefined, C = "x)") Export'
    assert docs["Q"]["exported"]
    assert docs["Q"]["signature"] == "Procedure Q(A) Export"


def test_trailing_comment_with_export_is_not_export():
    docs = by_name(extract("Процедура А() // Экспорт\nКонецПроцедуры\nПроцедура Б(П) // ) Экспорт\nКонецПроцедуры\n"))
    assert not docs["А"]["exported"]
    assert not docs["Б"]["exported"]
    assert docs["А"]["signature"] == "Процедура А()"


def test_inline_terminator():
    text = ("Процедура А()\n\tЕсли Истина Тогда\n\tКонецЕсли;КонецПроцедуры\n"
            "Функция Б() Экспорт\n\tСообщить(\"КонецФункции\"); // КонецФункции\n\tВозврат 1;КонецФункции\n"
            "Процедура В() Экспорт КонецПроцедуры\n")
    docs = by_name(extract(text))
    assert set(docs) == {"А", "Б", "В"}
    assert docs["А"]["end_line"] == 3
    assert docs["Б"]["end_line"] == 6
    assert docs["В"]["end_line"] == 7


def test_terminator_matches_declaration_kind():
    docs = extract("Функция Ф()\n\tКонецПроцедуры = 1;\nКонецФункции\nПроцедура П()\nКонецПроцедуры\n")
    assert [(d["name"], d["end_line"]) for d in docs] == [("Ф", 3), ("П", 5)]


def test_english_and_case_insensitive_keywords():
    docs = by_name(extract("PROCEDURE A() EXPORT\nendprocedure\nasync function B() export\nENDFUNCTION\n"
                           "Асинх Функция В() экспорт\nконецфункции\n"))
    assert all(d["exported"] for d in docs.values())
    assert [docs[n]["end_line"] for n in ("A", "B", "В")] == [2, 4, 6]


def test_multiline_string_hides_terminators_and_comments():
    text = ("Процедура П() Экспорт\n\tТекст = \"ВЫБРАТЬ\n\t|\t// не комментарий КонецПроцедуры\n"
            "\t// a comment line between continuation lines\n\t|ИЗ Т\";\nКонецПроцедуры\n")
    docs = extract(text)
    assert len(docs) == 1
    assert docs[0]["end_line"] == 6


def test_body_starts_after_declaration():
    text = "Функция Ф(А,\n\tБ) Экспорт Перем В;\n\tВозврат А;\nКонецФункции\nФункция Г() Экспорт Возврат 1; КонецФункции\n"
    docs = extract_module(text, PATH, "common", "Russian", True)
    bodies = {d["name"]: d["_body"] for d in docs}
    assert bodies["Ф"] == " Перем В;\n\tВозврат А;\n"
    assert bodies["Г"] == " Возврат 1; "


def test_unclosed_parameter_list_fails_loudly():
    with pytest.raises(ValueError, match="never closed"):
        extract("Процедура П(А,\n" + "\tБ,\n" * 100)


def test_inline_section_header_keeps_content():
    sections = parse_comment([" Описание.", "", " Параметры:", "  А - Строка - описание.", "",
                              " Возвращаемое значение: см. ХранилищеСертификатов.Получить", "",
                              " Returns: Boolean"])
    assert sections["description"] == "Описание."
    assert sections["parameters"] == "А - Строка - описание."
    assert sections["returns"] == "см. ХранилищеСертификатов.Получить\nBoolean"


def test_inline_return_value_in_module():
    text = ("// Возвращает сертификаты.\n//\n// Параметры: Отбор - Структура\n//\n"
            "// Возвращаемое значение: см. ХранилищеСертификатов.Получить\n//\nФункция Ф(Отбор) Экспорт\nКонецФункции\n")
    d = extract(text)[0]
    assert d["description"] == "Возвращает сертификаты."
    assert d["parameters"] == "Отбор - Структура"
    assert d["returns"] == "см. ХранилищеСертификатов.Получить"


def test_region_nesting():
    text = ("#Область ПрограммныйИнтерфейс\n#Область Вложенная\nПроцедура А() Экспорт\nКонецПроцедуры\n"
            "#КонецОбласти\nПроцедура Б() Экспорт\nКонецПроцедуры\n#КонецОбласти\n"
            "#Region Internal\nProcedure C() Export\nEndProcedure\n#EndRegion\n"
            "Процедура В() Экспорт\nКонецПроцедуры\nПроцедура Г()\nКонецПроцедуры\n")
    docs = by_name(extract(text))
    assert docs["А"]["regions"] == ["ПрограммныйИнтерфейс", "Вложенная"]
    assert docs["А"]["visibility"] == "publicApi"
    assert docs["Б"]["regions"] == ["ПрограммныйИнтерфейс"]
    assert docs["C"]["visibility"] == "internalApi"
    assert docs["В"]["regions"] == [] and docs["В"]["visibility"] == "exported"
    assert docs["Г"]["visibility"] == "private"
