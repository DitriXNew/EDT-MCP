/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_ITEMS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_PARAMETER;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_USE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_VALUE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_VALUES;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateItems.putTemplateItem;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateItems.templateItem;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.array;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com.ditrix.edt.mcp.server.utils.DcsTemplateBody.Context;
import com.ditrix.edt.mcp.server.utils.DcsTemplateBody.TemplateKey;
import com.ditrix.edt.mcp.server.utils.DcsTemplateItems.ItemResult;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Resolves and validates appearance entries against the template catalogue. */
final class DcsTemplateAppearanceEntries
{
    private DcsTemplateAppearanceEntries() { }

    // ----- appearance ----------------------------------------------------------------------------

    /**
     * Builds an appearance item list in body order. Each catalogue key goes through the shared typed
     * builder against the items built so far (so the dotted-key holder and merge rules are the
     * builder's own); a template-only key is built here. In patch mode {@code current} is the stored
     * list and the result merges into it.
     */
    static ItemsResult appearance(JsonElement raw, List<DataCompositionParameterValue> current,
        Context context, String path, Set<String> references)
    {
        if (raw == null || !raw.isJsonObject())
        {
            return ItemsResult.failure("'" + path + "' must be an appearance object: a keyed map " //$NON-NLS-1$ //$NON-NLS-2$
                + "{HorizontalAlign:'Right', ...} or {items:[...]}."); //$NON-NLS-1$
        }
        JsonObject body = raw.getAsJsonObject();
        List<DataCompositionParameterValue> items = new ArrayList<>(EcoreUtil.copyAll(current));
        List<AppearanceEntry> entries = new ArrayList<>();
        if (body.has(KEY_ITEMS))
        {
            String error = readAppearanceItems(body, path, entries);
            if (error != null) return ItemsResult.failure(error);
        }
        else
        {
            for (Map.Entry<String, JsonElement> member : body.entrySet())
            {
                JsonObject single = new JsonObject();
                single.add(member.getKey(), member.getValue());
                entries.add(new AppearanceEntry(single, path + "." + member.getKey())); //$NON-NLS-1$
            }
        }
        return applyAppearanceEntries(entries, items, context, path, references);
    }

    private static ItemsResult applyAppearanceEntries(List<AppearanceEntry> entries,
        List<DataCompositionParameterValue> items, Context context, String path, Set<String> references)
    {
        Set<Object> written = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AppearanceEntry entry : entries)
        {
            String name = entryName(entry.body());
            TemplateKey key = TemplateKey.of(name);
            if (key != null)
            {
                if (!written.add(key)) return ItemsResult.failure(duplicateKey(name, path));
                ItemResult built = templateItem(key, entry.body(), context, entry.path());
                if (built.error != null) return ItemsResult.failure(built.error);
                if (key == TemplateKey.DETAILS)
                    references.add(((DataCompositionParameter)built.value.getValues().get(0)).getValue());
                putTemplateItem(items, key, built.value);
                continue;
            }
            ItemsResult updated = applyCatalogueEntry(entry, name, context, path, written, items);
            if (updated.error != null) return updated;
            items = updated.items;
        }
        return ItemsResult.success(items);
    }

    private record AppearanceEntry(JsonObject body, String path) {}

    /** Validate the whole array before resolving a single key, preserving the first reported error. */
    private static String readAppearanceItems(JsonObject body, String path, List<AppearanceEntry> entries)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_ITEMS);
        if (members != null) return members;
        JsonArray array = array(body, KEY_ITEMS);
        if (array == null) return "'" + path + ".items' must be an array."; //$NON-NLS-1$ //$NON-NLS-2$
        for (int i = 0; i < array.size(); i++)
        {
            String itemPath = path + ".items[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            if (!array.get(i).isJsonObject()) return "'" + itemPath + "' must be an object."; //$NON-NLS-1$ //$NON-NLS-2$
            JsonObject item = array.get(i).getAsJsonObject();
            String members2 = JsonUtils.unknownMemberError(item, itemPath, KEY_PARAMETER, KEY_USE,
                KEY_VALUE, KEY_VALUES, "nestedParameterValues"); //$NON-NLS-1$
            if (members2 != null) return members2;
            JsonObject wrapped = new JsonObject();
            JsonArray single = new JsonArray();
            single.add(item);
            wrapped.add(KEY_ITEMS, single);
            entries.add(new AppearanceEntry(wrapped, itemPath));
        }
        return null;
    }

    private static ItemsResult applyCatalogueEntry(AppearanceEntry entry, String name,
        Context context, String path, Set<Object> written, List<DataCompositionParameterValue> items)
    {
        DcsAvailableParameterCollection available = context.appearance();
        if (available == null)
        {
            String failure = context.appearanceFailure();
            return ItemsResult.failure("Could not load the typed appearance model for platform " //$NON-NLS-1$
                + context.version + " at '" + entry.path() + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + (failure == null ? "catalogue unavailable" : failure) //$NON-NLS-1$
                + ". Verify the project platform version and retry."); //$NON-NLS-1$
        }
        DcsAvailableParameter declared = name == null ? null
            : DcsAppearanceWriter.findAppearanceParameter(available, name);
        if (declared != null && !written.add(declared)) return ItemsResult.failure(duplicateKey(name, path));
        DcsTemplateAppearance.AppearanceItemsResult built = DcsTemplateAppearance.buildAppearanceItems(entry.body(),
            items, context.languages, available, context.version, context.namedColors, path);
        if (built.error != null) return ItemsResult.failure(built.error);
        return ItemsResult.success(built.items);
    }

    private static String duplicateKey(String name, String path)
    {
        return "Appearance key '" + name + "' appears twice in '" + path //$NON-NLS-1$ //$NON-NLS-2$
            + "'. An appearance body writes each key once; merge the two entries."; //$NON-NLS-1$
    }

    /** The parameter name an appearance entry addresses: its keyed name, or its item's parameter. */
    private static String entryName(JsonObject entry)
    {
        if (!entry.has(KEY_ITEMS))
        {
            return entry.keySet().iterator().next();
        }
        JsonObject item = entry.getAsJsonArray(KEY_ITEMS).get(0).getAsJsonObject();
        JsonElement parameter = item.get(KEY_PARAMETER);
        if (parameter == null) return null;
        if (parameter.isJsonPrimitive() && parameter.getAsJsonPrimitive().isString())
        {
            return parameter.getAsString();
        }
        if (parameter.isJsonObject() && parameter.getAsJsonObject().has(KEY_VALUE)
            && parameter.getAsJsonObject().get(KEY_VALUE).isJsonPrimitive())
        {
            return parameter.getAsJsonObject().get(KEY_VALUE).getAsString();
        }
        return null;
    }

    /** Builds a HorizontalMerge/VerticalMerge (boolean) or Details (template parameter) item. */
    static final class ItemsResult
    {
        final List<DataCompositionParameterValue> items;
        final String error;

        private ItemsResult(List<DataCompositionParameterValue> items, String error)
        {
            this.items = items;
            this.error = error;
        }

        static ItemsResult success(List<DataCompositionParameterValue> items)
        {
            return new ItemsResult(items, null);
        }

        static ItemsResult failure(String error)
        {
            return new ItemsResult(null, error);
        }
    }
}
