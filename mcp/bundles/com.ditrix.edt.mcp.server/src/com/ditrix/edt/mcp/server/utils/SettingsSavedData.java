// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.form.model.FormAttribute;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;

/** Whole-list replacement of the attribute paths persisted in form settings. */
final class SettingsSavedData
{
    private SettingsSavedData() {}

    static String prepare(EObject target, JsonElement value, PropertyInfo info, List<PreparedChange> out)
    {
        FormAttribute attribute = (FormAttribute)target;
        List<List<String>> paths = new ArrayList<>();
        JsonArray input = new JsonArray();
        if (value != null && value.isJsonArray())
        {
            input = value.getAsJsonArray();
        }
        else if (value == null || !value.isJsonPrimitive() || !value.getAsString().isBlank())
        {
            input.add(value);
        }
        for (JsonElement item : input)
        {
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString())
            {
                return ToolResult.error("'settingsSavedData' takes a path or a list of paths; use [] to clear.").toJson();
            }
            String key = item.getAsString();
            List<String> path = resolve(attribute, key);
            if (path.isEmpty())
            {
                return ToolResult.error("'settingsSavedData' path '" + key + "' must name '" + attribute.getName()
                    + "' or one of its columns ('" + attribute.getName() + ".<column>').").toJson();
            }
            if (!paths.contains(path))
            {
                paths.add(path);
            }
        }
        out.add(new PreparedChange(info.feature, PreparedChange.Kind.SETTINGS_SAVED_DATA,
            new Plan(List.copyOf(paths)), null, null, null, null, false));
        return null;
    }

    /** The path of {@code key}: the attribute, or the attribute and its column; empty when it names neither. */
    private static List<String> resolve(FormAttribute attribute, String key)
    {
        List<String> parts = UseAlwaysSupport.splitPath(key);
        String name = attribute.getName();
        if (!parts.get(0).equalsIgnoreCase(name) || parts.size() > 2 || parts.contains(""))
        {
            return List.of();
        }
        if (parts.size() == 1)
        {
            return List.of(name);
        }
        EObject column = FormColumnLookup.findColumn(attribute, parts.get(1));
        return column == null ? List.of()
            : List.of(name, FormModelValues.stringFeature(column, FormModelNames.FEATURE_NAME));
    }

    private record Plan(List<List<String>> paths) {}

    static TypeChangeDefaults.Reset apply(PreparedChange change, EObject target)
    {
        FormAttribute attribute = (FormAttribute)target;
        var paths = ((Plan)change.scalarValue).paths();
        for (var path : paths)
        {
            if (!path.equals(resolve(attribute, String.join(".", path))))
            {
                throw new IllegalStateException("The settingsSavedData path changed. Read the attribute again.");
            }
        }
        attribute.getSettingsSavedData().clear();
        paths.forEach(path -> attribute.getSettingsSavedData().add(UseAlwaysSupport.dataPath(path)));
        return TypeChangeDefaults.Reset.NONE;
    }

    static JsonArray render(EObject target)
    {
        JsonArray result = new JsonArray();
        ((FormAttribute)target).getSettingsSavedData().forEach(path ->
            result.add(String.join(".", UseAlwaysSupport.segmentsOf(path))));
        return result;
    }
}
