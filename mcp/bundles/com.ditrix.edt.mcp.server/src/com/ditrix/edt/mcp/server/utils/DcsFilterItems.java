/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.EnumResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumValue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.kindMustBe;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.updateAppendError;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionComparisonType;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterItem;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterItemGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterItemsGroupType;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.FilterItem;
import com._1c.g5.v8.dt.mcore.Value;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Builds filter comparisons and recursively populates nested filter groups. */
final class DcsFilterItems
{
    private static final String GROUP_TYPE = "groupType"; //$NON-NLS-1$
    private static final String COMPARISON_TYPE = "comparisonType"; //$NON-NLS-1$
    private static final String RIGHT = "right"; //$NON-NLS-1$

    private DcsFilterItems() {}

    static String applyAt(List<FilterItem> items, int selected, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String at)
    {
        if (!ACTION_REPLACE.equals(action))
        {
            return applyFilterItem(items.get(selected), body, action, languages, at);
        }
        // A replacement discards the old comparison and all previous group children.
        return writeFresh(body, action, languages, at, item -> items.set(selected, item));
    }

    static String append(List<FilterItem> items, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        String updateError = updateAppendError(action, "filter item", path); //$NON-NLS-1$
        if (updateError != null) return updateError;
        return writeFresh(body, action, languages, path, items::add);
    }

    private static String writeFresh(JsonObject body, String action, DcsPresentationParser.LanguageContext languages,
        String path, Consumer<FilterItem> attach)
    {
        String kind = optionalString(body, KEY_KIND, path);
        if (parseScratch().stringError != null)
        {
            return parseScratch().stringError;
        }
        FilterItem item = newFilterItem(kind, path);
        if (item == null)
        {
            return parseScratch().filterKindError;
        }
        String error = applyFilterItem(item, body, action, languages, path);
        if (error == null)
        {
            attach.accept(item);
        }
        return error;
    }

    /**
     * A fresh filter item of the named kind, or {@code null} with {@code parseScratch().filterKindError} set.
     * Shared by append and by an authoritative replace so both build the same shapes.
     */
    private static FilterItem newFilterItem(String kind, String path)
    {
        parseScratch().filterKindError = null;
        if ("group".equalsIgnoreCase(kind)) //$NON-NLS-1$
        {
            return DcsFactory.eINSTANCE.createDataCompositionFilterItemGroup();
        }
        if (kind == null || "item".equalsIgnoreCase(kind)) //$NON-NLS-1$
        {
            return DcsFactory.eINSTANCE.createDataCompositionFilterItem();
        }
        parseScratch().filterKindError = "Filter kind '" + kind + "' at '" + path //$NON-NLS-1$ //$NON-NLS-2$
            + "' is invalid. Use one of: item, group."; //$NON-NLS-1$
        return null;
    }

    private static String applyFilterItem(FilterItem item, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        boolean group = item instanceof DataCompositionFilterItemGroup;
        String mismatch = validateKind(body, path, group);
        if (mismatch != null)
        {
            return mismatch;
        }
        if (body.has(KEY_USE))
        {
            Boolean use = bool(body, KEY_USE, path);
            if (use == null)
            {
                return parseScratch().booleanError;
            }
            if (group)
            {
                ((DataCompositionFilterItemGroup)item).setUse(use.booleanValue());
            }
            else
            {
                ((DataCompositionFilterItem)item).setUse(use.booleanValue());
            }
        }
        String scaffold = DcsSettingsScaffold.applyFilterItemScaffold(item, body, languages, path);
        if (scaffold != null)
        {
            return scaffold;
        }
        if (group)
        {
            return applyFilterGroup(item, body, action, languages, path);
        }
        return applyFilterComparison(item, body, path);
    }

    private static String validateKind(JsonObject body, String path, boolean group)
    {
        String members = group
            ? JsonUtils.unknownMemberError(body, path, KEY_KIND, GROUP_TYPE, KEY_USE, KEY_ITEMS,
                KEY_PRESENTATION, "application", KEY_VIEW_MODE, KEY_USER_SETTING_ID, //$NON-NLS-1$
                KEY_USER_SETTING_PRESENTATION)
            : JsonUtils.unknownMemberError(body, path, KEY_KIND, "left", COMPARISON_TYPE, RIGHT, KEY_USE, //$NON-NLS-1$
                KEY_PRESENTATION, "application", KEY_VIEW_MODE, KEY_USER_SETTING_ID, //$NON-NLS-1$
                KEY_USER_SETTING_PRESENTATION);
        if (members != null)
        {
            return members;
        }
        return kindMustBe(body, path, group ? "group" : "item"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String applyFilterGroup(FilterItem item, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        DataCompositionFilterItemGroup filterGroup = (DataCompositionFilterItemGroup)item;
        if (body.has(GROUP_TYPE))
        {
            EnumResult<DataCompositionFilterItemsGroupType> value = enumValue(body, GROUP_TYPE,
                path, DataCompositionFilterItemsGroupType.values());
            if (value.error != null)
            {
                return value.error;
            }
            filterGroup.setGroupType(value.value);
        }
        if (body.has(KEY_ITEMS))
        {
            JsonArray children = array(body, KEY_ITEMS, path);
            if (children == null)
            {
                return parseScratch().arrayError;
            }
            for (int i = 0; i < children.size(); i++)
            {
                JsonObject child = arrayObject(children, i, path + ".items"); //$NON-NLS-1$
                if (child == null)
                {
                    return parseScratch().arrayObjectError;
                }
                String error = append(filterGroup.getItems(), child, action,
                    languages, path + ".items[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
                if (error != null)
                {
                    return error;
                }
            }
        }
        return null;
    }

    private static String applyFilterComparison(FilterItem item, JsonObject body, String path)
    {
        DataCompositionFilterItem filterItem = (DataCompositionFilterItem)item;
        if (body.has("left")) //$NON-NLS-1$
        {
            ValueResult left = DcsSettingsValueWriter.value(body.get("left"), path + ".left"); //$NON-NLS-1$ //$NON-NLS-2$
            if (left.error != null)
            {
                return left.error;
            }
            filterItem.setLeft(left.value);
        }
        if (body.has(COMPARISON_TYPE))
        {
            EnumResult<DataCompositionComparisonType> comparison = enumValue(body,
                COMPARISON_TYPE, path, DataCompositionComparisonType.values());
            if (comparison.error != null)
            {
                return comparison.error;
            }
            filterItem.setComparisonType(comparison.value);
        }
        if (body.has(RIGHT))
        {
            JsonArray right = array(body, RIGHT, path);
            if (right == null)
            {
                return parseScratch().arrayError;
            }
            List<Value> values = new ArrayList<>();
            for (int i = 0; i < right.size(); i++)
            {
                ValueResult value = DcsSettingsValueWriter.value(right.get(i), path + ".right[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
                if (value.error != null)
                {
                    return value.error;
                }
                values.add(value.value);
            }
            filterItem.getRight().clear();
            filterItem.getRight().addAll(values);
        }
        return null;
    }
}
