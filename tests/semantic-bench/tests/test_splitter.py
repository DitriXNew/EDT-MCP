import pytest

from bench.splitter import words_of


@pytest.mark.parametrize("identifier, expected", [
    ("GCPизGTIN", "GCP из GTIN"),
    ("XDTOизСтруктуры", "XDTO из Структуры"),
    ("GTINпоТаблице", "GTIN по Таблице"),
    ("JSONилиXML", "JSON или XML"),
    ("НДСПоСтавке", "НДС По Ставке"),
    ("HTTPЗапрос", "HTTP Запрос"),
    ("СтрокаJSONВXML2", "Строка JSON В XML 2"),
    ("ОбщегоНазначения.ЗначениеРеквизитаОбъекта", "Общего Назначения Значение Реквизита Объекта"),
    ("xmlфайл", "xml файл"),
    ("HTTPRequest", "HTTP Request"),
])
def test_split(identifier, expected):
    assert words_of(identifier) == expected


def test_legacy_rule_for_old_caches():
    assert words_of("GCPизGTIN", legacy=True) == "GC P из GTIN"
