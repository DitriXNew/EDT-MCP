/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.EnumResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumValue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.kindMustBe;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.requiredString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.GroupingSettingsAccess;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.applySharedSections;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.missingHolderUpdate;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilter;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroupFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOrder;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettingsItemState;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.StructureItem;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Applies grouped settings and their child paths. */
final class DcsGroupingWriter
{
    private static final String GROUP_FIELDS = "groupFields"; //$NON-NLS-1$
    private static final String OUTPUT_PARAMETERS = "outputParameters"; //$NON-NLS-1$

    private DcsGroupingWriter() {}

    static String applyGrouping(DataCompositionGroup group, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String path,
        List<StructureItem> siblings)
    {
        String kindError = kindMustBe(body, path, "grouping"); //$NON-NLS-1$
        if (kindError != null)
        {
            return kindError;
        }
        String members = JsonUtils.unknownMemberError(body, path, KEY_KIND, KEY_NAME, KEY_USE, GROUP_FIELDS,
            "selection", "filter", "order", OUTPUT_PARAMETERS, KEY_ITEMS, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            KEY_VIEW_MODE, KEY_USER_SETTING_ID, KEY_USER_SETTING_PRESENTATION,
            "itemsViewMode", "itemsUserSettingID", "itemsUserSettingPresentation", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            KEY_ID, KEY_GROUP_STATE);
        if (members != null)
        {
            return members;
        }
        String nameError = applyGroupName(group, body, path, siblings);
        if (nameError != null) return nameError;
        String stateError = applyGroupState(group, body, path);
        if (stateError != null) return stateError;
        String scaffold = DcsSettingsScaffold.applyGroupScaffold(group, body, languages, path);
        if (scaffold != null)
        {
            return scaffold;
        }
        return applyGroupContents(group, body, action, languages, version, path);
    }

    private static String applyGroupName(DataCompositionGroup group, JsonObject body, String path,
        List<StructureItem> siblings)
    {
        if (body.has(KEY_NAME))
        {
            String name = requiredString(body, KEY_NAME, path);
            if (parseScratch().stringError != null)
            {
                return parseScratch().stringError;
            }
            for (StructureItem sibling : siblings)
            {
                if (sibling != group && sibling instanceof DataCompositionGroup
                    && name.equals(((DataCompositionGroup)sibling).getName()))
                {
                    return "Grouping name '" + name + "' collides with a sibling at '" + path //$NON-NLS-1$ //$NON-NLS-2$
                        + "'. Choose a unique name, or update that sibling's returned address."; //$NON-NLS-1$
                }
            }
            group.setName(name);
        }
        return null;
    }

    private static String applyGroupState(DataCompositionGroup group, JsonObject body, String path)
    {
        if (body.has(KEY_USE))
        {
            Boolean use = bool(body, KEY_USE, path);
            if (use == null)
            {
                return parseScratch().booleanError;
            }
            group.setUse(use.booleanValue());
        }
        if (body.has(KEY_ID))
        {
            String id = optionalString(body, KEY_ID, path);
            if (parseScratch().stringError != null) return parseScratch().stringError;
            group.setId(id);
        }
        if (body.has(KEY_GROUP_STATE))
        {
            EnumResult<DataCompositionSettingsItemState> state = enumValue(body, KEY_GROUP_STATE,
                path, DataCompositionSettingsItemState.values());
            if (state.error != null) return state.error;
            group.setGroupState(state.value);
        }
        return null;
    }

    private static String applyGroupFieldsMember(DataCompositionGroup group, JsonObject body, String action,
        String path)
    {
        if (body.has(GROUP_FIELDS))
        {
            JsonObject value = object(body, GROUP_FIELDS, path);
            if (value == null)
            {
                return parseScratch().objectError;
            }
            String missing = missingHolderUpdate(action, group.getGroupFields(),
                path + ".groupFields"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionGroupFields fields = copy(group.getGroupFields());
            if (fields == null)
            {
                fields = DcsFactory.eINSTANCE.createDataCompositionGroupFields();
            }
            String error = DcsGroupFieldWriter.applyGroupFields(fields, value, action, path + ".groupFields"); //$NON-NLS-1$
            if (error != null)
            {
                return error;
            }
            group.setGroupFields(fields);
        }
        return null;
    }

    private static String applyGroupOutputMember(DataCompositionGroup group, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        if (body.has(OUTPUT_PARAMETERS))
        {
            JsonObject value = object(body, OUTPUT_PARAMETERS, path);
            if (value == null)
            {
                return parseScratch().objectError;
            }
            String missing = missingHolderUpdate(action, group.getOutputParameters(),
                path + ".outputParameters"); //$NON-NLS-1$
            if (missing != null) return missing;
            com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroupOutputParameterValues holder =
                copy(group.getOutputParameters());
            if (holder == null)
            {
                holder = DcsFactory.eINSTANCE.createDataCompositionGroupOutputParameterValues();
            }
            String error = DcsParameterWriter.applyParameters(holder, value, action, languages, version,
                OutputParameterCatalogue.GROUP, path + ".outputParameters"); //$NON-NLS-1$
            if (error != null)
            {
                return error;
            }
            group.setOutputParameters(holder);
        }
        return null;
    }

    private static String applyGroupContents(DataCompositionGroup group, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        String fieldsError = applyGroupFieldsMember(group, body, action, path);
        if (fieldsError != null) return fieldsError;
        String shared = applySharedSections(new GroupSettingsAccess(group), body, action, languages, path);
        if (shared != null) return shared;
        String outputError = applyGroupOutputMember(group, body, action, languages, version, path);
        if (outputError != null) return outputError;
        if (body.has(KEY_ITEMS))
        {
            JsonArray items = array(body, KEY_ITEMS, path);
            if (items == null)
            {
                return parseScratch().arrayError;
            }
            if (ACTION_REPLACE.equals(action))
            {
                group.getItems().clear();
            }
            return DcsStructureWriter.appendGroupings(group.getItems(), items, action, languages, version,
                path + ".items"); //$NON-NLS-1$
        }
        return null;
    }

    static final class GroupSettingsAccess implements GroupingSettingsAccess
    {
        private final DataCompositionGroup group;
        GroupSettingsAccess(DataCompositionGroup group) { this.group = group; }
        @Override public DataCompositionSelectedFields selection() { return group.getSelection(); }
        @Override public void selection(DataCompositionSelectedFields value) { group.setSelection(value); }
        @Override public DataCompositionFilter filter() { return group.getFilter(); }
        @Override public void filter(DataCompositionFilter value) { group.setFilter(value); }
        @Override public DataCompositionOrder order() { return group.getOrder(); }
        @Override public void order(DataCompositionOrder value) { group.setOrder(value); }
        @Override public DataCompositionGroupFields groupFields() { return group.getGroupFields(); }
        @Override public void groupFields(DataCompositionGroupFields value) { group.setGroupFields(value); }
    }
}
