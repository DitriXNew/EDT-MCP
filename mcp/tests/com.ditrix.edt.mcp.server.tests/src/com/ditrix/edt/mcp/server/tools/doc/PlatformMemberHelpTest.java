// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.doc;

import static com.ditrix.edt.mcp.server.tools.doc.PlatformHelpFixture.parameter;
import static com.ditrix.edt.mcp.server.tools.doc.PlatformHelpFixture.section;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;

import org.eclipse.emf.common.util.BasicEList;
import org.eclipse.emf.common.util.EList;
import org.eclipse.xtext.resource.EObjectDescription;
import org.junit.Test;

import com._1c.g5.v8.dt.mcore.AbstractMethod;
import com._1c.g5.v8.dt.mcore.ContextDef;
import com._1c.g5.v8.dt.mcore.Ctor;
import com._1c.g5.v8.dt.mcore.Event;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.Method;
import com._1c.g5.v8.dt.mcore.ParamSet;
import com._1c.g5.v8.dt.mcore.Parameter;
import com._1c.g5.v8.dt.mcore.Property;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;

/** What the help adds to the members of a platform type (issue #1640). The pages are synthetic. */
public class PlatformMemberHelpTest
{
    private static final String NOTE = "*The platform help could not be read, so descriptions may be missing.*";

    private final EList<Method> methods = new BasicEList<>();
    private final EList<Property> properties = new BasicEList<>();
    private final EList<Event> events = new BasicEList<>();
    private final EList<Ctor> ctors = new BasicEList<>();

    @Test
    public void aMethodParameterCarriesItsKeysInBothLanguages() throws Exception
    {
        methods.add(method("Fetch", "Получить", 11, params("Filter", "Отбор")));
        try (PlatformHelpFixture help = new PlatformHelpFixture())
        {
            help.type(7, "Mailbox", "Ящик", help.member(7, "methods", 11, "Fetch", "Получить",
                parameter("", 0, "Filter", "Keys of the structure:<ul><li>After - <a href=\"v8help://d\">Date</a>. Newer;</li>"
                    + "<li>Seen_By - Boolean. Read *once*.</li></ul>Others are ignored.")
                    + section("description", "Reads the letters.") + section("return", "The letters:<ul><li>new</li></ul>"),
                parameter("", 0, "Отбор", "Ключи структуры:<ul><li>После (After) - Дата. Новее;</li>"
                    + "<li>Прочитано (Seen) - Булево.</li></ul>") + section("description", "Читает письма.")));

            String en = render(true, null, "all", false);
            assertTrue(en, en.contains("Reads the letters.\n\n**Parameters:**\n- `Filter` - *optional*\n"
                + "  Keys of the structure:\n  - After - Date. Newer;\n  - Seen\\_By - Boolean. Read \\*once\\*.\n"
                + "\n  Others are ignored.\n"));
            assertTrue(en, en.contains("**Returns (from the platform documentation):** The letters:\n- new\n"));

            String ru = render(true, "получить", "method", true);
            assertTrue(ru, ru.contains("Читает письма.\n\n**Parameters:**\n- `Отбор` - *optional*\n"
                + "  Ключи структуры:\n  - После (After) - Дата. Новее;\n  - Прочитано (Seen) - Булево.\n"));
            assertFalse(ru, ru.contains(NOTE));
        }
    }

    @Test
    public void aMemberTakesOnlyItsOwnPage() throws Exception
    {
        // One name: another type's method, this type's property, and two pages of this type.
        methods.add(method("Write", "Записать", 21, params("Mode", "Режим")));
        methods.add(method("Close", "Закрыть", 22, params("Mode", "Режим")));
        properties.add(property("Write", "Запись", 23));
        try (PlatformHelpFixture help = new PlatformHelpFixture())
        {
            help.type(8, "Log", "Журнал",
                help.member(8, "methods", 21, "Write", "Записать", parameter("", 0, "Mode", "Of the log."), null),
                help.member(8, "methods", 22, "Close", "Закрыть", parameter("", 0, "Mode", "Closes the log."), null));
            help.type(7, "Mailbox", "Ящик",
                help.member(7, "properties", 23, "Write", "Запись", section("description", "The property."), null),
                help.member(7, "methods", 99, "Write", "Записать", parameter("", 0, "Mode", "Of an older one."), null),
                help.member(7, "methods", 21, "Write", "Записать", parameter("", 0, "Mode", "Of the mailbox."), null));

            String text = render(true, null, "all", false);
            assertTrue(text, text.contains("- `Mode` - *optional*\n  Of the mailbox.\n"));
            assertEquals("the method has no description of its own", 1, text.split("The property\\.", -1).length - 1);
            assertTrue(text, text.indexOf("The property.") > text.indexOf("## Properties"));
            assertFalse(text, text.contains("older") || text.contains("the log"));
            assertTrue("a member without a page stays as the model has it", text.contains(
                "### Close / Закрыть\n\n**Parameters:**\n- `Mode` - *optional*\n\n"));
            assertFalse("an absent text is not a failure", text.contains(NOTE));
        }
    }

    @Test
    public void syntaxVariantsAreMatchedByTheirParameters() throws Exception
    {
        // The model and the help order the variants, and sometimes the parameters, differently.
        methods.add(method("Open", "Открыть", 31, params("Stream", "Поток"),
            params("File Name", "ИмяФайла", "Mode", "Режим"), params("Mode", "Режим"), params("Other", "Другой")));
        try (PlatformHelpFixture help = new PlatformHelpFixture())
        {
            help.type(7, "Mailbox", "Ящик", help.member(7, "methods", 31, "Open", "Открыть",
                "<div id=\"sv-0\">" + parameter("sv-0-", 0, "Mode", "The mode with a file.")
                    + parameter("sv-0-", 1, "FileName", "The file.") + "</div><div id=\"sv-1\"></div>"
                    + "<div id=\"sv-2\">" + parameter("sv-2-", 0, "Mode", "The mode alone.") + "</div>"
                    + "<div id=\"sv-3\">" + parameter("sv-3-", 0, "Поток", "The stream.") + "</div>",
                null));
            String text = render(true, null, "all", false);
            assertTrue(text, text.contains("**Overload 1:**\n**Parameters:**\n- `Stream` - *optional*\n  The stream.\n"));
            assertTrue(text, text.contains("- `File Name` - *optional*\n  The file.\n"
                + "- `Mode` - *optional*\n  The mode with a file.\n"));
            assertTrue(text, text.contains("**Overload 3:**\n**Parameters:**\n- `Mode` - *optional*\n  The mode alone.\n"));
            assertTrue(text, text.contains("**Overload 4:**\n**Parameters:**\n- `Other` - *optional*\n\n"));
        }
    }

    @Test
    public void constructorsAndEventsAreDescribedToo() throws Exception
    {
        Ctor byDefault = McoreFactory.eINSTANCE.createCtor();
        byDefault.setCode(0);
        Ctor bySize = McoreFactory.eINSTANCE.createCtor();
        bySize.setCode(41);
        bySize.getParams().addAll(params("Size", "Размер").getParams());
        Ctor unknown = McoreFactory.eINSTANCE.createCtor();
        unknown.getParams().addAll(params("Size", "Размер").getParams());
        ctors.addAll(List.of(byDefault, bySize, unknown));
        Event event = McoreFactory.eINSTANCE.createEvent();
        named(event, "OnRead", "ПриЧтении", 42, params("Cancel", "Отказ"));
        events.add(event);
        try (PlatformHelpFixture help = new PlatformHelpFixture())
        {
            help.type(7, "Mailbox", "Ящик",
                help.member(7, "ctors", 0, "Default", "По умолчанию", section("description", "An empty box."), null),
                help.member(7, "ctors", 41, "By size", "По размеру",
                    parameter("", 0, "Size", "The first size.") + section("description", "A box of a size."), null),
                help.member(7, "events", 42, "OnRead", "ПриЧтении",
                    parameter("", 0, "Cancel", "Stops it.") + section("description", "Called on reading."), null));
            String text = render(true, null, "all", false);
            assertTrue(text, text.contains("### Constructor 1\n\nAn empty box.\n\n*No parameters*\n"));
            assertTrue(text, text.contains(
                "### Constructor 2\n\nA box of a size.\n\n**Parameters:**\n- `Size` - *optional*\n  The first size.\n"));
            assertTrue(text, text.contains("### Constructor 3\n\n**Parameters:**\n- `Size` - *optional*\n\n"));
            assertTrue(text, text.contains("### OnRead / ПриЧтении\n\nCalled on reading.\n\n**Parameters:**\n"
                + "- `Cancel` - *optional*\n  Stops it.\n"));
        }
    }

    @Test
    public void onlyAFailedReadIsReported() throws Exception
    {
        methods.add(method("Fetch", "Получить", 11, params("Filter", "Отбор")));
        methods.add(method("Count", "Количество", 12, params("Kind", "Вид")));
        String model = render(false, null, "all", false);
        try (PlatformHelpFixture help = new PlatformHelpFixture())
        {
            help.type(7, "Mailbox", "Ящик", help.member(7, "methods", 11, "Fetch", "Получить", null, null),
                help.member(7, "methods", 12, "Count", "Количество", parameter("", 0, "Kind", "The kind."), null));
            String unwritten = render(true, null, "all", false);
            assertEquals("a page not written in this language is an absent text",
                model.replace("- `Kind` - *optional*\n", "- `Kind` - *optional*\n  The kind.\n"), unwritten);

            help.unreadable(7, "methods", 11, "Fetch", new IOException("damaged"));
            assertEquals("the other pages are still read", unwritten + "\n" + NOTE + "\n",
                render(true, null, "all", false));
        }
        try (PlatformHelpFixture help = new PlatformHelpFixture())
        {
            help.treeFailure = new IOException("damaged");
            // The platform's reader reports a broken tree to the log of its own bundle and answers an empty one.
            assertEquals(model + "\n" + NOTE + "\n", render(true, null, "all", false));
        }
    }

    @Test
    public void aLongTextIsWholeOnlyForTheMemberNamedExactly() throws Exception
    {
        String items = "<li>an encoding name;</li>".repeat(200);
        methods.add(method("Read", "Читать", 51, params("Encoding", "Кодировка")));
        methods.add(method("ReadLine", "ЧитатьСтроку", 52, params("Encoding", "Кодировка")));
        try (PlatformHelpFixture help = new PlatformHelpFixture())
        {
            String page = parameter("", 0, "Encoding", "<ul>" + items + "</ul>");
            String pageRu = parameter("", 0, "Кодировка", "<ul>" + items + "</ul>");
            help.type(7, "Mailbox", "Ящик", help.member(7, "methods", 51, "Read", "Читать", page, pageRu),
                help.member(7, "methods", 52, "ReadLine", "ЧитатьСтроку", page, pageRu));

            String all = render(true, null, "all", false);
            assertTrue(all, all.contains("characters. For the full text pass `memberName='Read'`.*\n"));
            assertTrue(all, all.contains("characters. For the full text pass `memberName='ReadLine'`.*\n"));
            assertTrue("two bounded texts, got " + all.length(), all.length() < 2 * 2600);

            String one = render(true, " read ", "all", false);
            assertFalse(one, one.contains("pass `memberName='Read'`"));
            assertTrue("a part of the name is not the name", one.contains("pass `memberName='ReadLine'`"));
            assertEquals(200, one.substring(0, one.indexOf("### ReadLine")).split("an encoding name;", -1).length - 1);

            String ru = render(true, "ЧитатьСтроку", "all", true);
            assertFalse(ru, ru.contains("*Cut: "));
            assertTrue(render(true, null, "all", true).contains("pass `memberName='Читать'`.*"));
        }
    }

    @Test
    public void conciseReadsNothing() throws Exception
    {
        methods.add(method("Fetch", "Получить", 11, params("Filter", "Отбор")));
        try (PlatformHelpFixture help = new PlatformHelpFixture())
        {
            help.type(7, "Mailbox", "Ящик", help.member(7, "methods", 11, "Fetch", "Получить",
                parameter("", 0, "Filter", "The keys."), null));
            String text = render(false, null, "all", false);
            assertFalse(text, text.contains("The keys."));
            assertEquals(0, help.reads.get());

            render(true, null, "all", false);
            assertEquals("the tree, the type's page and the method's page, each once", 3, help.reads.get());
        }
    }

    @Test
    public void aDeprecatedTwinDoesNotHideTheCurrentFunction()
    {
        Method twin = method("Unload", "Выгрузить", 61, params());
        twin.setDeprecatedSince("8.2.10");
        Method current = method("Unload", "Выгрузить", 61, params("Filter", "Отбор"));
        Method retired = method("Old", "Старый", 62, params("Kind", "Вид"));
        retired.setDeprecatedSince("8.3.1");
        IEObjectProvider provider = mock(IEObjectProvider.class);
        when(provider.getEObjectDescriptions(null)).thenReturn(List.of(
            EObjectDescription.create("Unload", twin), EObjectDescription.create("Unload", current),
            EObjectDescription.create("Old", retired)));
        assertSame(current, PlatformBuiltinLookup.findBuiltinMethod(provider, "unload", null,
            new PlatformNameIndex("unload")));
        assertSame("a function that has only a deprecated entry is still found", retired,
            PlatformBuiltinLookup.findBuiltinMethod(provider, "Old", null, new PlatformNameIndex("Old")));
    }

    private String render(boolean detailed, String memberName, String memberType, boolean russian)
    {
        return PlatformTypeMarkdown.buildTypeDocumentation(
            new PlatformTypeLookup.DocumentedType(type(), null, null), Version.V8_3_27,
            new PlatformMemberFilter("Mailbox", memberName), memberType, 50, russian, detailed);
    }

    private Type type()
    {
        Type type = mock(Type.class);
        ContextDef context = mock(ContextDef.class);
        when(type.getName()).thenReturn("Mailbox");
        when(type.getNameRu()).thenReturn("Ящик");
        when(type.getContextDef()).thenReturn(context);
        when(type.getCtors()).thenReturn(ctors);
        when(type.getEvents()).thenReturn(events);
        when(context.allMethods()).thenReturn(methods);
        when(context.allProperties()).thenReturn(properties);
        return type;
    }

    private static Method method(String name, String nameRu, int code, ParamSet... signatures)
    {
        Method method = McoreFactory.eINSTANCE.createMethod();
        named(method, name, nameRu, code, signatures);
        return method;
    }

    private static void named(AbstractMethod member, String name, String nameRu, int code, ParamSet... signatures)
    {
        member.setName(name);
        member.setNameRu(nameRu);
        member.setCode(code);
        member.getParamSet().addAll(List.of(signatures));
    }

    private static Property property(String name, String nameRu, int code)
    {
        Property property = McoreFactory.eINSTANCE.createProperty();
        property.setName(name);
        property.setNameRu(nameRu);
        property.setCode(code);
        return property;
    }

    /** One signature from pairs of an English and a Russian parameter name. */
    private static ParamSet params(String... names)
    {
        ParamSet params = McoreFactory.eINSTANCE.createParamSet();
        for (int i = 0; i < names.length; i += 2)
        {
            Parameter parameter = McoreFactory.eINSTANCE.createParameter();
            parameter.setName(names[i]);
            parameter.setNameRu(names[i + 1]);
            parameter.setDefaultValue(true);
            params.getParams().add(parameter);
        }
        return params;
    }
}
