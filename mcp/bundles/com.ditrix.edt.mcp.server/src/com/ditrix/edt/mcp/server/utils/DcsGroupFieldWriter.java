/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.EnumResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumValue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.index;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.GroupingSettingsAccess;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.updateAppendError;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsValueWriter.FieldResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionGroupType;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionPeriodAdditionType;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroupField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroupFields;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.DcsPackage;
import com._1c.g5.v8.dt.dcs.model.settings.GroupItem;
import com._1c.g5.v8.dt.mcore.Value;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Edits ordered fields and period bounds for groupings and axis groups. */
final class DcsGroupFieldWriter
{
    private static final String GROUP_TYPE = "groupType"; //$NON-NLS-1$
    private static final String PERIOD_ADDITION_TYPE = "periodAdditionType"; //$NON-NLS-1$

    private DcsGroupFieldWriter() {}

    static String applyGroupFieldsPath(GroupingSettingsAccess owner, List<String> path,
        JsonObject body, String action, String where)
    {
        // A holder addressed directly starts empty on replace, like every other holder: copying it
        // meant the old group fields stayed and the replacement was appended behind them.
        DataCompositionGroupFields fields = ACTION_REPLACE.equals(action) && path.isEmpty() ? null
            : copy(owner.groupFields());
        if (fields == null)
        {
            if (ACTION_UPDATE.equals(action))
            {
                return "action='update' cannot find groupFields at '" + where //$NON-NLS-1$
                    + "'. Use action='upsert' to create them."; //$NON-NLS-1$
            }
            fields = DcsFactory.eINSTANCE.createDataCompositionGroupFields();
        }
        String error;
        if (path.isEmpty())
        {
            error = applyGroupFields(fields, body, action, where + ".groupFields"); //$NON-NLS-1$
        }
        else if (path.size() == 2 && KEY_ITEMS.equals(path.get(0)))
        {
            error = applyIndexedField(fields, path, body, action, where);
        }
        else
        {
            return "Group-fields address at '" + where //$NON-NLS-1$
                + "' must end at groupFields or groupFields/items/<index>. Copy it from get."; //$NON-NLS-1$
        }
        if (error == null)
        {
            owner.groupFields(fields);
        }
        return error;
    }

    private static String applyIndexedField(DataCompositionGroupFields fields, List<String> path,
        JsonObject body, String action, String where)
    {
        int index = index(path.get(1), fields.getItems().size(), where + "/groupFields/items"); //$NON-NLS-1$
        if (parseScratch().indexError != null)
        {
            return parseScratch().indexError;
        }
        GroupItem item = fields.getItems().get(index);
        if (!(item instanceof DataCompositionGroupField))
        {
            return "Group field index '" + path.get(1) + "' is " + item.eClass().getName() //$NON-NLS-1$ //$NON-NLS-2$
                + ", not DataCompositionGroupField. Choose a field address returned by get."; //$NON-NLS-1$
        }
        DataCompositionGroupField field = ACTION_REPLACE.equals(action)
            ? DcsFactory.eINSTANCE.createDataCompositionGroupField()
            : (DataCompositionGroupField)item;
        if (field != item)
        {
            fields.getItems().set(index, field);
        }
        return applyGroupField(field, body,
            where + "/groupFields/items/" + path.get(1)); //$NON-NLS-1$
    }

    static String applyGroupFields(DataCompositionGroupFields fields, JsonObject body,
        String action, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_ITEMS);
        if (members != null)
        {
            return members;
        }
        if (!body.has(KEY_ITEMS))
        {
            return null;
        }
        JsonArray items = array(body, KEY_ITEMS, path);
        if (items == null)
        {
            return parseScratch().arrayError;
        }
        for (int i = 0; i < items.size(); i++)
        {
            JsonObject item = arrayObject(items, i, path + ".items"); //$NON-NLS-1$
            if (item == null)
            {
                return parseScratch().arrayObjectError;
            }
            String error = appendGroupField(fields.getItems(), item, action,
                path + ".items[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null) return error;
        }
        return null;
    }

    private static String appendGroupField(List<GroupItem> items, JsonObject body, String action,
        String path)
    {
        String updateError = updateAppendError(action, "group-field item", path); //$NON-NLS-1$
        if (updateError != null) return updateError;
        DataCompositionGroupField field = DcsFactory.eINSTANCE.createDataCompositionGroupField();
        String error = applyGroupField(field, body, path);
        if (error == null) items.add(field);
        return error;
    }

    private static String applyGroupField(DataCompositionGroupField field, JsonObject body, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_FIELD, KEY_USE, GROUP_TYPE,
            PERIOD_ADDITION_TYPE, "periodAdditionBegin", "periodAdditionEnd"); //$NON-NLS-1$ //$NON-NLS-2$
        if (members != null)
        {
            return members;
        }
        if (body.has(KEY_FIELD))
        {
            FieldResult value = DcsSettingsValueWriter.fieldValue(body.get(KEY_FIELD), path + ".field"); //$NON-NLS-1$
            if (value.error != null)
            {
                return value.error;
            }
            field.setField(value.value);
        }
        if (body.has(KEY_USE))
        {
            Boolean value = bool(body, KEY_USE, path);
            if (value == null)
            {
                return parseScratch().booleanError;
            }
            field.setUse(value.booleanValue());
        }
        if (body.has(GROUP_TYPE))
        {
            EnumResult<DataCompositionGroupType> value = enumValue(body, GROUP_TYPE, path,
                DataCompositionGroupType.values());
            if (value.error != null)
            {
                return value.error;
            }
            field.setGroupType(value.value);
        }
        return applyPeriodAddition(field, body, path);
    }

    private static String applyPeriodAddition(DataCompositionGroupField field, JsonObject body,
        String path)
    {
        if (body.has(PERIOD_ADDITION_TYPE))
        {
            EnumResult<DataCompositionPeriodAdditionType> value = enumValue(body,
                PERIOD_ADDITION_TYPE, path, DataCompositionPeriodAdditionType.values());
            if (value.error != null)
            {
                return value.error;
            }
            field.setPeriodAdditionType(value.value);
        }
        String error = applyPeriodBound(field, body, "periodAdditionBegin", //$NON-NLS-1$
            DcsPackage.Literals.DATA_COMPOSITION_GROUP_FIELD__PERIOD_ADDITION_BEGIN, path);
        if (error != null)
        {
            return error;
        }
        return applyPeriodBound(field, body, "periodAdditionEnd", //$NON-NLS-1$
            DcsPackage.Literals.DATA_COMPOSITION_GROUP_FIELD__PERIOD_ADDITION_END, path);
    }

    /**
     * Writes one period bound of a grouping field. A JSON null or the null ValueSpec leaves the bound
     * not set, which also clears a bound the field already has (#672).
     *
     * <p>The bound is a plain containment, not an unsettable one, so "not set" is no value at all. That
     * is the state EDT reads from a Template.dcs without the element, and EDT writes no element for it.
     * A NullValue is not an option: EDT's DCS serializer has no form for it, so the Template.dcs export
     * fails. Neither is an UndefinedValue: EDT writes that as an {@code xsi:nil} element, which is a set
     * bound, not an absent one.</p>
     */
    private static String applyPeriodBound(DataCompositionGroupField field, JsonObject body, String member,
        EReference feature, String path)
    {
        if (!body.has(member))
        {
            return null;
        }
        JsonElement raw = body.get(member);
        ValueResult parsed = DcsStructureWriter.periodBoundValue(raw, path + "." + member); //$NON-NLS-1$
        if (parsed.error != null) return parsed.error;
        Value bound = parsed.value;
        if (bound == null)
        {
            field.eUnset(feature);
        }
        else
        {
            field.eSet(feature, bound);
        }
        return null;
    }
}
