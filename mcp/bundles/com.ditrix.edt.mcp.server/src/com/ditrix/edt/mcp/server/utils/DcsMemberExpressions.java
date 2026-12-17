/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.isStringMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.ResolvedMembers;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTokens.enumTokens;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTokens.resolveEnum;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.common.DataCompositionOrderExpression;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionSortDirection;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Parses optional scalar members and builds order expressions for schema fields. */
final class DcsMemberExpressions
{
    private static final String MEMBER = "Member '"; //$NON-NLS-1$
    private static final String AT = "' at '"; //$NON-NLS-1$

    private DcsMemberExpressions() {}

    static String resolveOrderExpressions(JsonObject members, String key,
        ResolvedMembers resolved, String path)
    {
        if (!members.has(key)) return null;
        JsonElement raw = members.get(key);
        if (raw == null || !raw.isJsonArray())
            return MEMBER + key + AT + path + "' must be an array of " //$NON-NLS-1$
                + "{expression, orderType, autoOrder} objects."; //$NON-NLS-1$
        List<DataCompositionOrderExpression> values = new ArrayList<>();
        int index = 0;
        for (JsonElement element : raw.getAsJsonArray())
        {
            String itemPath = path + "." + key + "[" + index + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            String orderError = appendOrder(element, itemPath, values);
            if (orderError != null) return orderError;
            index++;
        }
        resolved.orderExpressions = values;
        return null;
    }

    private static String appendResolvedOrder(JsonObject item, String itemPath, StringResult expression,
        List<DataCompositionOrderExpression> values)
    {
        DataCompositionSortDirection direction = null;
        if (item.has(KEY_ORDER_TYPE))
        {
            if (!isStringMember(item, KEY_ORDER_TYPE))
                return "Order expression member 'orderType' at '" + itemPath //$NON-NLS-1$
                    + "' must be a string naming one of " //$NON-NLS-1$
                    + enumTokens(DataCompositionSortDirection.values()) + "."; //$NON-NLS-1$
            direction = resolveEnum(DataCompositionSortDirection.values(),
                stringMember(item, KEY_ORDER_TYPE));
            if (direction == null) return "Order expression member 'orderType' at '" //$NON-NLS-1$
                + itemPath + "' must be one of " //$NON-NLS-1$
                + enumTokens(DataCompositionSortDirection.values()) + "."; //$NON-NLS-1$
        }
        BooleanResult auto = optionalBoolean(item, KEY_AUTO_ORDER, itemPath);
        if (auto.error != null) return auto.error;
        DataCompositionOrderExpression value =
            com._1c.g5.v8.dt.dcs.model.common.DcsFactory.eINSTANCE
                .createDataCompositionOrderExpression();
        value.setExpression(expression.value);
        if (direction != null) value.setOrderType(direction);
        if (auto.value != null) value.setAutoOrder(auto.value.booleanValue());
        values.add(value);
        return null;
    }

    private static String appendOrder(JsonElement element, String itemPath,
        List<DataCompositionOrderExpression> values)
    {
        if (element == null || !element.isJsonObject())
            return "Order expression at '" + itemPath + "' must be an object."; //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject item = element.getAsJsonObject();
        String unknown = JsonUtils.unknownMemberError(item, itemPath, KEY_EXPRESSION, KEY_ORDER_TYPE,
            KEY_AUTO_ORDER);
        if (unknown != null) return unknown;
        StringResult expression = optionalString(item, KEY_EXPRESSION, itemPath);
        if (expression.error != null) return expression.error;
        if (!item.has(KEY_EXPRESSION) || expression.value == null || expression.value.isEmpty())
            return "Order expression at '" + itemPath //$NON-NLS-1$
                + "' needs a non-empty 'expression'."; //$NON-NLS-1$
        String orderError = appendResolvedOrder(item, itemPath, expression, values);
        if (orderError != null) return orderError;
        return null;
    }

    static StringResult optionalString(JsonObject body, String member, String path)
    {
        if (!body.has(member) || body.get(member).isJsonNull()) return StringResult.success(null);
        JsonElement raw = body.get(member);
        return raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isString()
            ? StringResult.success(raw.getAsString())
            : StringResult.failure(MEMBER + member + AT + path
                + "' must be a string or null."); //$NON-NLS-1$
    }

    static BooleanResult optionalBoolean(JsonObject body, String member, String path)
    {
        if (!body.has(member)) return BooleanResult.success(null);
        JsonElement raw = body.get(member);
        return raw != null && raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isBoolean()
            ? BooleanResult.success(Boolean.valueOf(raw.getAsBoolean()))
            : BooleanResult.failure(MEMBER + member + AT + path
                + "' must be true or false."); //$NON-NLS-1$
    }

    static final class StringResult
    {
        final String value; final String error;
        private StringResult(String value, String error) { this.value = value; this.error = error; }
        static StringResult success(String value) { return new StringResult(value, null); }
        static StringResult failure(String error) { return new StringResult(null, error); }
    }

    static final class BooleanResult
    {
        final Boolean value; final String error;
        private BooleanResult(Boolean value, String error) { this.value = value; this.error = error; }
        static BooleanResult success(Boolean value) { return new BooleanResult(value, null); }
        static BooleanResult failure(String error) { return new BooleanResult(null, error); }
    }
}
