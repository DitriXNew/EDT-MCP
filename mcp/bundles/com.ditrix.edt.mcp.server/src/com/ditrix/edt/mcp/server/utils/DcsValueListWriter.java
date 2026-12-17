/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.TypedValueList;
import com._1c.g5.v8.dt.mcore.TypedValueListItem;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Parses value lists and assigns item identifiers in input order. */
final class DcsValueListWriter
{
    private DcsValueListWriter() {}

    /**
     * {@code {kind:'valueList', value:{items?:[{value?, presentation?, checkState?, id?}], lastId?}}}:
     * the platform ValueList EDT stores in a filter's right side or a parameter value, with an empty
     * value type, as the DCS designer writes it. Each item's value is itself a ValueSpec. An item
     * without 'id' takes one more than the highest id before it (the first takes 1); 'lastId'
     * defaults to the highest item id, or -1 for an empty list, which is what the designer stores.
     * Item pictures, format presentations, a non-empty value type and available values are not
     * carried.
     */
    static ValueResult valueListValue(JsonElement raw, String path)
    {
        String at = path + ".value"; //$NON-NLS-1$
        if (raw == null || !raw.isJsonObject())
        {
            return ValueResult.failure("Value-list ValueSpec at '" + path //$NON-NLS-1$
                + "' needs an object in 'value': {items?:[{value?, presentation?, checkState?, id?}], " //$NON-NLS-1$
                + "lastId?}."); //$NON-NLS-1$
        }
        JsonObject body = raw.getAsJsonObject();
        String members = JsonUtils.unknownMemberError(body, at, KEY_ITEMS, KEY_LAST_ID);
        if (members != null) return ValueResult.failure(members);
        TypedValueList list = McoreFactory.eINSTANCE.createTypedValueList();
        list.setValueType(McoreFactory.eINSTANCE.createTypeDescription());
        IntResult items = appendItems(list, body, at);
        if (items.error != null) return ValueResult.failure(items.error);
        Integer highest = items.value;
        IntResult lastId = optionalInt(body, KEY_LAST_ID, at);
        if (lastId.error != null) return ValueResult.failure(lastId.error);
        int last;
        if (lastId.value != null)
        {
            last = lastId.value.intValue();
        }
        else if (highest == null)
        {
            last = -1;
        }
        else
        {
            last = highest.intValue();
        }
        list.setLastId(last);
        return ValueResult.success(list);
    }

    private static IntResult appendItem(TypedValueList list, JsonObject itemBody, String itemPath,
        Integer highest)
    {
        String itemMembers = JsonUtils.unknownMemberError(itemBody, itemPath, "value", KEY_PRESENTATION, //$NON-NLS-1$
            KEY_CHECK_STATE, KEY_ID);
        if (itemMembers != null) return new IntResult(null, itemMembers);
        TypedValueListItem item = McoreFactory.eINSTANCE.createTypedValueListItem();
        String error = applyItemValue(item, itemBody, itemPath);
        if (error != null) return new IntResult(null, error);
        IntResult checkState = optionalInt(itemBody, KEY_CHECK_STATE, itemPath);
        if (checkState.error != null) return checkState;
        if (checkState.value != null) item.setCheckState(checkState.value.intValue());
        IntResult id = optionalInt(itemBody, KEY_ID, itemPath);
        if (id.error != null) return id;
        if (id.value == null) id = nextItemId(highest, itemPath);
        if (id.error != null) return id;
        int itemId = id.value.intValue();
        item.setId(itemId);
        highest = highest == null ? itemId : Math.max(highest.intValue(), itemId);
        list.getItems().add(item);
        return new IntResult(highest, null);
    }

    private static IntResult appendItems(TypedValueList list, JsonObject body, String at)
    {
        Integer highest = null;
        if (body.has(KEY_ITEMS) && !body.get(KEY_ITEMS).isJsonNull())
        {
            JsonArray items = array(body, KEY_ITEMS, at);
            if (items == null) return new IntResult(null, parseScratch().arrayError);
            for (int i = 0; i < items.size(); i++)
            {
                String itemPath = at + ".items[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
                JsonObject itemBody = arrayObject(items, i, at + ".items"); //$NON-NLS-1$
                if (itemBody == null) return new IntResult(null, parseScratch().arrayObjectError);
                IntResult added = appendItem(list, itemBody, itemPath, highest);
                if (added.error != null) return added;
                highest = added.value;
            }
        }
        return new IntResult(highest, null);
    }

    private static String applyItemValue(TypedValueListItem item, JsonObject itemBody, String itemPath)
    {
        JsonElement itemValue = itemBody.get("value"); //$NON-NLS-1$
        if (itemValue != null && !itemValue.isJsonNull())
        {
            ValueResult built = DcsSettingsValueWriter.value(itemValue, itemPath + ".value"); //$NON-NLS-1$
            if (built.error != null) return built.error;
            item.setValue(built.value);
        }
        JsonElement presentation = itemBody.get(KEY_PRESENTATION);
        if (presentation != null && !presentation.isJsonNull())
        {
            if (!presentation.isJsonPrimitive() || !presentation.getAsJsonPrimitive().isString())
            {
                return "Member '" + itemPath //$NON-NLS-1$
                    + ".presentation' must be a string: a value-list item's presentation is plain " //$NON-NLS-1$
                    + "text, not a localized map."; //$NON-NLS-1$
            }
            item.setPresentation(presentation.getAsString());
        }
        return null;
    }

    /** Share the checked successor for automatically assigned item IDs; explicit IDs bypass it. */
    private static IntResult nextItemId(Integer highest, String path)
    {
        if (highest != null && highest.intValue() == Integer.MAX_VALUE)
        {
            return new IntResult(null, "Cannot auto-assign an item id at '" + path //$NON-NLS-1$
                + "': the previous maximum is " + Integer.MAX_VALUE //$NON-NLS-1$
                + ". Supply explicit ids for the remaining items."); //$NON-NLS-1$
        }
        return new IntResult(Integer.valueOf(highest == null ? 1 : highest.intValue() + 1), null);
    }

    /** An optional whole-number member that fits an int; omitted or null is absent. */
    private static IntResult optionalInt(JsonObject body, String member, String path)
    {
        JsonElement raw = body.get(member);
        if (raw == null || raw.isJsonNull()) return new IntResult(null, null);
        if (raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isNumber())
        {
            try
            {
                return new IntResult(Integer.valueOf(raw.getAsBigDecimal().intValueExact()), null);
            }
            catch (ArithmeticException e)
            {
                // Falls through to the refusal: a fraction or a value outside int.
            }
        }
        return new IntResult(null, "Member '" + path + "." + member //$NON-NLS-1$ //$NON-NLS-2$
            + "' must be a whole number."); //$NON-NLS-1$
    }

    private record IntResult(Integer value, String error)
    {
    }
}
