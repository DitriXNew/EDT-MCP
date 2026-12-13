// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EEnumLiteral;

import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Resolves single and multiple enum literals before a write. */
final class MetadataEnumPreparation
{
    private MetadataEnumPreparation() { }

    /**
     * Validates an {@code ENUM} property value against the feature's literals and, on success,
     * appends the prepared scalar change to {@code out}. Returns a JSON error listing the allowed
     * values on failure, or {@code null} on success. Extracted verbatim from {@link #prepare}.
     */
    static String prepareEnum(String name, String value, PropertyInfo info,
        List<PreparedChange> out)
    {
        EEnumLiteral literal = MetadataPropertyChoices.resolveEnumLiteral(info.feature, value);
        if (literal == null)
        {
            return ToolResult.error("'" + value + "' is not a valid value for '" + name //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Allowed: " + String.join(", ", info.allowedValues) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        out.add(MetadataValueChanges.scalar(info.feature, literal.getInstance()));
        return null;
    }

    /** Validate the native configuration's versioned enum before queuing any mutation (#1242). */
    static String prepareCompatibilityMode(Configuration config, Version runtime, String value,
        PropertyInfo info, List<PreparedChange> out)
    {
        // Protect the adopted value even if the project manager cannot classify the project during reload.
        if (config.getObjectBelonging() == ObjectBelonging.ADOPTED)
        {
            return ToolResult.error(ConfigurationRoot.notSettableMessage(info.name, true)).toJson();
        }
        List<String> allowed = ConfigurationRoot.compatibilityModes(config, runtime);
        if (allowed.isEmpty())
        {
            return ToolResult.error("Cannot determine the project's Runtime-Version for compatibilityMode. "
                + "Check the platform version in EDT and retry when the project is ready.").toJson();
        }
        EEnumLiteral literal = MetadataPropertyChoices.resolveEnumLiteral(info.feature, value);
        if (literal == null || !allowed.contains(literal.getLiteral()))
        {
            return ToolResult.error("'" + value + "' is not valid for compatibilityMode at Runtime-Version "
                + runtime + ". Allowed: " + String.join(", ", allowed) + ".").toJson();
        }
        CompatibilityMode mode = (CompatibilityMode)literal.getInstance();
        // ConfigurationCompatibilityModeComponent.commit rejects this downgrade in the EDT editor.
        if (mode != config.getCompatibilityMode() && mode.getValue() <= CompatibilityMode.VERSION8_314_VALUE
            && config.getDefaultSearchForm() != null)
        {
            return ToolResult.error("Clear defaultSearchForm in EDT before setting compatibilityMode to "
                + mode.getLiteral() + " or choose a mode above 8.3.14.").toJson();
        }
        out.add(MetadataValueChanges.scalar(info.feature, mode));
        return null;
    }

    /**
     * Validates a {@code MANY_ENUM} property and queues a whole-list replacement. A JSON array of
     * literal strings is canonical; a bare string is accepted as a one-element replacement. Every
     * literal is resolved by the same case-insensitive resolver as scalar {@code ENUM}.
     */
    static String prepareManyEnum(String name, JsonObject prop, PropertyInfo info,
        List<PreparedChange> out)
    {
        JsonElement raw = prop.get(KEY_VALUE);
        List<JsonElement> elements = new ArrayList<>();
        boolean arrayInput = raw != null && raw.isJsonArray();
        if (arrayInput)
        {
            for (JsonElement element : raw.getAsJsonArray())
            {
                elements.add(element);
            }
        }
        else if (raw != null && raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isString())
        {
            elements.add(raw);
        }
        else
        {
            return invalidManyEnumShape(name, raw, -1);
        }

        return resolveEnumValues(name, info, out, elements, arrayInput);
    }

    private static String resolveEnumValues(String name, PropertyInfo info, List<PreparedChange> out,
        List<JsonElement> elements, boolean arrayInput)
    {
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < elements.size(); i++)
        {
            JsonElement element = elements.get(i);
            if (element == null || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isString())
            {
                return invalidManyEnumShape(name, element, i);
            }
            String value = element.getAsString();
            EEnumLiteral literal = MetadataPropertyChoices.resolveEnumLiteral(info.feature, value);
            if (literal == null)
            {
                String offender = arrayInput ? "Element at index " + i + " ('" + value + "')" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    : "'" + value + "'"; //$NON-NLS-1$ //$NON-NLS-2$
                return ToolResult.error(offender + " is not a valid value for '" + name //$NON-NLS-1$
                    + "'. Allowed: " + String.join(", ", info.allowedValues) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            values.add(literal.getInstance());
        }
        out.add(MetadataCollectionChanges.manyEnum(info.feature, values));
        return null;
    }

    /** A shape refusal that quotes the bad JSON and states both accepted replacement forms. */
    static String invalidManyEnumShape(String name, JsonElement badValue, int index)
    {
        String location = index >= 0 ? " at index " + index : ""; //$NON-NLS-1$ //$NON-NLS-2$
        String rendered = badValue == null ? "missing" : badValue.toString(); //$NON-NLS-1$
        return ToolResult.error("Invalid value" + location + " for '" + name + "': " + rendered //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ". Expected a JSON array of enum literal strings, e.g. [\"PersonalComputer\"], " //$NON-NLS-1$
            + "or a bare enum literal string as shorthand for a one-element replacement.").toJson(); //$NON-NLS-1$
    }
}
