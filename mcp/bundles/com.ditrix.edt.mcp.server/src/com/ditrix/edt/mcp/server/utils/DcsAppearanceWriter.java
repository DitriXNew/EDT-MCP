/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsPlatformParameters.appearanceParameters;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.currentCatalogue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.openParseScope;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.withNamedColors;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;
import com._1c.g5.v8.dt.dcs.path.DcsPathException;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonObject;

/** Applies appearance values against the catalogue for the current planning scope. */
final class DcsAppearanceWriter
{
    private DcsAppearanceWriter() {}

    static AppearanceResult appearance(JsonObject body, DataCompositionAppearance current,
        DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        String language = languages == null ? "en" : languages.resolvedCode(); //$NON-NLS-1$
        try
        {
            AppearanceCatalogue kind = currentCatalogue();
            DcsAvailableParameterCollection available = appearanceParameters(
                kind == null ? AppearanceCatalogue.SCHEMA : kind, version, language);
            return appearance(body, current, languages, available, version, path);
        }
        catch (DcsPathException | RuntimeException e)
        {
            return AppearanceResult.failure("Could not load the typed appearance model for platform " //$NON-NLS-1$
                + version + " at '" + path + "': " + e.getMessage() //$NON-NLS-1$ //$NON-NLS-2$
                + ". Verify the project platform version and retry."); //$NON-NLS-1$
        }
    }

    static AppearanceResult appearance(JsonObject body, DataCompositionAppearance current,
        DcsPresentationParser.LanguageContext languages, DcsAvailableParameterCollection available,
        Version version, String path)
    {
        // Update and exact-target upsert are PATCH operations. Start from a detached copy so an
        // omitted appearance key survives and a later conversion error cannot mutate the input.
        // Replace deliberately passes no current value and therefore retains its clearing contract.
        DataCompositionAppearance result = copy(current);
        if (result == null)
        {
            result = com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE
                .createDataCompositionAppearance();
        }
        if (body.has(KEY_ITEMS))
        {
            return DcsAppearanceKeys.applyAppearanceItems(result, body, languages, available, version, path);
        }
        for (String key : body.keySet())
        {
            String error = DcsAppearanceKeys.applyAppearanceKey(result, key, body.get(key), languages, available, version, path);
            if (error != null) return AppearanceResult.failure(error);
        }
        return AppearanceResult.success(result);
    }

    /** EDT stores full data paths even in the nested collection; both aliases come from its catalogue. */
    static DcsAvailableParameter findAppearanceParameter(DcsAvailableParameterCollection available, String key)
    {
        if (key == null) return null;
        DcsAvailableParameter direct = available.findItem(key);
        if (direct != null) return direct;
        for (int i = 0; i < available.itemsCount(); i++)
        {
            DcsAvailableParameter found = findAppearanceParameter(available.getItemAt(i).getSubParameters(), key);
            if (found != null) return found;
        }
        return null;
    }

    /** Shared schema/settings seam for the platform-typed, merge-on-update appearance builder. */
    static AppearanceResult buildAppearance(JsonObject body, DataCompositionAppearance current,
        DcsPresentationParser.LanguageContext languages, Version version,
        StyleValueBuilder.NamedColorResolver namedColors, String path)
    {
        try (var scope = openParseScope())
        {
            return withNamedColors(namedColors,
                () -> appearance(body, current, languages, version, path));
        }
    }
}
