/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.common.util.Enumerator;

import com._1c.g5.v8.dt.dcs.model.core.Presentation;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Resolves platform literals and enumerates available options. */
final class DcsSettingsEnums
{
    private DcsSettingsEnums() {}

    static String enumParameterLiteral(JsonElement raw)
    {
        if (isString(raw))
        {
            return raw.getAsString();
        }
        if (raw == null || !raw.isJsonObject())
        {
            return null;
        }
        JsonObject spec = raw.getAsJsonObject();
        if (spec.size() != 2) return null;
        JsonElement kind = spec.get(KEY_KIND);
        JsonElement value = spec.get("value"); //$NON-NLS-1$
        return isString(kind)
            && "string".equalsIgnoreCase(kind.getAsString()) //$NON-NLS-1$
            && isString(value)
                ? value.getAsString() : null;
    }

    private static boolean isString(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
    }

    static <T extends Enum<T> & Enumerator> EnumResult<T> enumValue(JsonObject body,
        String member, String path, T[] values)
    {
        String raw = optionalString(body, member, path);
        if (parseScratch().stringError != null)
        {
            return EnumResult.failure(parseScratch().stringError);
        }
        for (T value : values)
        {
            if (value.getLiteral().equalsIgnoreCase(raw) || value.getName().equalsIgnoreCase(raw)
                || value.name().equalsIgnoreCase(raw))
            {
                return EnumResult.success(value);
            }
        }
        List<String> allowed = new ArrayList<>();
        for (T value : values)
        {
            allowed.add(value.getLiteral());
        }
        return EnumResult.failure("Enum value '" + raw + "' for '" + path + "." + member //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' is invalid. Use one of the platform literals: " + String.join(", ", allowed) + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    static Enumerator findEnumerator(Enumerator sample, String raw)
    {
        if (sample == null) return null;
        Object[] values = sample.getClass().getEnumConstants();
        if (values == null) return null;
        for (Object candidate : values)
        {
            Enumerator value = (Enumerator)candidate;
            if (value.getLiteral().equalsIgnoreCase(raw) || value.getName().equalsIgnoreCase(raw)
                || candidate.toString().equalsIgnoreCase(raw))
            {
                return value;
            }
        }
        return null;
    }

    static String enumeratorValues(Enumerator sample)
    {
        List<String> result = enumeratorLiterals(sample);
        return result.isEmpty() ? "(none)" : String.join(", ", result); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static List<String> enumeratorLiterals(Enumerator sample)
    {
        if (sample == null) return Collections.emptyList();
        Object[] values = sample.getClass().getEnumConstants();
        if (values == null) return Collections.singletonList(sample.getLiteral());
        List<String> result = new ArrayList<>();
        for (Object candidate : values)
        {
            result.add(((Enumerator)candidate).getLiteral());
        }
        return Collections.unmodifiableList(result);
    }

    static String kindMustBe(JsonObject body, String path, String expected)
    {
        if (!body.has(KEY_KIND))
        {
            return null;
        }
        String kind = optionalString(body, KEY_KIND, path);
        if (parseScratch().stringError != null)
        {
            return parseScratch().stringError;
        }
        return expected.equalsIgnoreCase(kind) ? null
            : "Item kind '" + kind + "' at '" + path + "' collides with existing subtype '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + expected + "'. Keep kind='" + expected + "', or append a new item with upsert."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    static PresentationResult presentation(JsonElement element,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        DcsPresentationParser.ParseResult parsed = DcsPresentationParser.parse(element, languages, path);
        return parsed.isSuccess() ? PresentationResult.success(DcsPresentationParser.build(parsed.plan()))
            : PresentationResult.failure(parsed.error());
    }

    static final class PresentationResult
    {
        final Presentation value; final String error;
        private PresentationResult(Presentation value, String error) { this.value = value; this.error = error; }
        static PresentationResult success(Presentation value) { return new PresentationResult(value, null); }
        static PresentationResult failure(String error) { return new PresentationResult(null, error); }
    }

    static final class EnumResult<T>
    {
        final T value; final String error;
        private EnumResult(T value, String error) { this.value = value; this.error = error; }
        static <T> EnumResult<T> success(T value) { return new EnumResult<>(value, null); }
        static <T> EnumResult<T> failure(String error) { return new EnumResult<>(null, error); }
    }
}
