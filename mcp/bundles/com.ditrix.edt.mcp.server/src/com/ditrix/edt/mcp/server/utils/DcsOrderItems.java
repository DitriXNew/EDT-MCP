/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.EnumResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumValue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.kindMustBe;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsValueWriter.FieldResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;
import java.util.function.Consumer;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionSortDirection;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionAutoOrderItem;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOrder;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOrderItem;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettingsItemViewMode;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.OrderItem;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonObject;

/** Builds and edits individual sort fields and automatic order entries. */
final class DcsOrderItems
{
    private static final String ORDER_TYPE = "orderType"; //$NON-NLS-1$

    private DcsOrderItems() {}

    static String applyAt(DataCompositionOrder holder, int selected, JsonObject body, String action, String at)
    {
        if (!ACTION_REPLACE.equals(action))
        {
            return applyOrderItem(holder.getItems().get(selected), body, at);
        }
        // Replacement can switch the item kind, and must reset properties omitted in the body.
        return writeFresh(body, at, item -> holder.getItems().set(selected, item));
    }

    static String append(List<OrderItem> items, JsonObject body, String action, String path)
    {
        if (ACTION_UPDATE.equals(action))
        {
            return "action='update' needs an exact order item index at '" + path //$NON-NLS-1$
                + "'. Copy the item address from get; use upsert to append a new item."; //$NON-NLS-1$
        }
        return writeFresh(body, path, items::add);
    }

    private static String writeFresh(JsonObject body, String path, Consumer<OrderItem> attach)
    {
        String kind = optionalString(body, KEY_KIND, path);
        if (parseScratch().stringError != null)
        {
            return parseScratch().stringError;
        }
        OrderItem item = newOrderItem(kind, path);
        if (item == null)
        {
            return parseScratch().orderKindError;
        }
        String error = applyOrderItem(item, body, path);
        if (error == null)
        {
            attach.accept(item);
        }
        return error;
    }

    /**
     * A fresh order item of the named kind, or {@code null} with {@code parseScratch().orderKindError} set.
     * Shared by append and by an authoritative replace so both build the same shapes.
     */
    private static OrderItem newOrderItem(String kind, String path)
    {
        parseScratch().orderKindError = null;
        if ("auto".equalsIgnoreCase(kind)) //$NON-NLS-1$
        {
            return DcsFactory.eINSTANCE.createDataCompositionAutoOrderItem();
        }
        if (kind == null || "item".equalsIgnoreCase(kind)) //$NON-NLS-1$
        {
            return DcsFactory.eINSTANCE.createDataCompositionOrderItem();
        }
        parseScratch().orderKindError = "Order kind '" + kind + "' at '" + path //$NON-NLS-1$ //$NON-NLS-2$
            + "' is invalid. Use one of: item, auto."; //$NON-NLS-1$
        return null;
    }

    private static String applyOrderItem(OrderItem item, JsonObject body, String path)
    {
        if (item instanceof DataCompositionAutoOrderItem)
        {
            return applyAutoOrder(item, body, path);
        }
        String members = JsonUtils.unknownMemberError(body, path, KEY_KIND, KEY_FIELD, ORDER_TYPE, KEY_USE,
            KEY_VIEW_MODE);
        if (members != null)
        {
            return members;
        }
        String mismatch = kindMustBe(body, path, "item"); //$NON-NLS-1$
        if (mismatch != null)
        {
            return mismatch;
        }
        DataCompositionOrderItem order = (DataCompositionOrderItem)item;
        String fieldError = applyOrderField(body, path, order);
        if (fieldError != null) return fieldError;
        if (body.has(KEY_USE))
        {
            Boolean use = bool(body, KEY_USE, path);
            if (use == null)
            {
                return parseScratch().booleanError;
            }
            order.setUse(use.booleanValue());
        }
        if (body.has(KEY_VIEW_MODE))
        {
            EnumResult<DataCompositionSettingsItemViewMode> view = enumValue(body, KEY_VIEW_MODE,
                path, DataCompositionSettingsItemViewMode.values());
            if (view.error != null)
            {
                return view.error;
            }
            order.setViewMode(view.value);
        }
        return null;
    }

    private static String applyAutoOrder(OrderItem item, JsonObject body, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_KIND, KEY_USE);
        if (members != null)
        {
            return members;
        }
        String mismatch = kindMustBe(body, path, "auto"); //$NON-NLS-1$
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
            ((DataCompositionAutoOrderItem)item).setUse(use.booleanValue());
        }
        return null;
    }

    private static String applyOrderField(JsonObject body, String path, DataCompositionOrderItem order)
    {
        if (body.has(KEY_FIELD))
        {
            FieldResult field = DcsSettingsValueWriter.fieldValue(body.get(KEY_FIELD), path + ".field"); //$NON-NLS-1$
            if (field.error != null)
            {
                return field.error;
            }
            order.setField(field.value);
        }
        if (body.has(ORDER_TYPE))
        {
            EnumResult<DataCompositionSortDirection> direction = enumValue(body, ORDER_TYPE,
                path, DataCompositionSortDirection.values());
            if (direction.error != null)
            {
                return direction.error;
            }
            order.setOrderType(direction.value);
        }
        return null;
    }
}
