/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;
import java.util.Map;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.Structure;
import com._1c.g5.v8.dt.mcore.StructureProperty;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Applies additional settings properties and preserves existing structure members. */
final class DcsAdditionalProperties
{
    private DcsAdditionalProperties() {}

    static String applyRootOptions(DataCompositionSettings settings, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        String appearanceError = DcsSettingsHolders.applyRootAppearance(settings, body, action, languages, version, path);
        if (appearanceError != null) return appearanceError;
        String dataParametersError = DcsSettingsHolders.applyRootDataParameters(settings, body, action, languages, version, path);
        if (dataParametersError != null) return dataParametersError;
        String outputParametersError = DcsSettingsHolders.applyRootOutputParameters(settings, body, action, languages, version, path);
        if (outputParametersError != null) return outputParametersError;
        String userFieldsError = DcsSettingsHolders.applyRootUserFields(settings, body, action, languages, version, path);
        if (userFieldsError != null) return userFieldsError;
        if (body.has(KEY_ADDITIONAL_PROPERTIES))
        {
            JsonObject properties = object(body, KEY_ADDITIONAL_PROPERTIES, path);
            if (properties == null)
            {
                return parseScratch().objectError;
            }
            String error = applyAdditionalProperties(settings, properties, action,
                path + "." + KEY_ADDITIONAL_PROPERTIES); //$NON-NLS-1$
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }

    static String applyAdditionalPropertiesPath(DataCompositionSettings settings,
        List<String> path, JsonObject body, String action, String where)
    {
        if (!path.isEmpty())
        {
            return "Additional-properties address '" + where //$NON-NLS-1$
                + "' authors the holder as one name-to-ValueSpec object. Remove the trailing " //$NON-NLS-1$
                + "segments and retry."; //$NON-NLS-1$
        }
        return applyAdditionalProperties(settings, body, action, where);
    }

    /** Authors the genuinely settable {@link DataCompositionSettings#getAdditionalProperties()} map. */
    private static String applyAdditionalProperties(DataCompositionSettings settings, JsonObject body,
        String action, String path)
    {
        Structure existing = settings.getAdditionalProperties();
        if (ACTION_UPDATE.equals(action) && existing == null)
        {
            return "action='update' cannot find additionalProperties at '" + path //$NON-NLS-1$
                + "'. Use action='upsert' to create them."; //$NON-NLS-1$
        }
        Structure structure = ACTION_REPLACE.equals(action) ? null : copy(existing);
        if (structure == null)
        {
            structure = McoreFactory.eINSTANCE.createStructure();
        }
        for (Map.Entry<String, JsonElement> entry : body.entrySet())
        {
            String name = entry.getKey();
            if (name == null || name.isEmpty())
            {
                return "Additional-property names at '" + path + "' must be non-empty strings."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            ValueResult parsed = DcsSettingsValueWriter.value(entry.getValue(), path + "." + name); //$NON-NLS-1$
            if (parsed.error != null)
            {
                return parsed.error;
            }
            putAdditionalProperty(structure, name, parsed.value);
        }
        settings.setAdditionalProperties(structure);
        return null;
    }

    private static void putAdditionalProperty(Structure structure, String name, Value value)
    {
        StructureProperty property = findStructureProperty(structure, name);
        if (property == null)
        {
            property = McoreFactory.eINSTANCE.createStructureProperty();
            property.setName(name);
            structure.getProperty().add(property);
        }
        property.setValue(value);
    }

    private static StructureProperty findStructureProperty(Structure structure, String name)
    {
        for (StructureProperty property : structure.getProperty())
        {
            if (name.equals(property.getName()))
            {
                return property;
            }
        }
        return null;
    }
}
