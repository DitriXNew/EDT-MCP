/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsProjection.UntypedProjection;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.TypedValueList;
import com._1c.g5.v8.dt.mcore.TypedValueListItem;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Projects list items and preserves their identifiers for round trips. */
final class DcsValueListProjection
{
    private static final String VALUE_LIST_ITEM = "value-list item #"; //$NON-NLS-1$

    private DcsValueListProjection() {}

    /**
     * The 'value' object of a valueList body for a stored list, or the member it cannot carry: a
     * non-empty value type, available values, an item picture or format presentation, or an item
     * value with no body of its own.
     */
    static UntypedProjection valueListProjection(TypedValueList list)
    {
        if (list.getValueType() == null
            || !EcoreUtil.equals(list.getValueType(), McoreFactory.eINSTANCE.createTypeDescription()))
        {
            return UntypedProjection.refused("the value list has a value type; a valueList body writes " //$NON-NLS-1$
                + "the empty value type the DCS designer stores"); //$NON-NLS-1$
        }
        if (list.getAvailableValues() != null)
        {
            return UntypedProjection.refused("the value list has available values; a valueList body " //$NON-NLS-1$
                + "does not carry them"); //$NON-NLS-1$
        }
        JsonArray items = new JsonArray();
        for (int i = 0; i < list.getItems().size(); i++)
        {
            UntypedProjection projected = projectListItem(list, i);
            if (projected.body() == null) return projected;
            items.add(projected.body());
        }
        JsonObject object = new JsonObject();
        object.addProperty(KEY_LAST_ID, list.getLastId());
        if (!items.isEmpty()) object.add(KEY_ITEMS, items);
        return UntypedProjection.of(object);
    }

    private static UntypedProjection projectListItem(TypedValueList list, int i)
    {
        TypedValueListItem item = list.getItems().get(i);
        if (item.getPicture() != null)
        {
            return UntypedProjection.refused(VALUE_LIST_ITEM + i
                + " has a picture; a valueList body does not carry item pictures"); //$NON-NLS-1$
        }
        if (item.isFormatPresentationSpecified() || item.getFormatPresentation() != null)
        {
            return UntypedProjection.refused(VALUE_LIST_ITEM + i
                + " has a format presentation; a valueList body does not carry it"); //$NON-NLS-1$
        }
        JsonObject entry = new JsonObject();
        entry.addProperty(KEY_ID, item.getId());
        if (item.getValue() != null)
        {
            UntypedProjection nested = DcsSettingsProjection.untypedProjection(item.getValue());
            if (nested.body() == null)
            {
                return UntypedProjection.refused(VALUE_LIST_ITEM + i + ": " + nested.refusal()); //$NON-NLS-1$
            }
            entry.add("value", nested.body()); //$NON-NLS-1$
        }
        if (item.getPresentation() != null) entry.addProperty(KEY_PRESENTATION, item.getPresentation());
        if (item.getCheckState() != 0) entry.addProperty(KEY_CHECK_STATE, item.getCheckState());
        return UntypedProjection.of(entry);
    }
}
