/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import org.eclipse.emf.common.util.BasicEList;
import org.eclipse.emf.common.util.EList;
import org.junit.Test;

import com._1c.g5.v8.dt.mcore.ContextDef;
import com._1c.g5.v8.dt.mcore.Ctor;
import com._1c.g5.v8.dt.mcore.Event;
import com._1c.g5.v8.dt.mcore.Method;
import com._1c.g5.v8.dt.mcore.ParamSet;
import com._1c.g5.v8.dt.mcore.Parameter;
import com._1c.g5.v8.dt.mcore.Property;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.platform.doc.PlatformDocPage;
import com._1c.g5.v8.dt.platform.doc.PlatformDocProvider;
import com._1c.g5.v8.dt.platform.doc.PlatformDocTree;
import com._1c.g5.v8.dt.platform.doc.PlatformDocTreeNode;
import com._1c.g5.v8.dt.platform.version.Version;

/** Renderer regressions for issue #1009; no live platform lookup is needed. */
public class PlatformDocumentationServiceTest
{
    private static String filtered(String query, String kind, boolean russian)
    {
        Type type = mock(Type.class);
        ContextDef context = mock(ContextDef.class);
        Property property = mock(Property.class);
        when(type.getName()).thenReturn("ValueTable");
        when(type.getNameRu()).thenReturn("ТаблицаЗначений");
        when(type.getContextDef()).thenReturn(context);
        when(property.getName()).thenReturn("Columns");
        when(property.getNameRu()).thenReturn("Колонки");
        EList<Ctor> ctors = list(mock(Ctor.class));
        EList<Method> methods = list(method());
        when(type.getCtors()).thenReturn(ctors);
        when(context.allMethods()).thenReturn(methods);
        when(context.allProperties()).thenReturn(list(property));
        return new PlatformDocumentationService().buildTypeDocumentation(
            new PlatformDocumentationService.DocumentedType(type, null, null), Version.LATEST,
            new PlatformDocumentationService.MemberFilter("ValueTable", query), kind, 1, russian, false);
    }

    @Test
    public void propertyMissSuggestsOnlyPropertiesInEitherLanguage()
    {
        for (String[] spelling : new String[][] {{"Colums", "Columns"}, {"Колонко", "Колонки"}})
        {
            String result = filtered(spelling[0], "property", true);
            assertTrue(result, PlatformDocumentationService.isNotFoundBanner(result));
            assertTrue(result, result.contains("Member not found on ValueTable (property): " + spelling[0]));
            assertTrue(result, result.contains("Did you mean: " + spelling[1]));
            assertFalse(result, result.contains("Find"));
        }
    }

    @Test
    public void unnamedConstructorsCannotConsumeFilteredLimitOrHideMiss()
    {
        String hit = filtered("аЙт", "all", false);
        assertTrue(hit, hit.contains("### Find"));
        assertFalse(hit, hit.contains("## Constructors"));
        assertFalse(hit, hit.contains("## Properties"));
        assertTrue(filtered("fIN", "ALL", true).contains("### Найти"));
        assertTrue(PlatformDocumentationService.isNotFoundBanner(filtered("Missing", "all", true)));
        assertTrue(filtered(null, "constructor", false).contains("### Constructor 1"));
        assertTrue(filtered("", "all", false).contains("### Constructor 1"));
    }

    @Test
    public void missingKindHasNoSuggestionsFromUnrelatedSections()
    {
        String result = filtered("Find", "event", false);
        assertTrue(result, com.ditrix.edt.mcp.server.protocol.ToolResult.isErrorPayload(result));
        assertTrue(result, result.contains("Member not found on ValueTable (event): Find"));
        assertTrue(result, result.contains("change memberType"));
    }

    @Test
    public void requiredParameterOmitsDirectionForEitherFlagInBothLanguages() throws Exception
    {
        for (boolean out : new boolean[] {false, true})
        {
            Parameter param = parameter(out, false);
            String suffix = "\n"; //$NON-NLS-1$
            assertEquals("- `Value` (String)" + suffix, renderParameter(param, false)); //$NON-NLS-1$
            assertEquals("- `Значение` (Строка)" + suffix, renderParameter(param, true)); //$NON-NLS-1$
        }
    }

    @Test
    public void optionalParameterKeepsItsMarkerForEitherFlag() throws Exception
    {
        for (boolean out : new boolean[] {false, true})
        {
            Parameter param = parameter(out, true);
            String suffix = " - *optional*\n"; //$NON-NLS-1$
            assertEquals("- `Value` (String)" + suffix, renderParameter(param, false)); //$NON-NLS-1$
            assertEquals("- `Значение` (Строка)" + suffix, renderParameter(param, true)); //$NON-NLS-1$
        }
    }

    @Test
    public void builtinKeepsOverloadsAndReturnTypesWithoutDirectionClaims() throws Exception
    {
        Method method = method();
        EList<ParamSet> overloads = list(paramSet(false), paramSet(true));
        when(method.getParamSet()).thenReturn(overloads);
        String result = (String) invoke("buildBuiltinMethodDocumentation", //$NON-NLS-1$
            new Class<?>[] {Method.class, boolean.class, PlatformHelpService.class},
            method, false, PlatformHelpService.disabled());
        assertTrue(result.contains("# Find / Найти")); //$NON-NLS-1$
        assertTrue(result.contains("### Overload 1")); //$NON-NLS-1$
        assertTrue(result.contains("### Overload 2")); //$NON-NLS-1$
        assertTrue(result.contains("- `Value` (String)\n")); //$NON-NLS-1$
        assertTrue(result.contains("- `Value` (String) - *optional*\n")); //$NON-NLS-1$
        assertTrue(result.contains("**Returns:** String")); //$NON-NLS-1$
        assertFalse(result.contains("*out")); //$NON-NLS-1$
    }

    @Test
    public void methodKeepsParametersAndReturnsWithoutDirectionClaims() throws Exception
    {
        StringBuilder result = new StringBuilder();
        invoke("appendMethodDocumentation", //$NON-NLS-1$
            new Class<?>[] {StringBuilder.class, Method.class, boolean.class, PlatformHelpService.class,
                String.class}, result, method(), true, PlatformHelpService.disabled(), "ValueTable"); //$NON-NLS-1$
        assertTrue(result.toString().contains("### Найти / Find")); //$NON-NLS-1$
        assertTrue(result.toString().contains("- `Значение` (Строка)\n")); //$NON-NLS-1$
        assertTrue(result.toString().contains("**Returns:** Строка")); //$NON-NLS-1$
        assertFalse(result.toString().contains("*out")); //$NON-NLS-1$
    }

    @Test
    public void constructorKeepsOptionalParameterWithoutDirectionClaims() throws Exception
    {
        Ctor ctor = mock(Ctor.class);
        EList<Parameter> params = list(parameter(true, true));
        when(ctor.getParams()).thenReturn(params);
        StringBuilder result = new StringBuilder();
        invoke("appendCtorDocumentation", //$NON-NLS-1$
            new Class<?>[] {StringBuilder.class, Ctor.class, int.class, boolean.class}, result, ctor, 1, false);
        assertTrue(result.toString().contains("### Constructor 1")); //$NON-NLS-1$
        assertTrue(result.toString().contains("- `Value` (String) - *optional*\n")); //$NON-NLS-1$
        assertFalse(result.toString().contains("*out")); //$NON-NLS-1$
    }

    @Test
    public void eventKeepsParameterWithoutDirectionClaims() throws Exception
    {
        Event event = mock(Event.class);
        EList<ParamSet> params = list(paramSet(false));
        when(event.getName()).thenReturn("OnChange"); //$NON-NLS-1$
        when(event.getParamSet()).thenReturn(params);
        StringBuilder result = new StringBuilder();
        invoke("appendEventDocumentation", //$NON-NLS-1$
            new Class<?>[] {StringBuilder.class, Event.class, boolean.class}, result, event, false);
        assertTrue(result.toString().contains("### OnChange")); //$NON-NLS-1$
        assertTrue(result.toString().contains("- `Value` (String)\n")); //$NON-NLS-1$
        assertFalse(result.toString().contains("*out")); //$NON-NLS-1$
    }

    @Test
    public void genuineInputStringOutputAndInputOnlyStrFindOmitDirectionInBothLanguages() throws Exception
    {
        // EDT 8.3.27 sets out=true for both. The flag alone cannot distinguish their semantics.
        for (boolean russian : new boolean[] {false, true})
        {
            for (String function : new String[] {"InputString", "StrFind"}) //$NON-NLS-1$ //$NON-NLS-2$
            {
                Method method = method();
                when(method.getName()).thenReturn(function);
                when(method.getNameRu()).thenReturn(
                    "InputString".equals(function) ? "ВвестиСтроку" : "СтрНайти"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                Parameter param = parameter(true, false);
                when(param.getName()).thenReturn("InputString".equals(function) ? "String" : "Line"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                when(param.getNameRu()).thenReturn("Строка"); //$NON-NLS-1$
                ParamSet params = mock(ParamSet.class);
                EList<Parameter> parameters = list(param);
                EList<ParamSet> overloads = list(params);
                when(params.getParams()).thenReturn(parameters);
                when(method.getParamSet()).thenReturn(overloads);
                String result = (String)invoke("buildBuiltinMethodDocumentation", //$NON-NLS-1$
                    new Class<?>[] {Method.class, boolean.class, PlatformHelpService.class},
                    method, russian, PlatformHelpService.disabled());
                String name = russian ? param.getNameRu() : param.getName();
                String type = russian ? "Строка" : "String"; //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(result.contains("- `" + name + "` (" + type + ")\n")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                assertFalse(result.contains("*out")); //$NON-NLS-1$
            }
        }
    }

    @Test
    public void builtinDetailedIncludesLocalizedMethodParameterAndReturnProse() throws Exception
    {
        for (boolean russian : new boolean[] {false, true})
        {
            Method method = method();
            when(method.getName()).thenReturn("InputString"); //$NON-NLS-1$
            when(method.getNameRu()).thenReturn("ВвестиСтроку"); //$NON-NLS-1$
            Parameter output = method.getParamSet().get(0).getParams().get(0);
            when(output.getName()).thenReturn("String"); //$NON-NLS-1$
            when(output.getNameRu()).thenReturn("Строка"); //$NON-NLS-1$
            TypeItem returnType = mock(TypeItem.class);
            when(returnType.getName()).thenReturn("Boolean"); //$NON-NLS-1$
            when(returnType.getNameRu()).thenReturn("Булево"); //$NON-NLS-1$
            EList<TypeItem> returnTypes = list(returnType);
            when(method.getRetValType()).thenReturn(returnTypes);
            try (HelpFixture fixture = new HelpFixture(method))
            {
                String parameterName = russian ? "Строка" : "String"; //$NON-NLS-1$ //$NON-NLS-2$
                String methodText = russian ? "Открывает диалог ввода строки." : "Opens a string entry dialog."; //$NON-NLS-1$ //$NON-NLS-2$
                String parameterText = russian ? "В переменную помещается введенная строка." //$NON-NLS-1$
                    : "The variable is assigned the entered line."; //$NON-NLS-1$
                String returnText = russian ? "Признак ввода строки." : "Whether a line was entered."; //$NON-NLS-1$ //$NON-NLS-2$
                when(fixture.page.getValue("description")).thenReturn("<p>" + methodText + "</p>"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                when(fixture.page.getValue("parameter-0")).thenReturn(parameterName); //$NON-NLS-1$
                when(fixture.page.getValue("parameter-0-description")) //$NON-NLS-1$
                    .thenReturn("<p>" + parameterText + "</p>"); //$NON-NLS-1$ //$NON-NLS-2$
                when(fixture.page.getValue("return")).thenReturn(returnText); //$NON-NLS-1$
                String result = renderBuiltin(method, russian, fixture.help(russian));
                assertTrue(result.contains(methodText));
                assertTrue(result.contains("  " + parameterText + "\n")); //$NON-NLS-1$ //$NON-NLS-2$
                String returnTypeName = russian ? "Булево" : "Boolean"; //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(result.contains("**Returns:** " + returnTypeName + " - " + returnText)); //$NON-NLS-1$ //$NON-NLS-2$
                assertFalse(result.contains("<p>")); //$NON-NLS-1$
                assertFalse(result.contains("*out")); //$NON-NLS-1$
                verify(fixture.provider, times(1)).loadPage(fixture.path, Version.LATEST, russian ? "ru" : "en"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    @Test
    public void builtinConciseSkipsHelpReadsAndDropsAllProse() throws Exception
    {
        Method method = method();
        try (HelpFixture fixture = new HelpFixture(method))
        {
            String full = renderBuiltin(method, false, PlatformHelpService.disabled());
            verifyZeroInteractions(fixture.provider);
            java.lang.reflect.Method condense =
                com.ditrix.edt.mcp.server.tools.impl.GetPlatformDocumentationTool.class
                    .getDeclaredMethod("condense", String.class); //$NON-NLS-1$
            condense.setAccessible(true);
            String concise = (String)condense.invoke(null, full);
            assertTrue(concise.contains("# Find / Найти")); //$NON-NLS-1$
            assertTrue(concise.contains("**Category:** Built-in function")); //$NON-NLS-1$
            assertFalse(concise.contains("- `Value`")); //$NON-NLS-1$
            assertFalse(concise.contains("**Returns:**")); //$NON-NLS-1$
            assertTrue(concise.length() < full.length());
        }
    }

    @Test
    public void builtinMissingOrUnreadableHelpPreservesModelOnlyOutput() throws Exception
    {
        Method method = method();
        String expected = renderBuiltin(method, false, PlatformHelpService.disabled());
        try (HelpFixture fixture = new HelpFixture(method))
        {
            when(fixture.provider.loadPage(fixture.path, Version.LATEST, "en")).thenReturn(null); //$NON-NLS-1$
            assertEquals(expected, renderBuiltin(method, false, fixture.help(false)));
            when(fixture.provider.loadPage(fixture.path, Version.LATEST, "en")) //$NON-NLS-1$
                .thenThrow(new java.io.IOException("Unavailable help page")); //$NON-NLS-1$
            assertEquals(expected, renderBuiltin(method, false, fixture.help(false)));
        }
    }

    @Test
    public void builtinParameterProseRequiresMatchingDocumentedName() throws Exception
    {
        Method method = method();
        try (HelpFixture fixture = new HelpFixture(method))
        {
            when(fixture.page.getValue("parameter-0")).thenReturn("OtherParameter"); //$NON-NLS-1$ //$NON-NLS-2$
            when(fixture.page.getValue("parameter-0-description")).thenReturn("Wrong parameter prose"); //$NON-NLS-1$ //$NON-NLS-2$
            String expected = renderBuiltin(method, false, PlatformHelpService.disabled());
            assertEquals(expected, renderBuiltin(method, false, fixture.help(false)));
        }
    }

    @Test
    public void builtinOverloadProseStaysWithItsOwnParameter() throws Exception
    {
        Method method = method();
        EList<ParamSet> overloads = list(paramSet(false), paramSet(true));
        when(method.getParamSet()).thenReturn(overloads);
        try (HelpFixture fixture = new HelpFixture(method))
        {
            when(fixture.page.getValue("sv-0-parameter-0")).thenReturn("Value"); //$NON-NLS-1$ //$NON-NLS-2$
            when(fixture.page.getValue("sv-0-parameter-0-description")).thenReturn("First overload."); //$NON-NLS-1$ //$NON-NLS-2$
            when(fixture.page.getValue("sv-1-parameter-0")).thenReturn("Value"); //$NON-NLS-1$ //$NON-NLS-2$
            when(fixture.page.getValue("sv-1-parameter-0-description")).thenReturn("Second overload."); //$NON-NLS-1$ //$NON-NLS-2$
            String result = renderBuiltin(method, false, fixture.help(false));
            assertTrue(result.contains("- `Value` (String)\n  First overload.\n")); //$NON-NLS-1$
            assertTrue(result.contains("- `Value` (String) - *optional*\n  Second overload.\n")); //$NON-NLS-1$
            assertTrue(result.indexOf("First overload.") < result.indexOf("### Overload 2")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(result.indexOf("Second overload.") > result.indexOf("### Overload 2")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void builtinDocumentedReturnWithoutModelTypeIsExplicitlyAttributed() throws Exception
    {
        Method method = method();
        when(method.getRetValType()).thenReturn(new BasicEList<>());
        try (HelpFixture fixture = new HelpFixture(method))
        {
            when(fixture.page.getValue("return")).thenReturn("Documented result."); //$NON-NLS-1$ //$NON-NLS-2$
            String result = renderBuiltin(method, false, fixture.help(false));
            assertTrue(result.contains("**Returns (from the platform documentation):** Documented result.")); //$NON-NLS-1$
            assertFalse(result.contains("**Returns:**")); //$NON-NLS-1$
            when(fixture.page.getValue("return")).thenReturn(null); //$NON-NLS-1$
            when(method.isRetVal()).thenReturn(false);
            result = renderBuiltin(method, false, fixture.help(false));
            assertTrue(result.contains("*Procedure (no return value)*")); //$NON-NLS-1$
            assertFalse(result.contains("## Return Type")); //$NON-NLS-1$
        }
    }

    @Test
    public void builtinProseEscapesMarkdownWithoutChangingTheSignature() throws Exception
    {
        Method method = method();
        try (HelpFixture fixture = new HelpFixture(method))
        {
            when(fixture.page.getValue("description")).thenReturn("Use *literal* [value]."); //$NON-NLS-1$ //$NON-NLS-2$
            when(fixture.page.getValue("parameter-0")).thenReturn("Value"); //$NON-NLS-1$ //$NON-NLS-2$
            when(fixture.page.getValue("parameter-0-description")).thenReturn("Assign *text* [here]."); //$NON-NLS-1$ //$NON-NLS-2$
            String result = renderBuiltin(method, false, fixture.help(false));
            assertTrue(result.contains("Use \\*literal\\* \\[value\\].")); //$NON-NLS-1$
            assertTrue(result.contains("  Assign \\*text\\* \\[here\\].")); //$NON-NLS-1$
            assertTrue(result.contains("- `Value` (String)\n")); //$NON-NLS-1$
        }
    }

    private static String renderBuiltin(Method method, boolean russian, PlatformHelpService help) throws Exception
    {
        return (String)invoke("buildBuiltinMethodDocumentation", //$NON-NLS-1$
            new Class<?>[] {Method.class, boolean.class, PlatformHelpService.class}, method, russian, help);
    }

    /** Supplies an isolated syntax-helper tree/page; always restores the process-wide provider. */
    private static final class HelpFixture implements AutoCloseable
    {
        private final PlatformDocProvider provider = mock(PlatformDocProvider.class);
        private final PlatformDocPage page = mock(PlatformDocPage.class);
        private final String path = "SyntaxHelperContext/objects/Global context/methods/Test.html"; //$NON-NLS-1$
        private final java.lang.reflect.Field providerField;
        private final java.lang.reflect.Field resolvedField;
        private final Object previousProvider;
        private final boolean previousResolved;

        private HelpFixture(Method method) throws Exception
        {
            PlatformDocTreeNode root = mock(PlatformDocTreeNode.class);
            PlatformDocTreeNode global = mock(PlatformDocTreeNode.class);
            PlatformDocTreeNode catalog = mock(PlatformDocTreeNode.class);
            PlatformDocTreeNode member = mock(PlatformDocTreeNode.class);
            PlatformDocTree tree = mock(PlatformDocTree.class);
            when(tree.getRootNode()).thenReturn(root);
            when(root.getChildren()).thenReturn(java.util.List.of(global));
            when(global.getName("en")).thenReturn("Global context"); //$NON-NLS-1$ //$NON-NLS-2$
            when(global.getName("ru")).thenReturn("Глобальный контекст"); //$NON-NLS-1$ //$NON-NLS-2$
            when(global.getPath()).thenReturn("SyntaxHelperContext/objects/Global context.html"); //$NON-NLS-1$
            when(global.hasChildren()).thenReturn(true);
            when(global.getChildren()).thenReturn(java.util.List.of(catalog));
            when(catalog.getChildren()).thenReturn(java.util.List.of(member));
            when(catalog.getIsCatalog()).thenReturn(true);
            String name = method.getName();
            String nameRu = method.getNameRu();
            when(member.getElementName(false)).thenReturn(name);
            when(member.getElementName(true)).thenReturn(nameRu);
            when(member.getPath()).thenReturn(path);
            when(provider.getTree(Version.LATEST)).thenReturn(tree);
            when(provider.loadPage(path, Version.LATEST, "en")).thenReturn(page); //$NON-NLS-1$
            when(provider.loadPage(path, Version.LATEST, "ru")).thenReturn(page); //$NON-NLS-1$
            providerField = PlatformHelpService.class.getDeclaredField("provider"); //$NON-NLS-1$
            resolvedField = PlatformHelpService.class.getDeclaredField("providerResolved"); //$NON-NLS-1$
            providerField.setAccessible(true);
            resolvedField.setAccessible(true);
            previousProvider = providerField.get(null);
            previousResolved = resolvedField.getBoolean(null);
            providerField.set(null, provider);
            resolvedField.setBoolean(null, true);
        }

        private PlatformHelpService help(boolean russian)
        {
            return new PlatformHelpService(Version.LATEST, russian ? "ru" : "en"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        @Override
        public void close() throws Exception
        {
            providerField.set(null, previousProvider);
            resolvedField.setBoolean(null, previousResolved);
        }
    }

    private static Parameter parameter(boolean out, boolean optional)
    {
        Parameter param = mock(Parameter.class);
        EList<TypeItem> types = list(stringType());
        when(param.getName()).thenReturn("Value"); //$NON-NLS-1$
        when(param.getNameRu()).thenReturn("Значение"); //$NON-NLS-1$
        when(param.getType()).thenReturn(types);
        when(param.isDefaultValue()).thenReturn(optional);
        when(param.isOut()).thenReturn(out);
        return param;
    }

    private static TypeItem stringType()
    {
        TypeItem type = mock(TypeItem.class);
        when(type.getName()).thenReturn("String"); //$NON-NLS-1$
        when(type.getNameRu()).thenReturn("Строка"); //$NON-NLS-1$
        return type;
    }

    private static ParamSet paramSet(boolean optional)
    {
        ParamSet params = mock(ParamSet.class);
        EList<Parameter> parameters = list(parameter(true, optional));
        when(params.getParams()).thenReturn(parameters);
        return params;
    }

    private static Method method()
    {
        Method method = mock(Method.class);
        EList<ParamSet> params = list(paramSet(false));
        EList<TypeItem> types = list(stringType());
        when(method.getName()).thenReturn("Find"); //$NON-NLS-1$
        when(method.getNameRu()).thenReturn("Найти"); //$NON-NLS-1$
        when(method.isRetVal()).thenReturn(true);
        when(method.getParamSet()).thenReturn(params);
        when(method.getRetValType()).thenReturn(types);
        return method;
    }

    @SafeVarargs
    private static <T> EList<T> list(T... values)
    {
        return new BasicEList<>(java.util.List.of(values));
    }

    private static String renderParameter(Parameter param, boolean useRussian) throws Exception
    {
        StringBuilder result = new StringBuilder();
        invoke("appendParameterDocumentation", //$NON-NLS-1$
            new Class<?>[] {StringBuilder.class, Parameter.class, boolean.class}, result, param, useRussian);
        return result.toString();
    }

    private static Object invoke(String name, Class<?>[] signature, Object... args) throws Exception
    {
        java.lang.reflect.Method method = PlatformDocumentationService.class.getDeclaredMethod(name, signature);
        method.setAccessible(true);
        return method.invoke(new PlatformDocumentationService(), args);
    }
}
