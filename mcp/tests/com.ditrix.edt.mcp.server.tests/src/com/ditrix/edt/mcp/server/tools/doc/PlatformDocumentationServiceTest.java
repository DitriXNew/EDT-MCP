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
import static org.mockito.Mockito.when;

import org.eclipse.emf.common.util.BasicEList;
import org.eclipse.emf.common.util.EList;
import org.junit.Test;

import com._1c.g5.v8.dt.mcore.Ctor;
import com._1c.g5.v8.dt.mcore.Event;
import com._1c.g5.v8.dt.mcore.Method;
import com._1c.g5.v8.dt.mcore.ParamSet;
import com._1c.g5.v8.dt.mcore.Parameter;
import com._1c.g5.v8.dt.mcore.TypeItem;

/** Renderer regressions for issue #1009; no live platform lookup is needed. */
public class PlatformDocumentationServiceTest
{
    private static final String MODEL_OUT = " - *out (per platform model; may be inaccurate)*"; //$NON-NLS-1$

    @Test
    public void requiredParameterQualifiesOnlyTheTrueModelFlagInBothLanguages() throws Exception
    {
        for (boolean out : new boolean[] {false, true})
        {
            Parameter param = parameter(out, false);
            String suffix = (out ? MODEL_OUT : "") + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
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
            String suffix = " - *optional*" + (out ? MODEL_OUT : "") + "\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertEquals("- `Value` (String)" + suffix, renderParameter(param, false)); //$NON-NLS-1$
            assertEquals("- `Значение` (Строка)" + suffix, renderParameter(param, true)); //$NON-NLS-1$
        }
    }

    @Test
    public void builtinKeepsOverloadsAndReturnTypesWithQualifiedDirectionHints() throws Exception
    {
        Method method = method();
        EList<ParamSet> overloads = list(paramSet(false), paramSet(true));
        when(method.getParamSet()).thenReturn(overloads);
        String result = (String) invoke("buildBuiltinMethodDocumentation", //$NON-NLS-1$
            new Class<?>[] {Method.class, boolean.class}, method, false);
        assertTrue(result.contains("# Find / Найти")); //$NON-NLS-1$
        assertTrue(result.contains("### Overload 1")); //$NON-NLS-1$
        assertTrue(result.contains("### Overload 2")); //$NON-NLS-1$
        assertTrue(result.contains("- `Value` (String)" + MODEL_OUT + "\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.contains("- `Value` (String) - *optional*" + MODEL_OUT + "\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.contains("**Returns:** String")); //$NON-NLS-1$
        assertFalse(result.contains("*out*")); //$NON-NLS-1$
    }

    @Test
    public void methodKeepsParametersAndReturnsWithQualifiedDirectionHints() throws Exception
    {
        StringBuilder result = new StringBuilder();
        invoke("appendMethodDocumentation", //$NON-NLS-1$
            new Class<?>[] {StringBuilder.class, Method.class, boolean.class, PlatformHelpService.class,
                String.class}, result, method(), true, PlatformHelpService.disabled(), "ValueTable"); //$NON-NLS-1$
        assertTrue(result.toString().contains("### Найти / Find")); //$NON-NLS-1$
        assertTrue(result.toString().contains("- `Значение` (Строка)" + MODEL_OUT + "\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.toString().contains("**Returns:** Строка")); //$NON-NLS-1$
        assertFalse(result.toString().contains("*out*")); //$NON-NLS-1$
    }

    @Test
    public void constructorKeepsOptionalParameterWithQualifiedDirectionHint() throws Exception
    {
        Ctor ctor = mock(Ctor.class);
        EList<Parameter> params = list(parameter(true, true));
        when(ctor.getParams()).thenReturn(params);
        StringBuilder result = new StringBuilder();
        invoke("appendCtorDocumentation", //$NON-NLS-1$
            new Class<?>[] {StringBuilder.class, Ctor.class, int.class, boolean.class}, result, ctor, 1, false);
        assertTrue(result.toString().contains("### Constructor 1")); //$NON-NLS-1$
        assertTrue(result.toString().contains("- `Value` (String) - *optional*" + MODEL_OUT + "\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(result.toString().contains("*out*")); //$NON-NLS-1$
    }

    @Test
    public void eventKeepsParameterWithQualifiedDirectionHint() throws Exception
    {
        Event event = mock(Event.class);
        EList<ParamSet> params = list(paramSet(false));
        when(event.getName()).thenReturn("OnChange"); //$NON-NLS-1$
        when(event.getParamSet()).thenReturn(params);
        StringBuilder result = new StringBuilder();
        invoke("appendEventDocumentation", //$NON-NLS-1$
            new Class<?>[] {StringBuilder.class, Event.class, boolean.class}, result, event, false);
        assertTrue(result.toString().contains("### OnChange")); //$NON-NLS-1$
        assertTrue(result.toString().contains("- `Value` (String)" + MODEL_OUT + "\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(result.toString().contains("*out*")); //$NON-NLS-1$
    }

    @Test
    public void genuineInputStringOutputAndInputOnlyStrFindKeepModelProvenance() throws Exception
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
                    new Class<?>[] {Method.class, boolean.class}, method, russian);
                String name = russian ? param.getNameRu() : param.getName();
                String type = russian ? "Строка" : "String"; //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(result.contains("- `" + name + "` (" + type + ")" + MODEL_OUT + "\n")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                assertFalse(result.contains("*out*")); //$NON-NLS-1$
            }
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
