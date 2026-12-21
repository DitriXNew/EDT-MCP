/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.EnumResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumValue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.requiredString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.missingHolderUpdate;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilter;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroupFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOrder;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettingsItemState;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.utils.DcsAxisWriter.AxisItemKind;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Applies axis group properties, settings and nested groups. */
final class DcsAxisGroupWriter
{
    private DcsAxisGroupWriter() {}

    static String applyAxisGroup(AxisItemKind kind, EObject group, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_NAME, KEY_USE, KEY_GROUP_STATE, DcsTemplateBody.KEY_GROUP_FIELDS, DcsSettingsWriter.TYPE_FILTER,
            DcsSettingsWriter.TYPE_ORDER, "selection", "conditionalAppearance", "outputParameters", KEY_ITEMS, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            KEY_VIEW_MODE, KEY_USER_SETTING_ID, KEY_USER_SETTING_PRESENTATION, "itemsViewMode", //$NON-NLS-1$
            "itemsUserSettingID", "itemsUserSettingPresentation"); //$NON-NLS-1$ //$NON-NLS-2$
        if (members != null) return members;
        if (body.has(KEY_NAME))
        {
            String name = requiredString(body, KEY_NAME, path);
            if (parseScratch().stringError != null) return parseScratch().stringError;
            DcsStructureWriter.setFeature(group, KEY_NAME, name);
        }
        if (body.has(KEY_USE))
        {
            Boolean use = bool(body, KEY_USE, path);
            if (use == null) return parseScratch().booleanError;
            DcsStructureWriter.setFeature(group, KEY_USE, use);
        }
        if (body.has(KEY_GROUP_STATE))
        {
            EnumResult<DataCompositionSettingsItemState> state = enumValue(body, KEY_GROUP_STATE,
                path, DataCompositionSettingsItemState.values());
            if (state.error != null) return state.error;
            DcsStructureWriter.setFeature(group, KEY_GROUP_STATE, state.value);
        }
        String scaffold = DcsSettingsScaffold.applyAxisScaffold(group, body, languages, path, KEY_ITEMS);
        if (scaffold != null) return scaffold;
        return applyAxisGroupContents(kind, group, body, action, languages, version, path);
    }

    private static String applyAxisGroupFields(EObject group, JsonObject body, String action, String path,
        boolean fresh)
    {
        if (body.has(DcsTemplateBody.KEY_GROUP_FIELDS))
        {
            JsonObject value = object(body, DcsTemplateBody.KEY_GROUP_FIELDS, path);
            if (value == null) return parseScratch().objectError;
            String missing = missingHolderUpdate(action, (EObject)DcsStructureWriter.feature(group, DcsTemplateBody.KEY_GROUP_FIELDS),
                path + ".groupFields"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionGroupFields holder = DcsAxisHolders.workingHolder(group, DcsTemplateBody.KEY_GROUP_FIELDS, fresh);
            String error = DcsGroupFieldWriter.applyGroupFields(holder, value, action, path + ".groupFields"); //$NON-NLS-1$
            if (error != null) return error;
            DcsStructureWriter.setFeature(group, DcsTemplateBody.KEY_GROUP_FIELDS, holder);
        }
        return null;
    }

    private static String applyAxisGroupFilter(EObject group, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path, boolean fresh)
    {
        if (body.has(DcsSettingsWriter.TYPE_FILTER))
        {
            JsonObject value = object(body, DcsSettingsWriter.TYPE_FILTER, path);
            if (value == null) return parseScratch().objectError;
            String missing = missingHolderUpdate(action, (EObject)DcsStructureWriter.feature(group, DcsSettingsWriter.TYPE_FILTER),
                path + ".filter"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionFilter holder = DcsAxisHolders.workingHolder(group, DcsSettingsWriter.TYPE_FILTER, fresh);
            String error = DcsFilterWriter.applyFilter(holder, value, action, languages, path + ".filter"); //$NON-NLS-1$
            if (error != null) return error;
            DcsStructureWriter.setFeature(group, DcsSettingsWriter.TYPE_FILTER, holder);
        }
        return null;
    }

    private static String applyAxisGroupOrder(EObject group, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path, boolean fresh)
    {
        if (body.has(DcsSettingsWriter.TYPE_ORDER))
        {
            JsonObject value = object(body, DcsSettingsWriter.TYPE_ORDER, path);
            if (value == null) return parseScratch().objectError;
            String missing = missingHolderUpdate(action, (EObject)DcsStructureWriter.feature(group, DcsSettingsWriter.TYPE_ORDER),
                path + ".order"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionOrder holder = DcsAxisHolders.workingHolder(group, DcsSettingsWriter.TYPE_ORDER, fresh);
            String error = DcsOrderWriter.applyOrder(holder, value, action, languages, path + ".order"); //$NON-NLS-1$
            if (error != null) return error;
            DcsStructureWriter.setFeature(group, DcsSettingsWriter.TYPE_ORDER, holder);
        }
        return null;
    }

    private static String applyAxisGroupContents(AxisItemKind kind, EObject group, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        boolean fresh = ACTION_REPLACE.equals(action);
        String fieldsError = applyAxisGroupFields(group, body, action, path, fresh);
        if (fieldsError != null) return fieldsError;
        String filterError = applyAxisGroupFilter(group, body, action, languages, path, fresh);
        if (filterError != null) return filterError;
        String orderError = applyAxisGroupOrder(group, body, action, languages, path, fresh);
        if (orderError != null) return orderError;
        String error = DcsAxisHolders.applyAxisHolders(group, body, new DcsAuthoring(action, languages, version),
            path, kind.groupCatalogue);
        if (error != null) return error;
        if (body.has(KEY_ITEMS))
        {
            JsonArray array = array(body, KEY_ITEMS, path);
            if (array == null) return parseScratch().arrayError;
            EList<EObject> items = DcsStructureWriter.axisGroups(group, KEY_ITEMS);
            if (fresh) items.clear();
            return DcsAxisGroups.appendAxisGroups(kind, items, array, action, languages, version, path + ".items"); //$NON-NLS-1$
        }
        return null;
    }
}
