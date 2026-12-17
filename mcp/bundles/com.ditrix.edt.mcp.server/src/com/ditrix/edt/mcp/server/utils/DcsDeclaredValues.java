/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMember;

import java.util.HashSet;
import java.util.Set;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com.google.gson.JsonElement;

/** Matches a ValueSpec to its declared schema type for both writing and round-trip checks. */
final class DcsDeclaredValues
{
    private static final String STRING = "string"; //$NON-NLS-1$
    private static final String NUMBER = "number"; //$NON-NLS-1$
    private static final String BOOLEAN = "boolean"; //$NON-NLS-1$

    private DcsDeclaredValues() {}

    static ValueBuildResult declaredValue(JsonElement raw, TypeDescription declared,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (declared == null)
        {
            DcsSettingsWriter.ValueResult value = DcsSettingsValues.buildValue(raw, path);
            return value.error == null ? ValueBuildResult.success(value.value)
                : ValueBuildResult.failure(value.error);
        }
        Value expected = expectedValue(declared, raw);
        if (expected == null)
            return ValueBuildResult.failure("Value at '" + path //$NON-NLS-1$
                + "' cannot be mapped to the declared valueType. Supported declared default/available " //$NON-NLS-1$
                + "types are String, Number, Boolean, Date, StandardPeriod, and Null/Undefined; change the ValueSpec " //$NON-NLS-1$
                + "or remove this member."); //$NON-NLS-1$
        DcsSettingsWriter.ValueResult value = DcsSettingsValues.buildTypedParameterValue(raw,
            expected, languages, path);
        return value.error == null ? ValueBuildResult.success(value.value)
            : ValueBuildResult.failure(value.error);
    }

    /** Restates a schema default/available value through the same declared-value writer. */
    static String declaredValueRefusal(TypeDescription declared, Value stored,
        DcsPresentationParser.LanguageContext languages)
    {
        DcsPresentationParser.LanguageContext dryRun = languages == null ? null : languages.dryRun();
        return DcsSettingsValueGuard.checkUntyped(stored, raw -> {
            ValueBuildResult built = declaredValue(raw, declared, dryRun, "value"); //$NON-NLS-1$
            return built.error == null ? DcsSettingsWriter.ValueResult.success(built.value)
                : DcsSettingsWriter.ValueResult.failure(built.error);
        });
    }

    private static Value expectedValue(TypeDescription declared, JsonElement raw)
    {
        String kind = raw != null && raw.isJsonObject()
            ? stringMember(raw.getAsJsonObject(), "kind") : null; //$NON-NLS-1$
        if (kind == null) return null;
        String canonical = kind.toLowerCase(java.util.Locale.ROOT);
        boolean allowed = declaredTypeNames(declared).contains(canonical);
        if (!allowed)
        {
            allowed = STRING.equals(canonical) && declared.getStringQualifiers() != null
                || NUMBER.equals(canonical) && declared.getNumberQualifiers() != null
                || "date".equals(canonical) && declared.getDateQualifiers() != null; //$NON-NLS-1$
        }
        if (!allowed) return null;
        return prototype(canonical);
    }

    private static Value prototype(String canonical)
    {
        switch (canonical)
        {
            case STRING: return McoreFactory.eINSTANCE.createStringValue();
            case NUMBER: return McoreFactory.eINSTANCE.createNumberValue();
            case BOOLEAN: return McoreFactory.eINSTANCE.createBooleanValue();
            case "date": return McoreFactory.eINSTANCE.createDateValue(); //$NON-NLS-1$
            case "null": return McoreFactory.eINSTANCE.createNullValue(); //$NON-NLS-1$
            case "standardperiod": return McoreFactory.eINSTANCE.createStandardPeriodValue(); //$NON-NLS-1$
            default: return null;
        }
    }

    /** A resolved platform type is a proxy whose URI carries no name; EDT's resolver names it. */
    private static boolean isStandardPeriod(TypeItem type)
    {
        try
        {
            return "StandardPeriod".equals(McoreUtil.getTypeName(type)); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }

    private static Set<String> declaredTypeNames(TypeDescription declared)
    {
        Set<String> result = new HashSet<>();
        for (TypeItem type : declared.getTypes())
        {
            String name = type.getName();
            String normalized;
            if (name == null && type.eIsProxy())
            {
                normalized = EcoreUtil.getURI(type).toString().toLowerCase(java.util.Locale.ROOT);
            }
            else if (name == null)
            {
                normalized = ""; //$NON-NLS-1$
            }
            else
            {
                normalized = name.toLowerCase(java.util.Locale.ROOT);
            }
            result.add(normalized);
            if (normalized.endsWith("/standardperiod") || normalized.endsWith("#standardperiod")
                || normalized.equals("стандартныйпериод") || isStandardPeriod(type)) result.add("standardperiod");
            addPrimitiveTypes(normalized, result);
        }
        return result;
    }

    private static void addPrimitiveTypes(String normalized, Set<String> result)
    {
        if (normalized.contains(STRING)) result.add(STRING);
        if (normalized.contains(NUMBER) || normalized.contains("decimal")) result.add(NUMBER); //$NON-NLS-1$
        if (normalized.contains(BOOLEAN)) result.add(BOOLEAN);
        if (normalized.contains("date")) result.add("date"); //$NON-NLS-1$ //$NON-NLS-2$
        if (normalized.contains("null") || normalized.contains("undefined")) result.add("null"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    static final class ValueBuildResult
    {
        final Value value; final String error;
        private ValueBuildResult(Value value, String error) { this.value = value; this.error = error; }
        static ValueBuildResult success(Value value) { return new ValueBuildResult(value, null); }
        static ValueBuildResult failure(String error) { return new ValueBuildResult(null, error); }
    }
}
