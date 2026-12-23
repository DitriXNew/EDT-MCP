/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.RootSettingsAccess;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.applySharedSections;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Routes root and addressed settings members to their writers. */
final class DcsSettingsBody
{
    static final String DATA_PARAMETERS = "dataParameters"; //$NON-NLS-1$

    private DcsSettingsBody() {}

    static String applySettingsPath(DataCompositionSettings settings, List<String> path,
        JsonObject body, DcsAuthoring authoring, String type)
    {
        if (path.isEmpty())
            return applySettingsBody(settings, body, authoring.action(), authoring.languages(), authoring.version(),
                "body"); //$NON-NLS-1$
        String head = path.get(0);
        List<String> tail = path.subList(1, path.size());
        if (KEY_ADDITIONAL_PROPERTIES.equals(head))
            return DcsAdditionalProperties.applyAdditionalPropertiesPath(settings, tail, body, authoring.action(),
                "settings.additionalProperties"); //$NON-NLS-1$
        return applyCollectionPath(settings, head, tail, body, authoring, type);
    }

    private static String applyCollectionPath(DataCompositionSettings settings, String head,
        List<String> tail, JsonObject body, DcsAuthoring authoring, String type)
    {
        String action = authoring.action();
        DcsPresentationParser.LanguageContext languages = authoring.languages();
        Version version = authoring.version();
        switch (head)
        {
            case KEY_ITEMS:
                return DcsStructureWriter.applyStructurePath(settings.getItems(), tail, body, action, languages,
                    version, "settings.items"); //$NON-NLS-1$
            case "selection": //$NON-NLS-1$
                return DcsSelectionWriter.applySelectionPath(settings, tail, body, action, languages);
            case "filter": //$NON-NLS-1$
                return DcsFilterWriter.applyFilterPath(settings, tail, body, action, languages);
            case DATA_PARAMETERS, "outputParameters": //$NON-NLS-1$
                return DcsParameterWriter.applyParameterPath(settings, tail, body, action, languages,
                    version, DATA_PARAMETERS.equals(head));
            case "order": //$NON-NLS-1$
                return DcsOrderWriter.applyOrderPath(settings, tail, body, action, languages);
            case "conditionalAppearance": //$NON-NLS-1$
                return DcsConditionalAppearanceWriter.applyConditionalAppearancePath(settings, tail, body, action, languages, version);
            case "userFields": //$NON-NLS-1$
                return DcsUserFieldWriter.applyUserFieldsPath(settings, tail, body, action, languages, version);
            default:
                return "Settings path segment '" + head + "' is not authorable for type='" //$NON-NLS-1$ //$NON-NLS-2$
                    + type + "'. Use items, selection, filter, dataParameters, order, or " //$NON-NLS-1$
                    + "conditionalAppearance, outputParameters, userFields, or additionalProperties, " //$NON-NLS-1$
                    + "copying the address " //$NON-NLS-1$
                    + "from dcs action='get'."; //$NON-NLS-1$
        }
    }

    private static String applySettingsBody(DataCompositionSettings settings, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_ITEMS, "selection", "filter", //$NON-NLS-1$ //$NON-NLS-2$
            DATA_PARAMETERS, "order", "conditionalAppearance", "outputParameters", "userFields", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            KEY_ADDITIONAL_PROPERTIES,
            "itemsViewMode", //$NON-NLS-1$
            "itemsUserSettingID", "itemsUserSettingPresentation"); //$NON-NLS-1$ //$NON-NLS-2$
        if (members != null)
        {
            return members;
        }
        String scaffold = DcsSettingsScaffold.applyItemsScaffold(settings, body, languages, path);
        if (scaffold != null)
        {
            return scaffold;
        }
        String itemsError = applyRootItems(settings, body, action, languages, version, path);
        if (itemsError != null) return itemsError;
        String shared = applySharedSections(new RootSettingsAccess(settings), body, action, languages, path);
        if (shared != null) return shared;
        return DcsAdditionalProperties.applyRootOptions(settings, body, action, languages, version, path);
    }

    private static String applyRootItems(DataCompositionSettings settings, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        if (body.has(KEY_ITEMS))
        {
            JsonArray items = array(body, KEY_ITEMS, path);
            if (items == null)
            {
                return parseScratch().arrayError;
            }
            if (ACTION_REPLACE.equals(action))
            {
                settings.getItems().clear();
            }
            String error = DcsStructureWriter.appendGroupings(settings.getItems(), items, action, languages,
                version, path + ".items"); //$NON-NLS-1$
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }
}
