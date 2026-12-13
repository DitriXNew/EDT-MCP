/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.ACTION_REPLACE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.ACTION_UPSERT;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.GROUP_HEADER_TEMPLATES;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.GROUP_TEMPLATES;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.TEMPLATES;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.TYPE_SCHEMA;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.State;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validates template address shapes and stages ordered root collections before integrity checks. */
final class DcsTemplateRequest
{
    private DcsTemplateRequest()
    {
        // Utility class
    }

    static String validateNode(String action, String type, DcsAddress address, String collection, JsonObject body)
    {
        if (!TYPE_SCHEMA.equals(type))
        {
            return "Template address '" + address + "' is written with type='schema', not type='" //$NON-NLS-1$ //$NON-NLS-2$
                + type + "'; action='" + action + "' was not run. Resend it with type='schema'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (address.segments().size() > 2)
        {
            return "'" + address + "' points inside a template node; action='" + action //$NON-NLS-1$ //$NON-NLS-2$
                + "' was not run. Address the node itself ('" //$NON-NLS-1$
                + DcsAddress.render(address.rootFqn(), address.segments().subList(0, 2))
                + "'): patch single cells with body.cells, or send rows/parameters."; //$NON-NLS-1$
        }
        if (address.segments().size() == 1 && !ACTION_UPSERT.equals(action))
        {
            return "action='" + action + "' at collection '" + address + "' was not run: " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + (ACTION_REPLACE.equals(action)
                    ? "replace one node, or the bare root with " + collection + ":[...]." //$NON-NLS-1$ //$NON-NLS-2$
                    : "address one node copied from get, or use action='upsert' at the collection."); //$NON-NLS-1$
        }
        if (body != null && body.has("insertPosition")) //$NON-NLS-1$
        {
            return "body.insertPosition is not accepted at template address '" + address //$NON-NLS-1$
                + "': templates are keyed by name and bindings are appended. Remove it."; //$NON-NLS-1$
        }
        return null;
    }

    static String applyRoot(State state, JsonObject members, DcsTemplateBody.Context context)
    {
        String shape = validateCollections(members);
        if (shape != null) return shape;
        if (members.has(TEMPLATES))
        {
            String error = applyTemplates(state, members.getAsJsonArray(TEMPLATES), context);
            if (error != null) return error;
        }
        for (String member : List.of(GROUP_TEMPLATES, GROUP_HEADER_TEMPLATES))
        {
            JsonElement value = members.get(member);
            if (value == null) continue;
            String error = DcsTemplateBindings.applyAll(state, member, value.getAsJsonArray());
            if (error != null) return error;
        }
        return null;
    }

    private static String validateCollections(JsonObject members)
    {
        for (String member : List.of(TEMPLATES, GROUP_TEMPLATES, GROUP_HEADER_TEMPLATES))
        {
            JsonElement value = members.get(member);
            if (value != null && !value.isJsonArray())
            {
                return "body." + member + " must be an array of " //$NON-NLS-1$ //$NON-NLS-2$
                    + (TEMPLATES.equals(member) ? "template objects." : "binding objects."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }

    private static String applyTemplates(State state, JsonArray templates, DcsTemplateBody.Context context)
    {
        // A body names each template once: the second entry of a name would otherwise find the
        // template the first one just created and merge into it. Same identity as the collision guard.
        Map<String, Integer> named = new HashMap<>();
        for (int i = 0; i < templates.size(); i++)
        {
            if (!templates.get(i).isJsonObject())
            {
                return "body.templates[" + i + "] must be a template object."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            String name = stringMember(templates.get(i).getAsJsonObject(), DcsTemplateBody.KEY_NAME);
            Integer earlier = name == null || name.isEmpty() ? null
                : named.putIfAbsent(name.toLowerCase(Locale.ROOT), Integer.valueOf(i));
            if (earlier != null)
            {
                return "'body.templates[" + i + "]' repeats template name '" + name //$NON-NLS-1$ //$NON-NLS-2$
                    + "' of 'body.templates[" + earlier + "]' (names are compared case-insensitively). " //$NON-NLS-1$ //$NON-NLS-2$
                    + "A body names each template once; merge the two entries. Nothing was written."; //$NON-NLS-1$
            }
            String error = DcsTemplateChanges.upsert(state, templates.get(i).getAsJsonObject(), context,
                "body.templates[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null) return error;
        }
        return null;
    }

    static String stringMember(JsonObject body, String member)
    {
        JsonElement value = body == null ? null : body.get(member);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            ? value.getAsString() : null;
    }
}
