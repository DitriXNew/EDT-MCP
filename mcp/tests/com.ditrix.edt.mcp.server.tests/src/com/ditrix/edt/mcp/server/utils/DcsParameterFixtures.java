/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.openParseScope;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsParameterValue;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.AppearanceResult;
import com.google.gson.JsonObject;

/** Exercises the production parameter writers with headless catalogue fixtures. */
final class DcsParameterFixtures
{
    private DcsParameterFixtures()
    {
        // Utility class
    }

    /** Headless unit seam: production supplies the same bilingual collection from EDT's catalogue. */
    static AppearanceResult buildAppearanceForTest(JsonObject body, DataCompositionAppearance current,
        DcsPresentationParser.LanguageContext languages, DcsAvailableParameterCollection available)
    {
        try (var scope = openParseScope())
        {
            return DcsAppearanceWriter.appearance(body, current, languages, available, Version.LATEST,
                "appearance"); //$NON-NLS-1$
        }
    }

    /** Headless unit seam: production obtains this same collection from the holder catalogue. */
    static String applyOutputParameterItemForTest(SettingsParameterValue item, JsonObject body,
        DcsPresentationParser.LanguageContext languages,
        DcsAvailableParameterCollection available)
    {
        try (var scope = openParseScope())
        {
            return DcsParameterWriter.applyParameterItem(item, body, languages, available, Version.LATEST,
                "outputParameters.items[0]"); //$NON-NLS-1$
        }
    }
}
