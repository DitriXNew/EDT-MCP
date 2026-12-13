/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com._1c.g5.v8.dt.mcore.Color;
import com._1c.g5.v8.dt.mcore.ColorDef;
import com._1c.g5.v8.dt.mcore.ColorValue;
import com._1c.g5.v8.dt.mcore.FontDef;
import com._1c.g5.v8.dt.mcore.FontRef;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com.ditrix.edt.mcp.server.utils.AppearanceLookup.Kind;
import com.ditrix.edt.mcp.server.utils.AppearanceValueBuilder.Result;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Builds color and font definitions or references from object members. */
final class AppearanceDefinitions
{
    private AppearanceDefinitions()
    {
    }

    static Result color(JsonObject object, Configuration configuration, IEObjectProvider catalogue)
    {
        String sourceKey = null;
        for (String key : object.keySet())
        {
            if (AppearanceValueBuilder.COLOR_SOURCES.containsKey(key))
            {
                sourceKey = key;
            }
        }
        if (sourceKey != null)
        {
            String name = object.size() == 1 ? strictString(object.get(sourceKey)) : null;
            if (name == null || name.trim().isEmpty())
            {
                return Result.error("A named color must be exactly {" + sourceKey //$NON-NLS-1$
                    + ":'<Name>'} with a non-empty name and no other member, got " + object + ". " //$NON-NLS-1$ //$NON-NLS-2$
                    + AppearanceValueBuilder.COLOR_FORMS);
            }
            return AppearanceLookup.named(Kind.COLOR_KIND, AppearanceValueBuilder.COLOR_SOURCES.get(sourceKey), name.trim(),
                McoreFactory.eINSTANCE.createColorRef(), configuration, catalogue, AppearanceValueBuilder.COLOR_FORMS);
        }
        return rgb(object);
    }

    private static Result rgb(JsonObject object)
    {
        for (String key : object.keySet())
        {
            if (!"red".equals(key) && !"green".equals(key) && !"blue".equals(key)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            {
                return Result.error("Unknown color member '" + key + "'. " + AppearanceValueBuilder.COLOR_FORMS); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        // The RGB shape is the StyleItem one: its parser and its refusals are shared.
        JsonObject wrapped = new JsonObject();
        wrapped.add(AppearanceValueBuilder.COLOR, object);
        StyleValueBuilder.Result built = StyleValueBuilder.build(wrapped);
        if (built.error != null)
        {
            return Result.error(built.error);
        }
        Color def = built.value instanceof ColorValue ? ((ColorValue)built.value).getValue() : null;
        return def instanceof ColorDef ? Result.ok(def, null)
            : Result.error("'color' could not be built from " + object + ". " + AppearanceValueBuilder.COLOR_FORMS); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static Result font(JsonObject members, Configuration configuration, IEObjectProvider catalogue)
    {
        String sourceKey = null;
        for (String key : AppearanceValueBuilder.FONT_SOURCES.keySet())
        {
            if (members.has(key))
            {
                if (sourceKey != null)
                {
                    return Result.error("A font reference names ONE source, got both '" + sourceKey //$NON-NLS-1$
                        + "' and '" + key + "'. " + AppearanceValueBuilder.FONT_FORMS); //$NON-NLS-1$ //$NON-NLS-2$
                }
                sourceKey = key;
            }
        }
        return fontWithSource(members, sourceKey, configuration, catalogue);
    }

    private static Result fontWithSource(JsonObject members, String sourceKey, Configuration configuration,
        IEObjectProvider catalogue)
    {
        JsonElement sourceName = sourceKey == null ? null : members.remove(sourceKey);
        StyleValueBuilder.FontMembers parsed = StyleValueBuilder.parseFontMembers(members, true);
        if (parsed.error != null)
        {
            return Result.error(parsed.error + " " + AppearanceValueBuilder.FONT_FORMS); //$NON-NLS-1$
        }
        if (sourceKey == null)
        {
            if (parsed.isEmpty())
            {
                return Result.error("An absolute font needs at least one member. " + AppearanceValueBuilder.FONT_FORMS); //$NON-NLS-1$
            }
            FontDef def = McoreFactory.eINSTANCE.createFontDef();
            StyleValueBuilder.applyFontMembers(def, parsed);
            return Result.ok(def, null);
        }
        String name = strictString(sourceName);
        if (name == null || name.trim().isEmpty())
        {
            return Result.error("A font reference needs a non-empty name: {" + sourceKey //$NON-NLS-1$
                + ":'<Name>'}. " + AppearanceValueBuilder.FONT_FORMS); //$NON-NLS-1$
        }
        FontRef ref = McoreFactory.eINSTANCE.createFontRef();
        StyleValueBuilder.applyFontMembers(ref, parsed);
        return AppearanceLookup.named(Kind.FONT_KIND, AppearanceValueBuilder.FONT_SOURCES.get(sourceKey), name.trim(), ref, configuration,
            catalogue, AppearanceValueBuilder.FONT_FORMS);
    }

    private static String strictString(JsonElement element)
    {
        return AppearanceInput.isString(element) ? element.getAsString() : null;
    }
}
