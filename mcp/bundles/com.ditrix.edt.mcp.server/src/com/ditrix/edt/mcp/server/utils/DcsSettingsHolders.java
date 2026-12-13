/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.missingHolderUpdate;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionDataParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOutputParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFields;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonObject;

/** Plans nested appearance, parameter and user field holders. */
final class DcsSettingsHolders
{
    private DcsSettingsHolders() {}

    static String applyRootAppearance(DataCompositionSettings settings, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        if (body.has("conditionalAppearance")) //$NON-NLS-1$
        {
            JsonObject value = object(body, "conditionalAppearance", path); //$NON-NLS-1$
            if (value == null)
            {
                return parseScratch().objectError;
            }
            String missing = missingHolderUpdate(action, settings.getConditionalAppearance(),
                path + ".conditionalAppearance"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionConditionalAppearance holder = copy(settings.getConditionalAppearance());
            if (holder == null)
            {
                holder = DcsFactory.eINSTANCE.createDataCompositionConditionalAppearance();
            }
            String error = DcsConditionalAppearanceWriter.applyConditionalAppearance(holder, value, action, languages, version,
                path + ".conditionalAppearance"); //$NON-NLS-1$
            if (error != null)
            {
                return error;
            }
            settings.setConditionalAppearance(holder);
        }
        return null;
    }

    static String applyRootDataParameters(DataCompositionSettings settings, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        if (body.has("dataParameters")) //$NON-NLS-1$
        {
            JsonObject value = object(body, "dataParameters", path); //$NON-NLS-1$
            if (value == null)
            {
                return parseScratch().objectError;
            }
            String missing = missingHolderUpdate(action, settings.getDataParameters(),
                path + ".dataParameters"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionDataParameterValues holder = copy(settings.getDataParameters());
            if (holder == null)
            {
                holder = DcsFactory.eINSTANCE.createDataCompositionDataParameterValues();
            }
            String error = DcsParameterWriter.applyParameters(holder, value, action, languages, version, null,
                path + ".dataParameters"); //$NON-NLS-1$
            if (error != null)
            {
                return error;
            }
            settings.setDataParameters(holder);
        }
        return null;
    }

    static String applyRootOutputParameters(DataCompositionSettings settings, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        if (body.has("outputParameters")) //$NON-NLS-1$
        {
            JsonObject value = object(body, "outputParameters", path); //$NON-NLS-1$
            if (value == null)
            {
                return parseScratch().objectError;
            }
            String missing = missingHolderUpdate(action, settings.getOutputParameters(),
                path + ".outputParameters"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionOutputParameterValues holder = copy(settings.getOutputParameters());
            if (holder == null)
            {
                holder = DcsFactory.eINSTANCE.createDataCompositionOutputParameterValues();
            }
            String error = DcsParameterWriter.applyParameters(holder, value, action, languages, version,
                OutputParameterCatalogue.SETTINGS, path + ".outputParameters"); //$NON-NLS-1$
            if (error != null)
            {
                return error;
            }
            settings.setOutputParameters(holder);
        }
        return null;
    }

    static String applyRootUserFields(DataCompositionSettings settings, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        if (body.has("userFields")) //$NON-NLS-1$
        {
            JsonObject value = object(body, "userFields", path); //$NON-NLS-1$
            if (value == null)
            {
                return parseScratch().objectError;
            }
            String missing = missingHolderUpdate(action, settings.getUserFields(),
                path + ".userFields"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionUserFields holder = ACTION_REPLACE.equals(action) ? null
                : copy(settings.getUserFields());
            if (holder == null)
            {
                holder = DcsFactory.eINSTANCE.createDataCompositionUserFields();
            }
            String error = DcsUserFieldWriter.applyUserFields(holder, value, action, languages, version,
                path + ".userFields"); //$NON-NLS-1$
            if (error != null)
            {
                return error;
            }
            settings.setUserFields(holder);
        }
        return null;
    }
}
