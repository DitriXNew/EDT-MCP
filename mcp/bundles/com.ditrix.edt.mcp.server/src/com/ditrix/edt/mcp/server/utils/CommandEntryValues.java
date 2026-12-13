/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_AFTER;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_BEFORE;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_GROUP;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_ROLE;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_ROLES;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_VISIBLE;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validates command references, visibility and individual role overrides. */
final class CommandEntryValues
{
    private CommandEntryValues() { }

    static String stringValue(JsonObject obj, String key)
    {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive())
        {
            return null;
        }
        String value = el.getAsString().trim();
        return value.isEmpty() ? null : value;
    }

    private static boolean isDefaultToken(JsonElement el)
    {
        return AdjustableBooleanSupport.isDefaultToken(el);
    }

    private static Boolean booleanValue(JsonElement el)
    {
        return AdjustableBooleanSupport.booleanValue(el);
    }

    static String validateReferences(String at, JsonObject entry)
    {
        for (String key : new String[] { KEY_GROUP, KEY_AFTER, KEY_BEFORE })
        {
            JsonElement value = entry.get(key);
            if (value != null && (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().trim().isEmpty()))
            {
                return at + "." + key + " must be a non-empty string (" //$NON-NLS-1$ //$NON-NLS-2$
                    + (KEY_GROUP.equals(key) ? "a group id, e.g. 'NavigationPanelOrdinary'" : "a command FQN") //$NON-NLS-1$ //$NON-NLS-2$
                    + "), got " + value + "; omit the key to leave it unchanged."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }

    static String applyVisibility(String at, JsonObject entry, Item item, boolean hasVisible,
        boolean hasRoles, UnaryOperator<String> roleResolver, Map<Item, Visibility> visibilityOf)
    {
        Visibility current = visibilityOf.get(item);
        boolean common = current.common;
        if (hasVisible)
        {
            Boolean value = booleanValue(entry.get(KEY_VISIBLE));
            if (value == null)
            {
                return at + ".visible must be true or false, got " + entry.get(KEY_VISIBLE) + "."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            common = value;
        }
        Map<String, Boolean> roles = new LinkedHashMap<>(current.roles);
        if (hasRoles)
        {
            JsonElement rolesEl = entry.get(KEY_ROLES);
            if (!rolesEl.isJsonArray())
            {
                return at + ".roles must be an array of {role, visible}, e.g. [{role:'Role.Manager', " //$NON-NLS-1$
                    + "visible:false}]."; //$NON-NLS-1$
            }
            JsonArray array = rolesEl.getAsJsonArray();
            for (int r = 0; r < array.size(); r++)
            {
                String roleAt = at + ".roles[" + r + "]"; //$NON-NLS-1$ //$NON-NLS-2$
                String error = applyRole(roleAt, array.get(r), roleResolver, roles);
                if (error != null) return error;
            }
        }
        visibilityOf.put(item, new Visibility(common, roles));
        return null;
    }

    private static String applyRole(String roleAt, JsonElement roleEl, UnaryOperator<String> roleResolver,
        Map<String, Boolean> roles)
    {
        if (!roleEl.isJsonObject())
        {
            return roleAt + " must be {role, visible}."; //$NON-NLS-1$
        }
        JsonObject roleObj = roleEl.getAsJsonObject();
        String roleRef = stringValue(roleObj, KEY_ROLE);
        if (roleRef == null || roleRef.isEmpty())
        {
            return roleAt + ".role is required: a role FQN, e.g. 'Role.Manager'."; //$NON-NLS-1$
        }
        String role = roleResolver.apply(roleRef);
        if (role == null)
        {
            return roleAt + ".role '" + roleRef + "' is not a role of the configuration. Address it " //$NON-NLS-1$ //$NON-NLS-2$
                + "as 'Role.<Name>' by its programmatic Name; get_metadata_objects with " //$NON-NLS-1$
                + "metadataType 'Role' lists them."; //$NON-NLS-1$
        }
        // 'default' rather than null: the transport drops null members before they get here.
        JsonElement valueEl = roleObj.get(KEY_VISIBLE);
        if (valueEl == null)
        {
            return roleAt + ".visible is required: true, false, or 'default' to drop the role's " //$NON-NLS-1$
                + "override so it follows the common visibility."; //$NON-NLS-1$
        }
        if (valueEl.isJsonNull() || isDefaultToken(valueEl))
        {
            roles.remove(role);
            return null;
        }
        Boolean value = booleanValue(valueEl);
        if (value == null)
        {
            return roleAt + ".visible must be true, false or 'default', got " + valueEl + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        roles.put(role, value);
        return null;
    }
}
