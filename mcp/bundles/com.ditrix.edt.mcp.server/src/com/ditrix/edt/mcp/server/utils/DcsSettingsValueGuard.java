/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsParameterChecks.hasExpectedType;
import static com.ditrix.edt.mcp.server.utils.DcsParameterChecks.outputParameterValue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsProjection.UntypedProjection;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsValueWriter.FieldResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.openParseScope;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.withNamedColors;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsValues.STORED_VALUE_PATH;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.core.LocalString;
import com._1c.g5.v8.dt.dcs.model.core.Presentation;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.mcore.AutoColor;
import com._1c.g5.v8.dt.mcore.Color;
import com._1c.g5.v8.dt.mcore.ColorRef;
import com._1c.g5.v8.dt.mcore.ColorValue;
import com._1c.g5.v8.dt.mcore.FontValue;
import com._1c.g5.v8.dt.mcore.Value;
import com.google.gson.JsonElement;

/** Checks that a stored parameter value can be rebuilt without loss. */
final class DcsSettingsValueGuard
{
    private DcsSettingsValueGuard() {}

    static String typedValueRefusalScoped(Value declared, Value stored,
        DcsPresentationParser.LanguageContext languages, StyleValueBuilder.NamedColorResolver namedColors)
    {
        DcsPresentationParser.LanguageContext dryRun = languages == null ? null : languages.dryRun();
        return parameterValueRefusal(declared, stored, namedColors,
            body -> DcsSettingsValueWriter.typedParameterValue(body, declared, dryRun, STORED_VALUE_PATH));
    }

    /** Holder-specific writers share the stored-value projection and losslessness checks. */
    private static String parameterValueRefusal(Value declared, Value stored,
        StyleValueBuilder.NamedColorResolver namedColors,
        java.util.function.Function<JsonElement, ValueResult> writer)
    {
        if (stored == null) return "the stored value is null"; //$NON-NLS-1$
        if (!hasExpectedType(declared, stored)) return typedValueTypeRefusal(declared, stored);
        if (declared instanceof FontValue)
        {
            return StyleValueBuilder.fontRefusal(((FontValue)stored).getValue());
        }
        Color color = stored instanceof ColorValue value ? value.getValue() : null;
        if (color instanceof ColorRef ref)
        {
            return DcsTypedBodies.colorReferenceRefusal(ref, namedColors, writer);
        }
        if (color instanceof AutoColor)
        {
            return "an AutoColor is saved as #000000; restate it as {color:{red:0,green:0,blue:0}} " //$NON-NLS-1$
                + "or use action=update"; //$NON-NLS-1$
        }
        List<JsonElement> bodies = DcsTypedBodies.typedBodies(stored);
        if (bodies.isEmpty())
        {
            return stored instanceof ColorValue
                ? "the color writer needs auto, a ColorDef or a ColorRef with a referent" //$NON-NLS-1$
                : DcsSettingsProjection.untypedProjection(stored).refusal();
        }
        return withNamedColors(namedColors, () -> rebuildRefusal(stored, bodies, writer));
    }

    static String presentationValueRefusal(LocalString stored, DcsPresentationParser.LanguageContext languages)
    {
        DcsPresentationParser.LanguageContext dryRun = languages == null ? null : languages.dryRun();
        return rebuildRefusal(stored, DcsTypedBodies.typedBodies(stored), raw -> {
            DcsPresentationParser.ParseResult parsed = DcsPresentationParser.parse(raw, dryRun, STORED_VALUE_PATH);
            if (!parsed.isSuccess()) return ValueResult.failure(parsed.error());
            Presentation built = DcsPresentationParser.build(parsed.plan());
            return ValueResult.success(built == null ? null : built.getLocalValue());
        });
    }

    /** Passes when one projected body rebuilds an equal value; otherwise names the first failure. */
    private static String rebuildRefusal(Value stored, List<JsonElement> bodies,
        java.util.function.Function<JsonElement, ValueResult> writer)
    {
        String refusal = null;
        for (JsonElement body : bodies)
        {
            ValueResult rebuilt = writer.apply(body);
            if (rebuilt.error == null && EcoreUtil.equals(rebuilt.value, stored)) return null;
            if (refusal == null)
            {
                refusal = rebuilt.error != null ? "the writer refuses its body: " + rebuilt.error //$NON-NLS-1$
                    : "the writer would rebuild it as a different " + stored.eClass().getName() //$NON-NLS-1$
                        + ": a member no body can carry differs"; //$NON-NLS-1$
            }
        }
        return refusal;
    }

    private static String typedValueTypeRefusal(Value declared, Value stored)
    {
        return "declared " + declared.eClass().getName() + ", stored " //$NON-NLS-1$ //$NON-NLS-2$
            + stored.eClass().getName() + "; the typed writer requires the declared value type"; //$NON-NLS-1$
    }

    /** The same projection and equality check, through the output parameter's actual writer. */
    static String outputValueRefusal(DcsAvailableParameter declared, Value stored,
        DcsPresentationParser.LanguageContext languages, StyleValueBuilder.NamedColorResolver namedColors)
    {
        try (var scope = openParseScope())
        {
            DcsPresentationParser.LanguageContext dryRun = languages == null ? null : languages.dryRun();
            return parameterValueRefusal(declared.defValue(), stored, namedColors,
                body -> outputParameterValue(body, declared, dryRun, STORED_VALUE_PATH));
        }
    }

    static String fieldValueRefusal(Value stored)
    {
        return checkUntyped(stored, raw -> {
            FieldResult built = DcsSettingsValueWriter.fieldValue(raw, STORED_VALUE_PATH);
            return built.error == null ? ValueResult.success(built.value) : ValueResult.failure(built.error);
        });
    }

    static String periodBoundRefusal(Value stored)
    {
        return checkUntyped(stored, raw -> DcsStructureWriter.periodBoundValue(raw, STORED_VALUE_PATH));
    }

    /** The same inverse projection, judged by the exact slot writer including storage rules. */
    static String checkUntyped(Value stored,
        java.util.function.Function<JsonElement, ValueResult> writer)
    {
        try (var scope = openParseScope())
        {
            if (stored == null) return "the stored value is null"; //$NON-NLS-1$
            UntypedProjection projected = DcsSettingsProjection.untypedProjection(stored);
            if (projected.body() == null) return projected.refusal();
            return rebuildRefusal(stored, List.of(projected.body()), writer);
        }
    }
}
