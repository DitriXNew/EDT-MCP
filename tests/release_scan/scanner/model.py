"""The reference 1C configuration: one model that produces both the XML dump and the answers of a fake infobase.

Everything the scanner checks is known in advance from this file. The names are made up.
"""

from __future__ import annotations

import hashlib
import json
import struct
import zlib
from typing import Any, NamedTuple


class Kind(NamedTuple):
    en: str      # XML tag and the English kind name
    folder: str  # dump folder
    ru: str      # the Russian kind name, as in a full name
    many: str    # metadata collection


KINDS = {k.en: k for k in (Kind(*x) for x in [
    ("Catalog", "Catalogs", "Справочник", "Справочники"), ("Document", "Documents", "Документ", "Документы"),
    ("Enum", "Enums", "Перечисление", "Перечисления"), ("Report", "Reports", "Отчет", "Отчеты"),
    ("DataProcessor", "DataProcessors", "Обработка", "Обработки"),
    ("InformationRegister", "InformationRegisters", "РегистрСведений", "РегистрыСведений"),
    ("AccumulationRegister", "AccumulationRegisters", "РегистрНакопления", "РегистрыНакопления"),
    ("AccountingRegister", "AccountingRegisters", "РегистрБухгалтерии", "РегистрыБухгалтерии"),
    ("CalculationRegister", "CalculationRegisters", "РегистрРасчета", "РегистрыРасчета"),
    ("ChartOfAccounts", "ChartsOfAccounts", "ПланСчетов", "ПланыСчетов"),
    ("ChartOfCharacteristicTypes", "ChartsOfCharacteristicTypes", "ПланВидовХарактеристик", "ПланыВидовХарактеристик"),
    ("ChartOfCalculationTypes", "ChartsOfCalculationTypes", "ПланВидовРасчета", "ПланыВидовРасчета"),
    ("ExchangePlan", "ExchangePlans", "ПланОбмена", "ПланыОбмена"),
    ("BusinessProcess", "BusinessProcesses", "БизнесПроцесс", "БизнесПроцессы"), ("Task", "Tasks", "Задача", "Задачи"),
    ("Constant", "Constants", "Константа", "Константы"), ("CommonModule", "CommonModules", "ОбщийМодуль", "ОбщиеМодули"),
    ("CommonForm", "CommonForms", "ОбщаяФорма", "ОбщиеФормы"), ("CommonCommand", "CommonCommands", "ОбщаяКоманда", "ОбщиеКоманды"),
    ("CommandGroup", "CommandGroups", "ГруппаКоманд", "ГруппыКоманд"), ("CommonTemplate", "CommonTemplates", "ОбщийМакет", "ОбщиеМакеты"),
    ("CommonPicture", "CommonPictures", "ОбщаяКартинка", "ОбщиеКартинки"), ("DefinedType", "DefinedTypes", "ОпределяемыйТип", "ОпределяемыеТипы"),
    ("HTTPService", "HTTPServices", "HTTPСервис", "HTTPСервисы"), ("WebService", "WebServices", "WebСервис", "WebСервисы"),
    ("XDTOPackage", "XDTOPackages", "ПакетXDTO", "ПакетыXDTO"), ("SessionParameter", "SessionParameters", "ПараметрСеанса", "ПараметрыСеанса"),
    ("ScheduledJob", "ScheduledJobs", "РегламентноеЗадание", "РегламентныеЗадания"), ("Role", "Roles", "Роль", "Роли"),
    ("FunctionalOption", "FunctionalOptions", "ФункциональнаяОпция", "ФункциональныеОпции"),
    ("FunctionalOptionsParameter", "FunctionalOptionsParameters", "ПараметрФункциональныхОпций", "ПараметрыФункциональныхОпций"),
    ("EventSubscription", "EventSubscriptions", "ПодпискаНаСобытие", "ПодпискиНаСобытия"),
    ("DocumentJournal", "DocumentJournals", "ЖурналДокументов", "ЖурналыДокументов"),
    ("SettingsStorage", "SettingsStorages", "ХранилищеНастроек", "ХранилищаНастроек"),
    ("Style", "Styles", "Стиль", "Стили"), ("StyleItem", "StyleItems", "ЭлементСтиля", "ЭлементыСтиля"),
    ("FilterCriterion", "FilterCriteria", "КритерийОтбора", "КритерииОтбора"), ("Sequence", "Sequences", "Последовательность", "Последовательности"),
    ("CommonAttribute", "CommonAttributes", "ОбщийРеквизит", "ОбщиеРеквизиты"),
    ("DocumentNumerator", "DocumentNumerators", "НумераторДокументов", "НумераторыДокументов"),
    ("WSReference", "WSReferences", "WSСсылка", "WSСсылки"), ("ExternalDataSource", "ExternalDataSources", "ВнешнийИсточникДанных", "ВнешниеИсточникиДанных"),
    ("Bot", "Bots", "Бот", "Боты"), ("IntegrationService", "IntegrationServices", "СервисИнтеграции", "СервисыИнтеграции"),
    ("Subsystem", "Subsystems", "Подсистема", "Подсистемы"), ("Language", "Languages", "Язык", "Языки"),
])}

NS = ('xmlns="http://v8.1c.ru/8.3/MDClasses" xmlns:app="http://v8.1c.ru/8.2/managed-application/core" '
      'xmlns:cfg="http://v8.1c.ru/8.1/data/enterprise/current-config" xmlns:v8="http://v8.1c.ru/8.1/data/core" '
      'xmlns:v8ui="http://v8.1c.ru/8.1/data/ui" xmlns:xr="http://v8.1c.ru/8.3/xcf/readable" '
      'xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" version="2.17"')
HEAD = '<?xml version="1.0" encoding="UTF-8"?>\n'


def uuid(seed: str) -> str:
    h = hashlib.md5(seed.encode("utf-8")).hexdigest()
    return f"{h[:8]}-{h[8:12]}-{h[12:16]}-{h[16:20]}-{h[20:]}"


def loc(tag: str, text: str, en: str = "") -> str:
    if not text:
        return f"<{tag}/>"
    more = f"<v8:item><v8:lang>en</v8:lang><v8:content>{en}</v8:content></v8:item>" if en else ""
    return f"<{tag}><v8:item><v8:lang>ru</v8:lang><v8:content>{text}</v8:content></v8:item>{more}</{tag}>"


STR = "xs:string"
NUM = "xs:decimal"
QUAL = {STR: "<v8:StringQualifiers><v8:Length>50</v8:Length><v8:AllowedLength>Variable</v8:AllowedLength></v8:StringQualifiers>",
        NUM: "<v8:NumberQualifiers><v8:Digits>15</v8:Digits><v8:FractionDigits>2</v8:FractionDigits><v8:AllowedSign>Any</v8:AllowedSign></v8:NumberQualifiers>",
        "xs:dateTime": "<v8:DateQualifiers><v8:DateFractions>DateTime</v8:DateFractions></v8:DateQualifiers>"}


def typ(types: str | list[str], tag: str = "Type") -> str:
    types = [types] if isinstance(types, str) else types
    body = "".join(f"<v8:TypeSet>{t[1:]}</v8:TypeSet>" if t.startswith("*") else f"<v8:Type>{t}</v8:Type>" for t in types)
    return f"<{tag}>{body}{''.join(QUAL.get(t, '') for t in types)}</{tag}>"


def child(tag: str, name: str, seed: str, props: str = "", kids: str = "", syn: str = "") -> str:
    return (f'<{tag} uuid="{uuid(seed + tag + name)}"><Properties><Name>{name}</Name>{loc("Synonym", syn or name)}<Comment/>{props}</Properties>'
            + (f"<ChildObjects>{kids}</ChildObjects>" if kids else "") + f"</{tag}>")


def items(tag: str, values: list[str], item: str = "xr:Item") -> str:
    return f"<{tag}>" + "".join(f'<{item} xsi:type="xr:MDObjectRef">{v}</{item}>' for v in values) + f"</{tag}>" if values else f"<{tag}/>"


class Obj:
    """A configuration object: the dump XML and the expected answers are built from it."""

    def __init__(self, kind: str, name: str, syn: str = "", **kw: Any):
        self.kind, self.name, self.syn = kind, name, syn or name
        self.attrs: list[tuple] = kw.get("attrs", [])       # (name, synonym, types)
        self.dims: list[tuple] = kw.get("dims", [])
        self.res: list[tuple] = kw.get("res", [])
        self.tabs: list[tuple] = kw.get("tabs", [])         # (name, [attributes])
        self.values: list[tuple] = kw.get("values", [])     # (name, synonym)
        self.types: list[str] = kw.get("types", [])
        self.forms: dict[str, str] = kw.get("forms", {})    # name → Form.xml
        self.templates: list[str] = kw.get("templates", [])
        self.commands: list[str] = kw.get("commands", [])
        self.modules: dict[str, str] = kw.get("modules", {})  # path inside the object folder → text
        self.props: str = kw.get("props", "")
        self.kids: str = kw.get("kids", "")                 # child nodes of special kinds
        self.extra: dict[str, str | bytes] = kw.get("extra", {})    # other files of the object

    @property
    def ru(self) -> str:
        return f"{KINDS[self.kind].ru}.{self.name}"

    @property
    def path(self) -> str:
        return f"{KINDS[self.kind].folder}/{self.name}"


# ─────────────────────────────── module texts ─────────────────────────────

M_ORDERS = '''// Рассчитывает сумму строки заказа покупателя.
Функция РассчитатьСумму(Цена, Количество) Экспорт
	Сумма = Цена * Количество;
	Возврат ОбщегоНазначения.ОкруглитьСумму(Сумма);
КонецФункции

Процедура ОбработатьЗаказ(Заказ, Отказ = Ложь) Экспорт
	Если Не ЗначениеЗаполнено(Заказ) Тогда
		ВызватьИсключение "Заказ не заполнен";
	КонецЕсли;
	Для Каждого Строка Из Заказ.Товары Цикл
		Строка.Сумма = РассчитатьСумму(Строка.Цена, Строка.Количество);
	КонецЦикла;
	Запрос = Новый Запрос;
	Запрос.Текст =
	"ВЫБРАТЬ
	|	Номенклатура.Ссылка КАК Ссылка
	|ИЗ
	|	Справочник.Номенклатура КАК Номенклатура
	|ГДЕ
	|	Номенклатура.Наименование = &МаркерТекстаЗапроса";
	Результат = Запрос.Выполнить();
КонецПроцедуры

Процедура ПередЗаписьюЗаказа(Источник, Отказ, РежимЗаписи, РежимПроведения) Экспорт
	ОбработатьЗаказ(Источник, Отказ);
КонецПроцедуры

Процедура ОтправитьВОбмен() Экспорт
	// TODO: добавить подпись
	Данные = Новый Структура;
	Данные.Вставить("Дата", 1);
	Данные.Вставить("Сумма", 2);
	ОбщегоНазначения.ПередатьДанные(Данные);
	// FIXME: повторная отправка
КонецПроцедуры
'''

M_COMMON = '''// Округляет сумму до копеек.
Функция ОкруглитьСумму(Значение) Экспорт
	Возврат Окр(Значение, 2);
КонецФункции

Функция ОбщийМодуль(Имя) Экспорт
	Возврат Вычислить(Имя);
КонецФункции

Процедура ПередатьДанные(Данные) Экспорт
	Для Каждого Пара Из Данные Цикл
		Попытка
			ОкруглитьСумму(Пара.Значение);
		Исключение
			ВызватьИсключение;
		КонецПопытки;
	КонецЦикла;
КонецПроцедуры

Процедура ПриЗаписиСправочника(Источник, Отказ) Экспорт
	Позиция = СтрНайти(Источник.Наименование, "маркер");
КонецПроцедуры
'''

M_PRICES = '''#Область ПрограммныйИнтерфейс

// Пересчитывает цены.
//
// Параметры:
//   ДатаПересчета - Дата - на какую дату
//
// Возвращаемое значение:
//   Число - сколько цен изменилось
//
Функция Пересчитать(ДатаПересчета = Неопределено) Экспорт
	Возврат Курс("USD");
КонецФункции

// Возвращает курс валюты.
Функция Курс(Знач Валюта) Экспорт
	Возврат 1;
КонецФункции

Процедура НикемНеВызывается() Экспорт
КонецПроцедуры

#КонецОбласти
'''
# Who calls Цены.Пересчитать and how. The method name tells which way it is called.
M_CALLS = '''Процедура Прямо() Экспорт
	Цены.Пересчитать();
КонецПроцедуры

Процедура ДваРаза() Экспорт
	Цены.Пересчитать();
	Цены.Пересчитать(ТекущаяДата());
КонецПроцедуры

Процедура ЧерезПеременную() Экспорт
	МодульЦен = ОбщегоНазначения.ОбщийМодуль("Цены");
	МодульЦен.Пересчитать();
КонецПроцедуры

Процедура ВСтрокеИКомментарии() Экспорт
	// Цены.Пересчитать();
	Текст = "Цены.Пересчитать();";
КонецПроцедуры

Процедура ДругимРегистром() Экспорт
	цены.ПЕРЕСЧИТАТЬ();
КонецПроцедуры

Процедура МенеджерСправочника() Экспорт
	Справочники.Договоры.Подобрать();
КонецПроцедуры

Процедура ОдноимённыйПараметр(Цены) Экспорт
	Цены.Пересчитать();
КонецПроцедуры
'''
M_LONG = "Процедура ЗаполнитьТаблицу(Таблица) Экспорт\n#Область Колонки\n" + "".join(f"\tТаблица.Колонка{i} = {i};\n" for i in range(1300)) + "#КонецОбласти\nКонецПроцедуры\n"

# Special cases of module parsing: Russian and English keywords, preprocessor, strings, comments, CRLF, BOM.
M_TRICKY = '''#Область Публичные

&НаСервере
Асинх Функция ВыбратьПоУмолчанию(Знач Параметр = "Процедура", Имя = Неопределено) Экспорт
	// Процедура ЛожнаяВКомментарии()
	Текст = "Процедура ЛожнаяВСтроке()
	|КонецПроцедуры
	|// это текст строки, а не комментарий";
	Ждать Подождать(Параметр);
	Возврат Текст;
КонецФункции

#Если Сервер Тогда

Procedure EnglishName(Param) Export
	Message("marker_english");
	If Param Then
		Return;
	EndIf;
EndProcedure

#КонецЕсли

Процедура БезПробелов(А,Б)Экспорт ПризнакОдин=А;ПризнакДва=Б;КонецПроцедуры

Процедура РазныеСтроки(А)
	ПризнакОдин = А;
#Если Клиент Тогда
	ПризнакТри = 1;
#Иначе
	ПризнакДва = 2;
#КонецЕсли
КонецПроцедуры

#КонецОбласти
'''


def marker(path: str) -> str:
    """A word unique to the module: it shows that the module got into the index under its own name."""
    return "Маркер" + uuid(path)[:8]


def plain(path: str, body: str = "") -> str:
    return f"// Модуль {path}\nПроцедура {marker(path)}() Экспорт\n\tСообщить(\"{path}\");\n{body}КонецПроцедуры\n"


# ─────────────────────────────── forms ───────────────────────────────────────

FORM_NS = ('xmlns="http://v8.1c.ru/8.3/xcf/logform" xmlns:v8="http://v8.1c.ru/8.1/data/core" xmlns:cfg="http://v8.1c.ru/8.1/data/enterprise/current-config" '
           'xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:app="http://v8.1c.ru/8.2/managed-application/core" version="2.17"')


def form(title: str = "", body: str = "", events: str = "", attributes: str = "", commands: str = "") -> str:
    return (HEAD + f"<Form {FORM_NS}>\n{loc('Title', title) if title else ''}"
            f"<AutoTitle>false</AutoTitle><AutoCommandBar name=\"ФормаКоманднаяПанель\" id=\"-1\"/>"
            f"{'<Events>' + events + '</Events>' if events else ''}<ChildItems>{body}</ChildItems>"
            f"<Attributes>{attributes}</Attributes>{'<Commands>' + commands + '</Commands>' if commands else ''}\n</Form>\n")


class FormBuilder:
    """Form items together with context menus and tooltips, the way Designer always dumps them."""

    def __init__(self) -> None:
        self.n = 0

    def new(self) -> int:
        self.n += 1
        return self.n

    def tip(self, name: str) -> str:
        return f'<ExtendedTooltip name="{name}РасширеннаяПодсказка" id="{self.new()}"/>'

    def menu(self, name: str) -> str:
        return f'<ContextMenu name="{name}КонтекстноеМеню" id="{self.new()}"/>'

    def field(self, tag: str, name: str, path: str, title: str = "", events: str = "") -> str:
        n = self.new()
        return (f'<{tag} name="{name}" id="{n}"><DataPath>{path}</DataPath>{loc("Title", title) if title else ""}{self.menu(name)}{self.tip(name)}'
                + (f"<Events>{events}</Events>" if events else "") + f"</{tag}>")

    def group(self, tag: str, name: str, kids: list[str], title: str = "") -> str:
        return f'<{tag} name="{name}" id="{self.new()}">{loc("Title", title) if title else ""}{self.tip(name)}<ChildItems>{"".join(kids)}</ChildItems></{tag}>'

    def table(self, name: str, path: str, kids: list[str], events: str = "", more: str = "") -> str:
        n, bar, out = self.new(), self.new(), ""
        for tag, kind, tail in (("SearchStringAddition", "SearchStringRepresentation", "СтрокаПоиска"), ("ViewStatusAddition", "ViewStatusRepresentation", "СостояниеПросмотра"), ("SearchControlAddition", "SearchControl", "УправлениеПоиском")):
            a = name + tail
            out += f'<{tag} name="{a}" id="{self.new()}"><AdditionSource><Item>{name}</Item><Type>{kind}</Type></AdditionSource>{self.menu(a)}{self.tip(a)}</{tag}>'
        return (f'<Table name="{name}" id="{n}"><DataPath>{path}</DataPath>{self.menu(name)}<AutoCommandBar name="{name}КоманднаяПанель" id="{bar}"/>{self.tip(name)}{out}'
                + (f"<Events>{events}</Events>" if events else "") + f'{more}<ChildItems>{"".join(kids)}</ChildItems></Table>')

    def button(self, name: str, command: str) -> str:
        return f'<Button name="{name}" id="{self.new()}"><Type>UsualButton</Type><CommandName>{command}</CommandName>{self.tip(name)}</Button>'

    def label(self, name: str, title: str) -> str:
        n = self.new()
        return f'<LabelDecoration name="{name}" id="{n}"><Title formatted="false"><v8:item><v8:lang>ru</v8:lang><v8:content>{title}</v8:content></v8:item></Title>{self.menu(name)}{self.tip(name)}</LabelDecoration>'


def _doc_form() -> str:
    b = FormBuilder()
    body = (b.group("UsualGroup", "ГруппаШапка", [
        b.field("InputField", "Контрагент", "Объект.Контрагент", "Покупатель | клиент", '<Event name="OnChange">КонтрагентПриИзменении</Event><Event name="StartChoice">КонтрагентНачалоВыбора</Event>'),
        b.field("CheckBoxField", "Срочный", "Объект.Срочный")], "Шапка")
        + b.group("Pages", "Страницы", [b.group("Page", "СтраницаТовары", [b.table("Товары", "Объект.Товары", [b.field("InputField", "ТоварыНоменклатура", "Объект.Товары.Номенклатура")], '<Event name="OnEditEnd">ТоварыПриОкончанииРедактирования</Event>')])])
        + b.button("Заполнить", "Form.Command.Заполнить") + b.label("Надпись", "Просто надпись"))
    return form("Заказ покупателя (форма)", body, '<Event name="OnCreateAtServer">ПриСозданииНаСервере</Event><Event name="OnOpen">ПриОткрытии</Event>',
                '<Attribute name="Объект" id="1"><Type><v8:Type>cfg:DocumentObject.ЗаказПокупателя</v8:Type></Type><MainAttribute>true</MainAttribute><SavedData>true</SavedData></Attribute>'
                f'<Attribute name="Подбор" id="2">{loc("Title", "Подбор товаров")}<Type><v8:Type>v8:ValueTable</v8:Type></Type><Columns><Column name="Остаток" id="1"><Type><v8:Type>xs:decimal</v8:Type></Type></Column></Columns></Attribute>',
                f'<Command name="Заполнить" id="1">{loc("Title", "Заполнить")}<Action>ЗаполнитьТовары</Action></Command>')


FORM_DOC = _doc_form()
_b = FormBuilder()
FORM_LIST = form(
    "Заказы", _b.table("Список", "Список", [_b.field("LabelField", "Номер", "Список.Number")], more="<AutoRefresh>false</AutoRefresh><AutoRefreshPeriod>60</AutoRefreshPeriod><ChoiceFoldersAndItems>Items</ChoiceFoldersAndItems><RestoreCurrentRow>false</RestoreCurrentRow><ShowRoot>true</ShowRoot><AllowRootChoice>false</AllowRootChoice><UpdateOnDataChange>Auto</UpdateOnDataChange>"), '<Event name="OnOpen">ПриОткрытии</Event>',
    '<Attribute name="Список" id="1"><Type><v8:Type>cfg:DynamicList</v8:Type></Type><MainAttribute>true</MainAttribute>'
    '<Settings xsi:type="DynamicList"><ManualQuery>true</ManualQuery><QueryText>ВЫБРАТЬ Документ.Номер ИЗ Документ.ЗаказПокупателя КАК Документ</QueryText><MainTable>Document.ЗаказПокупателя</MainTable></Settings></Attribute>')

M_FORM = '''&НаКлиенте
Процедура ПриОткрытии(Отказ)
	ЗаполнитьТовары(Неопределено);
КонецПроцедуры

&НаКлиенте
Процедура ЗаполнитьТовары(Команда)
	СообщитьМаркерФормы();
КонецПроцедуры

&НаСервере
Процедура СообщитьМаркерФормы()
КонецПроцедуры

&НаСервере
Процедура ПриСозданииНаСервере(Отказ, СтандартнаяОбработка)
КонецПроцедуры

&НаКлиенте
Процедура КонтрагентПриИзменении(Элемент)
КонецПроцедуры

&НаКлиенте
Процедура КонтрагентНачалоВыбора(Элемент, ДанныеВыбора, СтандартнаяОбработка)
КонецПроцедуры

&НаКлиенте
Процедура ТоварыПриОкончанииРедактирования(Элемент, НоваяСтрока, ОтменаРедактирования)
КонецПроцедуры
'''


def simple_form(name: str) -> str:
    return form("Форма " + name, FormBuilder().field("InputField", "Поле" + name, "Значение"), '<Event name="OnOpen">ПриОткрытии</Event>', '<Attribute name="Значение" id="1"><Type><v8:Type>xs:string</v8:Type></Type></Attribute>')


# ─────────────────────────────── objects ─────────────────────────────────────

def ref(kind: str, name: str) -> str:
    return f"cfg:{kind}Ref.{name}"


def predefined(kind: str, rows: str) -> str:
    return HEAD + f'<PredefinedData xmlns="http://v8.1c.ru/8.3/xcf/predef" xmlns:v8="http://v8.1c.ru/8.1/data/core" xmlns:cfg="http://v8.1c.ru/8.1/data/enterprise/current-config" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:type="{kind}PredefinedItems" version="2.17">\n{rows}</PredefinedData>\n'


def pitem(name: str, code: str, folder: bool = False, kids: str = "", seed: str = "", more: str = "") -> str:
    return (f'<Item id="{uuid("predef" + seed + name)}"><Name>{name}</Name><Code>{code}</Code><Description>{name} описание</Description>{more}<IsFolder>{str(folder).lower()}</IsFolder>'
            + (f"<ChildItems>{kids}</ChildItems>" if kids else "") + "</Item>\n")


def account(name: str, code: str) -> str:
    return f'<Item id="{uuid("acc" + name)}"><Name>{name}</Name><Code>{code}</Code><Description>{name}</Description><AccountType>Active</AccountType><OffBalance>false</OffBalance><Order>{code}</Order><AccountingFlags/><ExtDimensionTypes/></Item>\n'


def common_module(name: str, text: str, syn: str = "") -> Obj:
    return Obj("CommonModule", name, syn, modules={"Ext/Module.bsl": text},
               props="<Global>false</Global><ClientManagedApplication>false</ClientManagedApplication><Server>true</Server><ExternalConnection>true</ExternalConnection>"
                     "<ClientOrdinaryApplication>false</ClientOrdinaryApplication><ServerCall>false</ServerCall><Privileged>false</Privileged><ReturnValuesReuse>DontUse</ReturnValuesReuse>")


def subscription(name: str, sources: list[str], event: str, handler: str) -> Obj:
    return Obj("EventSubscription", name, props=typ(sources, "Source") + f"<Event>{event}</Event><Handler>CommonModule.{handler}</Handler>")


def _png(side: int = 2) -> bytes:
    raw = b"".join(b"\0" + bytes([200, 30, 30]) * side for _ in range(side))
    chunk = lambda tag, body: struct.pack(">I", len(body)) + tag + body + struct.pack(">I", zlib.crc32(tag + body))  # noqa: E731
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", side, side, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")


PNG = _png()
PICTURE = HEAD + '<ExtPicture xmlns="http://v8.1c.ru/8.3/xcf/extrnprops" xmlns:xr="http://v8.1c.ru/8.3/xcf/readable" version="2.17">\n<Picture><xr:Abs>Picture.png</xr:Abs><xr:LoadTransparent>false</xr:LoadTransparent></Picture>\n</ExtPicture>\n'
XDTO = ('<package xmlns="http://v8.1c.ru/8.1/xdto" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:tns="http://example.org/exchange" targetNamespace="http://example.org/exchange">\n'
        '\t<valueType name="ВидДокумента" base="xs:string"><enumeration>Заказ</enumeration><enumeration>Счет</enumeration></valueType>\n'
        '\t<objectType name="Заказ"><property name="Номер" type="xs:string"/><property name="Сумма" type="xs:decimal" lowerBound="0"/></objectType>\n</package>\n')


def _cell(text: str, parameter: bool = False) -> str:
    return f"<c><c><f>2</f><parameter>{text}</parameter></c></c>" if parameter else f"<c><c><f>0</f><tl><v8:item><v8:lang>ru</v8:lang><v8:content>{text}</v8:content></v8:item></tl></c></c>"


SHEET = (HEAD + '<document xmlns="http://v8.1c.ru/8.2/data/spreadsheet" xmlns:v8="http://v8.1c.ru/8.1/data/core" xmlns:v8ui="http://v8.1c.ru/8.1/data/ui" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">\n'
         "<languageSettings><currentLanguage>ru</currentLanguage><defaultLanguage>ru</defaultLanguage><languageInfo><id>ru</id><code>Русский</code><description>Русский</description></languageInfo></languageSettings>\n"
         f"<columns><size>2</size></columns>\n<rowsItem><index>0</index><row>{_cell('Накладная')}</row></rowsItem>\n<rowsItem><index>1</index><row>{_cell('Покупатель')}{_cell('Контрагент', True)}</row></rowsItem>\n"
         "<templateMode>true</templateMode><defaultFormatIndex>1</defaultFormatIndex><height>2</height><vgRows>2</vgRows>\n"
         "<namedItem xsi:type=\"NamedItemCells\"><name>Шапка</name><area><type>Rows</type><beginRow>0</beginRow><endRow>0</endRow><beginColumn>-1</beginColumn><endColumn>-1</endColumn></area></namedItem>\n"
         "<namedItem xsi:type=\"NamedItemCells\"><name>Строка</name><area><type>Rows</type><beginRow>1</beginRow><endRow>1</endRow><beginColumn>-1</beginColumn><endColumn>-1</endColumn></area></namedItem>\n"
         "<format><width>72</width></format>\n<format><fillType>Parameter</fillType></format>\n</document>\n")


OBJECTS: list[Obj] = [
    Obj("Catalog", "Контрагенты", "Контрагенты", attrs=[("ИНН", "ИНН", STR), ("ОсновнойДоговор", "Основной договор", ref("Catalog", "Договоры"))],
        tabs=[("КонтактнаяИнформация", [("Вид", "Вид", STR), ("Значение", "Значение", STR)])],
        forms={"ФормаВыбора": simple_form("Выбора"), "ФормаЭлемента": simple_form("Элемента")}, templates=["Карточка"], commands=["ОткрытьДосье"],
        props="<DefaultObjectForm>Catalog.Контрагенты.Form.ФормаЭлемента</DefaultObjectForm><InputByString><xr:Field>Catalog.Контрагенты.StandardAttribute.Description</xr:Field></InputByString>",
        modules={"Ext/ObjectModule.bsl": "", "Ext/ManagerModule.bsl": "", "Commands/ОткрытьДосье/Ext/CommandModule.bsl": ""},
        extra={"Ext/Predefined.xml": predefined("Catalog", pitem("Розница", "000000001", True, pitem("РозничныйПокупатель", "000000002", seed="k")) + pitem("Служебный", "000000003"))}),
    Obj("Catalog", "Договоры", "Договоры контрагентов", attrs=[("Сумма", "Сумма договора", NUM)], props=items("Owners", ["Catalog.Контрагенты"])),
    Obj("Catalog", "Номенклатура", "Номенклатура", attrs=[("ВидЦены", "Вид цены", ref("Enum", "ВидыЦен")), ("Артикул", "Артикул", STR)], modules={"Ext/ObjectModule.bsl": ""}),
    Obj("Catalog", "Склады", "Склады", attrs=[]),
    Obj("Catalog", "НоменклатураПрисоединенныеФайлы", "Присоединённые файлы", attrs=[]),
    Obj("Document", "ЗаказПокупателя", "Заказ клиента",
        attrs=[("Контрагент", "Покупатель", ref("Catalog", "Контрагенты")), ("Склад", "Склад", ref("Catalog", "Склады")), ("Срочный", "Срочный", "xs:boolean"), ("ДатаОтгрузки", "Дата отгрузки", "xs:dateTime")],
        tabs=[("Товары", [("Номенклатура", "Номенклатура", ref("Catalog", "Номенклатура")), ("Количество", "Количество", NUM), ("Цена", "Цена", NUM)])],
        forms={"ФормаДокумента": FORM_DOC, "ФормаСписка": FORM_LIST},
        props="<Posting>Allow</Posting>" + items("BasedOn", ["Catalog.Договоры"]) + items("RegisterRecords", ["AccumulationRegister.ТоварыНаСкладах", "AccountingRegister.Хозрасчетный"])
              + "<DefaultObjectForm>Document.ЗаказПокупателя.Form.ФормаДокумента</DefaultObjectForm><DefaultListForm>Document.ЗаказПокупателя.Form.ФормаСписка</DefaultListForm>",
        modules={"Ext/ObjectModule.bsl": "Процедура ОбработкаПроведения(Отказ, РежимПроведения)\n\tРаботаСЗаказами.ОбработатьЗаказ(ЭтотОбъект, Отказ);\n\tДвижения.ТоварыНаСкладах.Записать();\nКонецПроцедуры\n",
                 "Ext/ManagerModule.bsl": "", "Forms/ФормаДокумента/Ext/Form/Module.bsl": M_FORM, "Forms/ФормаСписка/Ext/Form/Module.bsl": ""}),
    Obj("Document", "Оплата", "Оплата", attrs=[("Сумма", "Сумма", NUM)]),
    Obj("Enum", "ВидыЦен", "Виды цен", values=[("Оптовая", "Оптовая цена"), ("Розничная", "Розничная цена")], modules={"Ext/ManagerModule.bsl": ""}),
    Obj("Report", "АнализПродаж", "Анализ продаж", attrs=[("Период", "Период", "xs:dateTime")], templates=["ОсновнаяСхема"], forms={"ФормаОтчета": simple_form("Отчета")},
        props="<MainDataCompositionSchema>Report.АнализПродаж.Template.ОсновнаяСхема</MainDataCompositionSchema>", modules={"Ext/ObjectModule.bsl": ""}),
    Obj("Report", "СписокДолгов", "Список долгов", attrs=[("Дата", "Дата", "xs:dateTime")]),
    Obj("DataProcessor", "ЗагрузкаЦен", "Загрузка цен", attrs=[("ИмяФайла", "Имя файла", STR)], forms={"Форма": simple_form("Загрузки")}, modules={"Ext/ObjectModule.bsl": "", "Ext/ManagerModule.bsl": ""}),
    Obj("InformationRegister", "ЦеныНоменклатуры", "Цены номенклатуры", dims=[("Номенклатура", "Номенклатура", ref("Catalog", "Номенклатура")), ("ВидЦены", "Вид цены", ref("Enum", "ВидыЦен"))],
        res=[("Цена", "Цена", NUM)], attrs=[("Комментарий", "Комментарий", STR)], modules={"Ext/RecordSetModule.bsl": ""},
        props="<InformationRegisterPeriodicity>Day</InformationRegisterPeriodicity><WriteMode>Independent</WriteMode>"),
    Obj("AccumulationRegister", "ТоварыНаСкладах", "Товары на складах", dims=[("Склад", "Склад", ref("Catalog", "Склады")), ("Номенклатура", "Номенклатура", ref("Catalog", "Номенклатура"))],
        res=[("Количество", "Количество", NUM)], modules={"Ext/RecordSetModule.bsl": ""}, props="<RegisterType>Balance</RegisterType>"),
    Obj("AccountingRegister", "Хозрасчетный", "Хозрасчётный", dims=[("Организация", "Организация", STR)], res=[("Сумма", "Сумма", NUM)], modules={"Ext/RecordSetModule.bsl": ""},
        props="<ChartOfAccounts>ChartOfAccounts.Хозрасчетный</ChartOfAccounts><Correspondence>true</Correspondence>"),
    Obj("CalculationRegister", "Начисления", "Начисления", dims=[("Сотрудник", "Сотрудник", STR)], res=[("Результат", "Результат", NUM)], modules={"Ext/RecordSetModule.bsl": ""},
        kids="<Recalculation>ПерерасчетНачислений</Recalculation>",
        extra={"Recalculations/ПерерасчетНачислений.xml": HEAD + f"<MetaDataObject {NS}>\n" + child("Recalculation", "ПерерасчетНачислений", "calc", "", child("Dimension", "Сотрудник", "recalc", "<RegisterDimension>CalculationRegister.Начисления.Dimension.Сотрудник</RegisterDimension>")) + "\n</MetaDataObject>\n"}, props="<ChartOfCalculationTypes>ChartOfCalculationTypes.ОсновныеНачисления</ChartOfCalculationTypes><Periodicity>Month</Periodicity>"),
    Obj("ChartOfAccounts", "Хозрасчетный", "План счетов", attrs=[("Комментарий", "Комментарий", STR)], modules={"Ext/ObjectModule.bsl": ""},
        kids=child("AccountingFlag", "Количественный", "acc", typ("xs:boolean")) + child("ExtDimensionAccountingFlag", "Суммовой", "acc", typ("xs:boolean")),
        props="<ExtDimensionTypes>ChartOfCharacteristicTypes.ВидыСубконто</ExtDimensionTypes><MaxExtDimensionCount>3</MaxExtDimensionCount><CodeMask>@@@.@@</CodeMask>",
        extra={"Ext/Predefined.xml": predefined("PlanOfAccount", account("Товары", "41") + account("Касса", "50"))}),
    Obj("ChartOfCharacteristicTypes", "ВидыСубконто", "Виды субконто", modules={"Ext/ObjectModule.bsl": ""}, attrs=[("Обязательный", "Обязательный", "xs:boolean")],
        types=[ref("Catalog", "Контрагенты"), ref("Catalog", "Номенклатура")], props="<CharacteristicExtValues/>",
        extra={"Ext/Predefined.xml": predefined("PlanOfCharacteristicKind", pitem("Контрагенты", "00001", seed="cct", more=typ(ref("Catalog", "Контрагенты"))))}),
    Obj("ChartOfCalculationTypes", "ОсновныеНачисления", "Основные начисления", modules={"Ext/ObjectModule.bsl": ""}),
    Obj("ExchangePlan", "Филиалы", "Филиалы", attrs=[("Префикс", "Префикс", STR)], modules={"Ext/ObjectModule.bsl": ""}, props="<DistributedInfoBase>true</DistributedInfoBase>",
        extra={"Ext/Content.xml": HEAD + '<ExchangePlanContent xmlns="http://v8.1c.ru/8.3/xcf/extrnprops" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" version="2.17">\n'
               "<Item><Metadata>Catalog.Контрагенты</Metadata><AutoRecord>Allow</AutoRecord></Item>\n<Item><Metadata>Document.ЗаказПокупателя</Metadata><AutoRecord>Deny</AutoRecord></Item>\n"
               "<Item><Metadata>Constant.ОсновнойСклад</Metadata><AutoRecord>Deny</AutoRecord></Item>\n</ExchangePlanContent>\n"}),
    Obj("BusinessProcess", "Согласование", "Согласование", attrs=[("Предмет", "Предмет", ref("Document", "ЗаказПокупателя"))], props="<Task>Task.ЗадачаИсполнителя</Task>", modules={"Ext/ObjectModule.bsl": ""}),
    Obj("Task", "ЗадачаИсполнителя", "Задача исполнителя", attrs=[("Важность", "Важность", STR)], modules={"Ext/ObjectModule.bsl": ""},
        kids=child("AddressingAttribute", "Исполнитель", "task", typ(ref("Catalog", "Контрагенты"))), props="<Addressing>InformationRegister.ЦеныНоменклатуры</Addressing>"),
    Obj("Constant", "ОсновнойСклад", "Основной склад", types=[ref("Catalog", "Склады")], modules={"Ext/ValueManagerModule.bsl": ""}),
    common_module("РаботаСЗаказами", M_ORDERS, "Работа с заказами"), common_module("ОбщегоНазначения", M_COMMON, "Общего назначения"), common_module("Сложный", M_TRICKY),
    common_module("Цены", M_PRICES), common_module("Запуск", M_CALLS), common_module("Длинный", M_LONG),
    Obj("CommonForm", "ФормаВопроса", "Форма вопроса", forms={"": simple_form("Вопроса")}, modules={"Ext/Form/Module.bsl": "&НаКлиенте\nПерем Счетчик;\n\n&НаКлиенте\nПроцедура ПриОткрытии(Отказ)\n\tСчетчик = 1;\nКонецПроцедуры\n"}, props="<FormType>Managed</FormType>"),
    Obj("CommonCommand", "ПоказатьОстатки", "Показать остатки", modules={"Ext/CommandModule.bsl": ""}, props="<Group>NavigationPanelImportant</Group>" + typ(ref("Catalog", "Номенклатура"), "CommandParameterType")),
    Obj("CommandGroup", "Печать", "Печать", props="<Representation>Auto</Representation><Category>FormCommandBar</Category>"),
    Obj("CommonTemplate", "МакетПечати", "Макет печати", props="<TemplateType>SpreadsheetDocument</TemplateType>", extra={"Ext/Template.xml": SHEET}),
    Obj("CommonTemplate", "ТекстПисьма", "Текст письма", props="<TemplateType>TextDocument</TemplateType>", extra={"Ext/Template.txt": "Здравствуйте!\nПервая строка: маркершаблона\nВторая строка\n"}),
    Obj("CommonPicture", "Логотип", "Логотип", props="<AvailabilityForChoice>false</AvailabilityForChoice>", extra={"Ext/Picture.xml": PICTURE, "Ext/Picture/Picture.png": PNG}),
    Obj("DefinedType", "Владелец", "Владелец", types=[ref("Catalog", "Контрагенты"), "cfg:CatalogObject.Контрагенты", "cfg:DocumentObject.ЗаказПокупателя", STR]),
    Obj("HTTPService", "Обмен", "Обмен", modules={"Ext/Module.bsl": ""}, props="<RootURL>exchange</RootURL><ReuseSessions>AutoUse</ReuseSessions>",
        kids=child("URLTemplate", "Заказы", "http", "<Template>/orders/{id}</Template>", child("Method", "Получить", "http", "<HTTPMethod>GET</HTTPMethod><Handler>ЗаказыПолучить</Handler>")
                   + child("Method", "Записать", "http", "<HTTPMethod>POST</HTTPMethod><Handler>ЗаказыЗаписать</Handler>"))),
    Obj("WebService", "ОбменWS", "Обмен WS", modules={"Ext/Module.bsl": ""}, props="<Namespace>http://example.org/ws</Namespace>",
        kids=child("Operation", "GetOrder", "ws", "<XDTOReturningValueType>xs:string</XDTOReturningValueType><ProcedureName>ПолучитьЗаказ</ProcedureName>",
                   child("Parameter", "Номер", "ws", "<XDTOValueType>xs:string</XDTOValueType><TransferDirection>In</TransferDirection>"))),
    Obj("XDTOPackage", "ФорматОбмена", "Формат обмена", props="<Namespace>http://example.org/exchange</Namespace>", extra={"Ext/Package.bin": XDTO}),
    Obj("SessionParameter", "ТекущийПользователь", "Текущий пользователь", types=[ref("Catalog", "Контрагенты")]),
    Obj("ScheduledJob", "ЗагрузкаКурсов", "Загрузка курсов", props="<MethodName>CommonModule.ОбщегоНазначения.ОкруглитьСумму</MethodName><Description>Загрузка</Description><Key/><Use>true</Use><Predefined>true</Predefined>"),
    Obj("Role", "Менеджер", "Менеджер", extra={"Ext/Rights.xml": HEAD + '<Rights xmlns="http://v8.1c.ru/8.2/roles" version="2.17"><setForNewObjects>false</setForNewObjects><setForAttributesByDefault>true</setForAttributesByDefault><independentRightsOfChildObjects>false</independentRightsOfChildObjects><object><name>Document.ЗаказПокупателя</name><right><name>Read</name><value>true</value><restrictionByCondition><condition>ГДЕ Срочный</condition></restrictionByCondition></right><right><name>Delete</name><value>false</value></right></object></Rights>\n'}),
    Obj("FunctionalOption", "ВестиСклады", "Вести склады", props="<Location>Constant.ОсновнойСклад</Location><PrivilegedGetMode>true</PrivilegedGetMode><Content><xr:Object>Catalog.Склады</xr:Object></Content>"),
    Obj("FunctionalOptionsParameter", "ОрганизацияФО", "Организация", props="<Use><xr:Item xsi:type=\"xr:MDObjectRef\">Catalog.Контрагенты</xr:Item></Use>"),
    subscription("ПередЗаписьюЗаказа", ["cfg:DocumentObject.ЗаказПокупателя"], "BeforeWrite", "РаботаСЗаказами.ПередЗаписьюЗаказа"),
    subscription("ПриЗаписиЛюбогоСправочника", ["*cfg:CatalogObject"], "OnWrite", "ОбщегоНазначения.ПриЗаписиСправочника"),
    subscription("ПриЗаписиВладельца", ["cfg:DefinedType.Владелец"], "BeforeDelete", "ОбщегоНазначения.ПриЗаписиСправочника"),
    subscription("ПередЗаписьюЦен", ["cfg:InformationRegisterRecordSet.ЦеныНоменклатуры"], "BeforeWrite", "ОбщегоНазначения.ПриЗаписиСправочника"),
    Obj("DocumentJournal", "ЖурналПродаж", "Журнал продаж", forms={"ФормаСписка": simple_form("Журнала")}, modules={"Ext/ManagerModule.bsl": ""},
        props=items("RegisteredDocuments", ["Document.ЗаказПокупателя", "Document.Оплата"]), kids=child("Column", "Сумма", "jr", "<Indexing>DontIndex</Indexing>" + items("References", ["Document.Оплата.Attribute.Сумма"]))),
    Obj("SettingsStorage", "ХранилищеОтчетов", "Хранилище отчётов", forms={"ФормаСохранения": simple_form("Сохранения")}, modules={"Ext/ManagerModule.bsl": ""}),
    Obj("Style", "Основной", "Основной"), Obj("StyleItem", "ВажныйТекст", "Важный текст", props='<Type>Color</Type><Value xsi:type="v8ui:Color">#FF0000</Value>'),
    Obj("FilterCriterion", "ПоКонтрагенту", "По контрагенту", forms={"ФормаСписка": simple_form("Критерия")}, types=[ref("Catalog", "Контрагенты")], modules={"Ext/ManagerModule.bsl": ""},
        props=items("Content", ["Document.ЗаказПокупателя.Attribute.Контрагент"])),
    Obj("Sequence", "Партии", "Партии", modules={"Ext/RecordSetModule.bsl": ""}, props=items("Documents", ["Document.ЗаказПокупателя"]) + items("RegisterRecords", ["AccumulationRegister.ТоварыНаСкладах"]),
        kids=child("Dimension", "Склад", "seq", typ(ref("Catalog", "Склады")) + "<DocumentMap/><RegisterRecordsMap/>")),
    Obj("CommonAttribute", "Филиал", "Филиал", types=[STR], props="<Content><xr:Item><xr:Metadata>Catalog.Контрагенты</xr:Metadata><xr:Use>Use</xr:Use><xr:ConditionalSeparation/></xr:Item></Content><AutoUse>DontUse</AutoUse>"),
    Obj("DocumentNumerator", "Единый", "Единый", props="<NumberType>String</NumberType><NumberLength>9</NumberLength><NumberPeriodicity>Year</NumberPeriodicity>"),
    Obj("WSReference", "СервисКурсов", "Сервис курсов", props="<LocationURL>http://example.org/rates?wsdl</LocationURL>"),
    Obj("ExternalDataSource", "СтараяБаза", "Старая база", props="<DataLockControlMode>Automatic</DataLockControlMode>", kids="<Table>Клиенты</Table>",
        extra={"Tables/Клиенты.xml": HEAD + f"<MetaDataObject {NS}>\n" + child("Table", "Клиенты", "eds", "<NameInDataSource>clients</NameInDataSource>") + "\n</MetaDataObject>\n"}),
    Obj("Bot", "Помощник", "Помощник", modules={"Ext/Module.bsl": ""}, props="<Predefined>true</Predefined>"),
    Obj("IntegrationService", "Шина", "Шина", modules={"Ext/Module.bsl": ""}, props="<ExternalIntegrationServiceAddress>http://example.org/bus</ExternalIntegrationServiceAddress>",
        kids=child("IntegrationServiceChannel", "Входящие", "is", "<ExternalIntegrationServiceChannelName>in</ExternalIntegrationServiceChannelName><MessageDirection>Receive</MessageDirection>")),
    Obj("Language", "Русский", "Русский", props="<LanguageCode>ru</LanguageCode>"),
]
BY_NAME = {(o.kind, o.name): o for o in OBJECTS}

# Subsystems: (name, synonym, content, nested)
SUBSYSTEMS: list[tuple] = [
    ("Продажи", "Продажи и клиенты", ["Document.ЗаказПокупателя", "Catalog.Контрагенты", "Catalog.Номенклатура", "CommonModule.РаботаСЗаказами"], [
        ("Розница", "Розничная торговля", ["Catalog.Контрагенты", "Catalog.Склады"], [("Касса", "Касса", ["Document.Оплата"], [])]),
        ("Администрирование", "Настройка продаж", ["Constant.ОсновнойСклад"], []),
    ]),
    ("Склад", "Склад", ["Catalog.Склады", "Catalog.Номенклатура", "AccumulationRegister.ТоварыНаСкладах", "AccountingRegister.Хозрасчетный"], []),
    ("Администрирование", "Администрирование", ["Role.Менеджер", "ScheduledJob.ЗагрузкаКурсов", "Bot.Помощник", "Catalog.НоменклатураПрисоединенныеФайлы", "ChartOfAccounts.Хозрасчетный"], []),
]
CONFIG = {"name": "ПроверочнаяКонфигурация", "syn": "Проверочная конфигурация", "version": "3.1.4.15", "vendor": "Пример & Ко"}
CONFIG_MODULES = {"Ext/SessionModule.bsl": "", "Ext/ManagedApplicationModule.bsl": "", "Ext/ExternalConnectionModule.bsl": "", "Ext/OrdinaryApplicationModule.bsl": ""}


# ─────────────────────────────── dump ─────────────────────────────────────

# Properties that Designer always dumps.
_NUMBER = {"NumberType": "String", "NumberLength": "9", "NumberAllowedLength": "Variable", "NumberPeriodicity": "Year", "CheckUnique": "true", "Autonumbering": "true"}
_CODE = {"CodeLength": "9", "CodeAllowedLength": "Variable", "DescriptionLength": "100", "CheckUnique": "true", "Autonumbering": "true"}
DEFAULTS: dict[str, dict[str, str]] = {
    "Catalog": {"Hierarchical": "false", "HierarchyType": "HierarchyFoldersAndItems", "CodeType": "String", **_CODE},
    "Document": {**_NUMBER, "Posting": "Allow", "RealTimePosting": "Allow"}, "BusinessProcess": dict(_NUMBER), "Task": {**_NUMBER, "NumberPeriodicity": "Nonperiodical", "DescriptionLength": "150"},
    "ChartOfCharacteristicTypes": {"Hierarchical": "false", **_CODE}, "ChartOfAccounts": {"CodeLength": "9", "DescriptionLength": "120"}, "ChartOfCalculationTypes": {"CodeLength": "5", "CodeType": "String", "DescriptionLength": "100"},
    "ExchangePlan": {"CodeLength": "9", "CodeAllowedLength": "Variable", "DescriptionLength": "100"},
    "InformationRegister": {"InformationRegisterPeriodicity": "Nonperiodical", "WriteMode": "Independent"}, "CommonModule": {},
}
SCHEMA_XML = HEAD + '''<DataCompositionSchema xmlns="http://v8.1c.ru/8.1/data-composition-system/schema" xmlns:v8="http://v8.1c.ru/8.1/data/core" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
	<dataSource><name>ИсточникДанных1</name><dataSourceType>Local</dataSourceType></dataSource>
	<dataSet xsi:type="DataSetQuery"><name>Продажи</name><field xsi:type="DataSetFieldField"><dataPath>Номенклатура</dataPath><field>Номенклатура</field></field><dataSource>ИсточникДанных1</dataSource><query>ВЫБРАТЬ Т.Ссылка КАК Номенклатура ИЗ Справочник.Номенклатура КАК Т</query></dataSet>
	<parameter><name>Период</name><valueType><v8:Type>xs:dateTime</v8:Type></valueType></parameter>
</DataCompositionSchema>
'''


def object_xml(o: Obj) -> str:
    seed = f"{o.kind}.{o.name}."
    kids = ""
    for tag, rows in (("Resource", o.res), ("Attribute", o.attrs), ("Dimension", o.dims)):
        kids += "".join(child(tag, n, seed, typ(t), syn=s) for n, s, t in rows)
    kids += "".join(child("EnumValue", n, seed, syn=s) for n, s in o.values)
    for tab, rows in o.tabs:
        kids += child("TabularSection", tab, seed, "<ToolTip/>", "".join(child("Attribute", n, seed + tab, typ(t), syn=s) for n, s, t in rows))
    kids += o.kids
    kids += "".join(f"<Form>{n}</Form>" for n in o.forms if n) + "".join(f"<Template>{n}</Template>" for n in o.templates)
    kids += "".join(child("Command", n, seed, "<Group>FormNavigationPanelGoTo</Group>") for n in o.commands)
    types = typ(o.types) if o.types else ""
    props = "".join(f"<{k}>{v}</{k}>" for k, v in DEFAULTS.get(o.kind, {}).items() if f"<{k}>" not in o.props)
    return (HEAD + f'<MetaDataObject {NS}>\n<{o.kind} uuid="{uuid(seed)}"><Properties><Name>{o.name}</Name>{loc("Synonym", o.syn)}<Comment/>{types}{o.props}{props}</Properties>'
            + (f"<ChildObjects>{kids}</ChildObjects>" if kids or o.kind in ("Catalog", "Document") else "") + f"</{o.kind}>\n</MetaDataObject>\n")


def module_text(path: str, text: str) -> str:
    return text or plain(path)


def object_files(o: Obj) -> dict[str, str | bytes]:
    out = {o.path + ".xml": object_xml(o)}
    for rel, text in o.modules.items():
        out[f"{o.path}/{rel}"] = module_text(f"{o.path}/{rel}", text)
    for name, xml in o.forms.items():
        if not name:
            out[f"{o.path}/Ext/Form.xml"] = xml
            continue
        out[f"{o.path}/Forms/{name}.xml"] = HEAD + f'<MetaDataObject {NS}>\n<Form uuid="{uuid(o.path + name)}"><Properties><Name>{name}</Name>{loc("Synonym", name)}<FormType>Managed</FormType></Properties></Form>\n</MetaDataObject>\n'
        out[f"{o.path}/Forms/{name}/Ext/Form.xml"] = xml
    for name in o.templates:
        out[f"{o.path}/Templates/{name}.xml"] = HEAD + f'<MetaDataObject {NS}>\n<Template uuid="{uuid(o.path + name)}"><Properties><Name>{name}</Name>{loc("Synonym", name)}<TemplateType>{"DataCompositionSchema" if o.kind == "Report" else "SpreadsheetDocument"}</TemplateType></Properties></Template>\n</MetaDataObject>\n'
        if o.kind == "Report":
            out[f"{o.path}/Templates/{name}/Ext/Template.xml"] = SCHEMA_XML
    out |= {f"{o.path}/{rel}": text for rel, text in o.extra.items()}
    return out


def subsystem_files(tree: list[tuple], base: str = "Subsystems") -> dict[str, str]:
    out: dict[str, str] = {}
    for name, syn, content, kids in tree:
        nested = "".join(f"<Subsystem>{k[0]}</Subsystem>" for k in kids)
        out[f"{base}/{name}.xml"] = (HEAD + f'<MetaDataObject {NS}>\n<Subsystem uuid="{uuid(base + name)}"><Properties><Name>{name}</Name>{loc("Synonym", syn)}<Comment/><IncludeHelpInContents>true</IncludeHelpInContents>'
                                     f'<IncludeInCommandInterface>true</IncludeInCommandInterface><UseOneCommand>false</UseOneCommand><Explanation/><Picture/>{items("Content", content)}</Properties>'
                                     f"<ChildObjects>{nested}</ChildObjects></Subsystem>\n</MetaDataObject>\n")
        out |= subsystem_files(kids, f"{base}/{name}/Subsystems")
    return out


def configuration_xml(objects: list[Obj], subsystems: list[tuple], conf: dict[str, str] = CONFIG, more: str = "") -> str:
    kids = "".join(f"<Subsystem>{s[0]}</Subsystem>" for s in subsystems) + "".join(f"<{o.kind}>{o.name}</{o.kind}>" for o in objects)
    vendor = conf["vendor"].replace("&", "&amp;")
    return (HEAD + f'<MetaDataObject {NS}>\n<Configuration uuid="{uuid(conf["name"])}"><InternalInfo/><Properties><Name>{conf["name"]}</Name>{loc("Synonym", conf["syn"])}<Comment/>{more}'
            f'<ConfigurationExtensionCompatibilityMode>Version8_5_1</ConfigurationExtensionCompatibilityMode><DefaultRunMode>ManagedApplication</DefaultRunMode><ScriptVariant>Russian</ScriptVariant><DataLockControlMode>Managed</DataLockControlMode><ModalityUseMode>DontUse</ModalityUseMode><CompatibilityMode>Version8_5_1</CompatibilityMode>'
            f'<Vendor>{vendor}</Vendor><Version>{conf["version"]}</Version></Properties><ChildObjects>{kids}</ChildObjects></Configuration>\n</MetaDataObject>\n')


def dump_files() -> dict[str, str | bytes]:
    """All files of the main reference dump: {path: text}."""
    out = {"Configuration.xml": configuration_xml(OBJECTS, SUBSYSTEMS)}
    for o in OBJECTS:
        out |= object_files(o)
    out |= subsystem_files(SUBSYSTEMS)
    out |= {p: module_text(p, t) for p, t in CONFIG_MODULES.items()}
    return out


def ru_name(full: str) -> str:
    kind, _, name = full.partition(".")
    return f"{KINDS[kind].ru}.{name}"


TYPE_RU = {STR: "Строка", NUM: "Число", "xs:boolean": "Булево", "xs:dateTime": "Дата"}


def ru_type(types: str | list[str]) -> str:
    """Like ПредставлениеОписанияТипов in the extension: full names separated by commas."""
    out = []
    for t in [types] if isinstance(types, str) else types:
        if t.startswith("cfg:") and "Ref." in t:
            kind, _, name = t[4:].partition("Ref.")
            out.append(f"{KINDS[kind].ru}.{name}")
        else:
            out.append(TYPE_RU.get(t, t))
    return ", ".join(out)


# ─────────────────────────────── extension ───────────────────────────────────

EXT_CONF = {"name": "Доработки", "syn": "Доработки", "version": "1.0.1", "vendor": "Пример"}
EXT_MORE = ("<ObjectBelonging>Adopted</ObjectBelonging><ConfigurationExtensionPurpose>Customization</ConfigurationExtensionPurpose>"
            "<KeepMappingToExtendedConfigurationObjectsByIDs>true</KeepMappingToExtendedConfigurationObjectsByIDs><NamePrefix>др_</NamePrefix>")
M_EXT = '''&Вместо("ОкруглитьСумму")
Функция др_ОкруглитьСумму(Значение)
	МаркерРасширения = 1;
	Возврат ПродолжитьВызов(Значение);
КонецФункции
'''
FORM_EXT = form("Форма доработки", FormBuilder().field("InputField", "др_Поле", "Объект.др_Поле"), '<Event name="OnOpen">др_ПриОткрытии</Event>',
                '<Attribute name="Объект" id="1"><Type><v8:Type>cfg:DocumentObject.ЗаказПокупателя</v8:Type></Type><MainAttribute>true</MainAttribute><SavedData>true</SavedData></Attribute>',
                f'<Command name="др_Печать" id="1">{loc("Title", "Печать")}<Action>др_Печать</Action></Command>')


def extension_files(prefix: str = "") -> dict[str, str]:
    base = lambda kind, name: f"<ObjectBelonging>Adopted</ObjectBelonging><ExtendedConfigurationObject>{uuid(f'{kind}.{name}.')}</ExtendedConfigurationObject>"  # noqa: E731
    mod = Obj("CommonModule", "ОбщегоНазначения", props=base("CommonModule", "ОбщегоНазначения"), modules={"Ext/Module.bsl": M_EXT})
    doc = Obj("Document", "ЗаказПокупателя", "Заказ клиента", props=base("Document", "ЗаказПокупателя"), attrs=[("др_Поле", "Поле доработки", STR)], forms={"др_Форма": FORM_EXT})
    out = {"Configuration.xml": configuration_xml([mod, doc], [], EXT_CONF, EXT_MORE)}
    for o in (mod, doc):
        out |= object_files(o)
    own = common_module("др_Цены", "Функция др_Скидка(Сумма) Экспорт\n\tМаркерСвоегоМодуля = 1;\n\tВозврат ОбщегоНазначения.ОкруглитьСумму(Сумма);\nКонецФункции\n")
    out["Configuration.xml"] = configuration_xml([mod, own, doc], [], EXT_CONF, EXT_MORE)
    out |= object_files(own)
    return {prefix + k: v for k, v in out.items()}


TAGS = "assignments:\n  Catalog.Контрагенты:\n    - Важное\n  Document.ЗаказПокупателя:\n    - Важное\n    - Продажи\ntags:\n  - color: '#FF0000'\n    description: Проверить первым\n    name: Важное\n  - color: '#0066FF'\n    description: ''\n    name: Продажи\n"


# ─────────────────────────────── logs ──────────────────────────────────────

def event_log() -> dict[str, bytes]:
    """The event log in the text format: five records."""
    lgf = """1CV8LOG(ver 2.0)
8a3c1d5e-0000-4000-8000-000000000001

{1,8a3c1d5e-0000-4000-8000-000000000011,"Иванов",1},
{1,8a3c1d5e-0000-4000-8000-000000000012,"Петров",2},
{2,"СЕРВЕР",1},
{3,"1CV8C",1},
{3,"BackgroundJob",2},
{4,"_$Data$_.New",1},
{4,"_$Data$_.Update",2},
{4,"Обмен.Загрузка",3},
{5,8a3c1d5e-0000-4000-8000-000000000021,"Справочник.Контрагенты",1},
{5,8a3c1d5e-0000-4000-8000-000000000022,"Документ.ЗаказПокупателя",2}
"""
    events = [("20260704120000", "I", 1, 1, 1, "", 1, "Старая запись", 5), ("20260705143000", "I", 1, 1, 1, "Создан | контрагент", 1, "ООО Ромашка", 5), ("20260705143100", "E", 2, 2, 3, "Файл не найден", 0, "", 6),
              ("20260705143200", "W", 1, 1, 2, "Изменён заказ", 2, "Заказ 1", 5), ("20260705143300", "N", 1, 1, 2, "Примечание", 2, "Заказ 2", 7)]
    body = ",\n".join('{%s,N,\n{0,0},%d,1,%d,%d,%d,%s,"%s",%d,\n{"U"},"%s",1,1,0,%d,0,\n{0}\n}' % (t, u, app, s * 10, e, sev, com, md, pres, s) for t, sev, u, app, e, com, md, pres, s in events)
    lgp = "1CV8LOG(ver 2.0)\n8a3c1d5e-0000-4000-8000-000000000001\n\n" + body + "\n"
    return {f"ev/1Cv8Log/{k}": ("\ufeff" + v).replace("\n", "\r\n").encode("utf-8") for k, v in (("1Cv8.lgf", lgf), ("20260704000000.lgp", lgp))}


def tech_log() -> dict[str, bytes]:
    """The technological log in JSON: a call, a query, an exception, a lock wait and a deadlock."""
    who = {"process": "rphost", "p:processName": "Demo"}
    events = [("2026-07-05T14:30:00.100001", "CALL", 0, 1500000, {"SessionID": "5", "Usr": "Иванов", "Context": "ОбщийМодуль.Цены.Модуль : 11 : Возврат Курс(\"USD\");", "Method": "Пересчитать", "Memory": "1024"}),
              ("2026-07-05T14:30:01.200002", "DBMSSQL", 4, 900000, {"SessionID": "5", "Usr": "Иванов", "Sql": "SELECT T1._Code FROM _Reference5 T1 WHERE T1._Fld1 = ?", "Rows": "10", "Context": "ОбщийМодуль.Запуск.Модуль : 2"}),
              ("2026-07-05T14:30:02.300003", "EXCP", 2, 0, {"SessionID": "5", "Usr": "Иванов", "Exception": "580392e6-ba49-4280-ac67-fcd6f2180121", "Descr": "Деление на 0", "Context": "ОбщийМодуль.Запуск.Модуль : 7"}),
              ("2026-07-05T14:31:03.300003", "TLOCK", 3, 2000000, {"SessionID": "6", "Usr": "Петров", "Regions": "AccumRg5.DIMS", "Locks": "AccumRg5.DIMS Exclusive Fld1=1", "WaitConnections": "12", "Context": "Документ.ЗаказПокупателя.МодульОбъекта : 2"}),
              ("2026-07-05T14:32:03.300003", "TDEADLOCK", 3, 0, {"SessionID": "6", "Usr": "Петров", "DeadlockConnectionIntersections": "12 14 AccumRg5.DIMS Exclusive", "Context": "Документ.ЗаказПокупателя.МодульОбъекта : 2"})]
    lines = "\n".join(json.dumps({"ts": t, "duration": str(d), "name": n, "depth": str(k), **who, **p}, ensure_ascii=False) for t, n, k, d, p in events)
    return {"tj/rphost_100/26070514.log": ("\ufeff" + lines + "\n").encode("utf-8")}


# Configuration.xml of a dump in an older format: import must explain that it cannot read it.
OLD_DUMP = '''<?xml version="1.0" encoding="UTF-8"?>
<MetaDataObject xmlns="http://v8.1c.ru/8.3/MDClasses" xmlns:v8="http://v8.1c.ru/8.1/data/core" xmlns:xr="http://v8.1c.ru/8.3/xcf/readable" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" version="2.4">
<Configuration uuid="f0258b66-8568-4c11-3bad-94d91b8fa02a"><InternalInfo/><Properties><Name>Demo</Name><Synonym/><Comment/><ScriptVariant>Russian</ScriptVariant><CompatibilityMode>Version8_3_10</CompatibilityMode></Properties><ChildObjects/></Configuration>
</MetaDataObject>
'''
