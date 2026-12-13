/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.ACTION_REMOVE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.ACTION_REPLACE;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.common.DataCompositionAreaTemplateType;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;
import com._1c.g5.v8.dt.dcs.model.schema.DcsFactory;
import com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.State;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Parses and stages grouping and group-header bindings by their grouping and template type. */
final class DcsTemplateBindings
{
    private DcsTemplateBindings()
    {
        // Utility class
    }

    static String applyAll(State state, String member, JsonArray bindings)
    {
        // Use the same key for duplicate detection and merging into the existing bindings.
        Map<String, Integer> keyed = new HashMap<>();
        for (int i = 0; i < bindings.size(); i++)
        {
            String path = "body." + member + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            if (!bindings.get(i).isJsonObject()) return "'" + path + "' must be a binding object."; //$NON-NLS-1$ //$NON-NLS-2$
            DataCompositionSchemaGroupTemplate probe = DcsFactory.eINSTANCE.createDataCompositionSchemaGroupTemplate();
            String error = DcsTemplateBindingBody.applyBinding(probe, bindings.get(i).getAsJsonObject(), path, true);
            if (error != null) return error;
            Integer earlier = keyed.putIfAbsent(bindingKey(probe), Integer.valueOf(i));
            if (earlier != null)
            {
                return "'" + path + "' binds the same grouping and template type (" //$NON-NLS-1$ //$NON-NLS-2$
                    + bindingKey(probe) + ") as 'body." + member + "[" + earlier + "]'. A body binds each " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "grouping and template type once; merge the two entries. Nothing was written."; //$NON-NLS-1$
            }
            error = merge(state, member, probe);
            if (error != null) return error;
        }
        return null;
    }

    static String upsert(State state, String collection, JsonObject body, String path)
    {
        DataCompositionSchemaGroupTemplate probe = DcsFactory.eINSTANCE.createDataCompositionSchemaGroupTemplate();
        String error = DcsTemplateBindingBody.applyBinding(probe, body, path, true);
        if (error != null) return error;
        return merge(state, collection, probe);
    }

    private static String merge(State state, String collection, DataCompositionSchemaGroupTemplate probe)
    {
        List<DataCompositionSchemaGroupTemplate> bindings = state.bindings(collection);
        List<Integer> same = new ArrayList<>();
        for (int i = 0; i < bindings.size(); i++)
        {
            if (sameKey(bindings.get(i), probe)) same.add(Integer.valueOf(i));
        }
        if (same.size() > 1)
        {
            return "Two stored bindings in '" + collection + "' bind the same grouping and template type (" //$NON-NLS-1$ //$NON-NLS-2$
                + bindingKey(probe) + "): indices " + same + ". Update one of them by its address instead " //$NON-NLS-1$ //$NON-NLS-2$
                + "of upserting."; //$NON-NLS-1$
        }
        if (same.size() == 1)
        {
            int index = same.get(0).intValue();
            DataCompositionSchemaGroupTemplate changed = EcoreUtil.copy(bindings.get(index));
            changed.setTemplate(probe.getTemplate());
            bindings.set(index, changed);
            state.wroteBinding(collection, changed);
            return null;
        }
        bindings.add(probe);
        state.wroteBinding(collection, probe);
        return null;
    }

    static String changeNode(State state, String action, String collection, String selector,
        JsonObject body, DcsAddress address)
    {
        List<DataCompositionSchemaGroupTemplate> bindings = state.bindings(collection);
        if (!DcsAddress.isZeroBasedIndex(selector) || Integer.parseInt(selector) >= bindings.size())
        {
            return "No binding '" + selector + "' exists at '" + address + "': " + collection + " holds " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + bindings.size() + " binding(s), addressed by zero-based index. Re-run get."; //$NON-NLS-1$
        }
        int index = Integer.parseInt(selector);
        if (ACTION_REMOVE.equals(action))
        {
            bindings.remove(index);
            state.countBinding(collection);
            return null;
        }
        boolean authoritative = ACTION_REPLACE.equals(action);
        DataCompositionSchemaGroupTemplate changed = authoritative
            ? DcsFactory.eINSTANCE.createDataCompositionSchemaGroupTemplate() : EcoreUtil.copy(bindings.get(index));
        String error = DcsTemplateBindingBody.applyBinding(changed, body, address.toString(), authoritative);
        if (error != null) return error;
        bindings.set(index, changed);
        state.wroteBinding(collection, changed);
        return null;
    }

    private static boolean sameKey(DataCompositionSchemaGroupTemplate first, DataCompositionSchemaGroupTemplate second)
    {
        return bindingKey(first).equals(bindingKey(second));
    }

    private static String bindingKey(DataCompositionSchemaGroupTemplate binding)
    {
        String grouping;
        if (binding.getGroupName() != null && !binding.getGroupName().isEmpty())
        {
            grouping = "groupName " + binding.getGroupName().toLowerCase(Locale.ROOT); //$NON-NLS-1$
        }
        else
        {
            List<String> fields = new ArrayList<>();
            for (DataCompositionField field : binding.getGroupFields())
            {
                fields.add(field == null || field.getValue() == null ? "" //$NON-NLS-1$
                    : field.getValue().toLowerCase(Locale.ROOT));
            }
            grouping = "groupFields " + String.join(", ", fields); //$NON-NLS-1$ //$NON-NLS-2$
        }
        DataCompositionAreaTemplateType type = binding.getTemplateType();
        return grouping + ", templateType " + (type == null ? "" : type.getLiteral()); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
