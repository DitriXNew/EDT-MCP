/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.openParseScope;

import com._1c.g5.v8.dt.mcore.Value;
import com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.ValueResult;
import com.google.gson.JsonElement;

/** Scoped conversion and losslessness checks shared by schema and settings values. */
final class DcsSettingsValues
{
    private DcsSettingsValues()
    {
        // Utility class
    }

    /** Inverse bodies use the same ValueSpec projection as the losslessness guard. */
    static JsonElement valueSpec(Value value)
    {
        return DcsSettingsProjection.untypedProjection(value).body();
    }

    /** {@link #typedValueRefusal(Value, Value, DcsPresentationParser.LanguageContext)} with no language context. */
    static String typedValueRefusal(Value declared, Value stored)
    {
        return typedValueRefusal(declared, stored, null);
    }

    /**
     * The replace guard's question, put to the typed writer itself: is there a body that
     * typedParameterValue accepts and that rebuilds exactly the stored value? The stored value is
     * projected to the body forms the writer reads and run through the writer in a dry run, with the
     * same declared type and the same languages; the rebuilt value must then equal the stored one.
     * So every content rule the writer applies - a declared language, the RGB range, a non-empty
     * name or expression - is the guard's rule too, and a member no body can carry refuses instead of
     * being dropped.
     *
     * <p>Two value forms keep their own rules: a font is judged by
     * {@link StyleValueBuilder#fontRefusal}, and a color reference by the name it writes - see
     * {@link DcsTypedBodies#colorReferenceRefusal}.</p>
     */
    static String typedValueRefusal(Value declared, Value stored,
        DcsPresentationParser.LanguageContext languages)
    {
        return typedValueRefusal(declared, stored, languages, null);
    }

    /**
     * {@link #typedValueRefusal(Value, Value, DcsPresentationParser.LanguageContext)} run with the
     * mutation's named-color resolver, so a stored color reference is restated the way the writer
     * would build it.
     */
    static String typedValueRefusal(Value declared, Value stored,
        DcsPresentationParser.LanguageContext languages, StyleValueBuilder.NamedColorResolver namedColors)
    {
        try (var scope = openParseScope())
        {
            return DcsSettingsValueGuard.typedValueRefusalScoped(declared, stored, languages, namedColors);
        }
    }

    /**
     * The untyped writer's own verdict on a stored value: DcsSettingsValueWriter.value() - the parser every untyped
     * ValueSpec slot uses - must rebuild it exactly from its {kind, value} form.
     */
    static String untypedValueRefusal(Value stored)
    {
        return DcsSettingsValueGuard.checkUntyped(stored,
            raw -> DcsSettingsValueWriter.value(raw, STORED_VALUE_PATH));
    }

    /** Where a dry-run error says the projected body came from. */
    static final String STORED_VALUE_PATH = "value"; //$NON-NLS-1$

    /** Shared schema/settings seam for a ValueSpec constrained by a declared platform value type. */
    static ValueResult buildTypedParameterValue(JsonElement raw, Value expected,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        try (var scope = openParseScope())
        {
            return DcsSettingsValueWriter.typedParameterValue(raw, expected, languages, path);
        }
    }

    /** Shared schema/settings seam for an unconstrained ValueSpec. */
    static ValueResult buildValue(JsonElement raw, String path)
    {
        try (var scope = openParseScope())
        {
            return DcsSettingsValueWriter.value(raw, path);
        }
    }
}
