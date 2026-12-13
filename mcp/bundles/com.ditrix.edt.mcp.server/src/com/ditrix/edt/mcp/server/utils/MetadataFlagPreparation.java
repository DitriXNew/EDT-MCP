// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validates adjustable Boolean properties and resolves their role overrides. */
final class MetadataFlagPreparation
{
    private MetadataFlagPreparation() { }

    /**
     * Validates an {@code ADJUSTABLE_BOOLEAN} property value and, on success, appends the prepared
     * change to {@code out}. A plain boolean addresses the nested {@code common} flag and keeps the
     * role values (issue #382); {@code {common?, roles?}} also edits the role values (issue #719).
     *
     * @param config the configuration the role names resolve in, may be {@code null}
     * @param name the property name (for the error text)
     * @param value the raw wire value as a string ({@code null} for an object)
     * @param prop the property entry
     * @param info the introspected property
     * @param out the prepared-change sink
     * @return a JSON error, or {@code null} on success
     */
    static String prepareAdjustableBoolean(Configuration config, String name, String value,
        JsonObject prop, PropertyInfo info, List<PreparedChange> out)
    {
        JsonElement raw = prop.get(KEY_VALUE);
        if (raw != null && raw.isJsonObject())
        {
            return prepareAdjustableBooleanObject(config, name, raw.getAsJsonObject(), info, out);
        }
        Boolean b = MetadataPropertyValues.parseBoolean(value);
        if (b == null)
        {
            return ToolResult.error("'" + (value != null ? value : String.valueOf(raw)) //$NON-NLS-1$
                + "' is not a valid boolean for '" + name //$NON-NLS-1$
                + "'. Use true or false, or {common?: bool, roles?: {'Role.<Name>': true|false|'default'}} " //$NON-NLS-1$
                + "to set per-role values.").toJson(); //$NON-NLS-1$
        }
        out.add(MetadataValueChanges.adjustableBoolean(info.feature, b.booleanValue()));
        return null;
    }

    /**
     * The object form of an {@code ADJUSTABLE_BOOLEAN}: {@code common} optional, {@code roles} a map of
     * role (by {@code Role.<Name>} or bare Name) to {@code true} / {@code false} / {@code 'default'}
     * (drops the role's value). Every role is resolved here, before anything is written.
     */
    static String prepareAdjustableBooleanObject(Configuration config, String name, JsonObject value,
        PropertyInfo info, List<PreparedChange> out)
    {
        String shape = "{common?: true|false, roles?: {'Role.<Name>': true|false|'default'}}"; //$NON-NLS-1$
        for (String key : value.keySet())
        {
            if (!KEY_COMMON.equals(key) && !KEY_ROLES.equals(key))
            {
                return ToolResult.error("'" + name + "' has no member '" + key + "'. Use " + shape + ".") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    .toJson();
            }
        }
        Boolean common = null;
        if (value.has(KEY_COMMON))
        {
            common = AdjustableBooleanSupport.booleanValue(value.get(KEY_COMMON));
            if (common == null)
            {
                return ToolResult.error("'" + name + "'.common must be true or false, got " //$NON-NLS-1$ //$NON-NLS-2$
                    + value.get(KEY_COMMON) + ".").toJson(); //$NON-NLS-1$
            }
        }
        Map<Role, Boolean> roles = new LinkedHashMap<>();
        String error = prepareRoleOverrides(config, name, value, roles);
        if (error != null)
        {
            return error;
        }
        if (common == null && roles.isEmpty())
        {
            return ToolResult.error("'" + name + "' changes nothing: give 'common' and/or 'roles' - " + shape //$NON-NLS-1$ //$NON-NLS-2$
                + ". A null role value is dropped in transit; use 'default' to drop a role's value.").toJson(); //$NON-NLS-1$
        }
        out.add(MetadataValueChanges.adjustableBoolean(info.feature, new AdjustableBooleanEdit(common, roles)));
        return null;
    }

    private static String prepareRoleOverrides(Configuration config, String name, JsonObject value,
        Map<Role, Boolean> roles)
    {
        if (!value.has(KEY_ROLES))
        {
            return null;
        }
        JsonElement rolesEl = value.get(KEY_ROLES);
        if (!rolesEl.isJsonObject())
        {
            return ToolResult.error("'" + name + "'.roles must be an object keyed by role, e.g. " //$NON-NLS-1$ //$NON-NLS-2$
                + "{'Role.Manager': false}; got " + rolesEl + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        for (Map.Entry<String, JsonElement> entry : rolesEl.getAsJsonObject().entrySet())
        {
            Role role = AdjustableBooleanSupport.resolveRole(config, entry.getKey(), true);
            if (role == null)
            {
                return ToolResult.error("'" + name + "'.roles: '" + entry.getKey() //$NON-NLS-1$ //$NON-NLS-2$
                    + "' is not a role of the configuration. Name it as 'Role.<Name>' or '<Name>' by its " //$NON-NLS-1$
                    + "programmatic Name; get_metadata_objects with metadataType 'Role' lists them.") //$NON-NLS-1$
                    .toJson();
            }
            if (roles.containsKey(role))
            {
                return ToolResult.error("'" + name + "'.roles names the role '" + role.getName() //$NON-NLS-1$ //$NON-NLS-2$
                    + "' twice (as '" + entry.getKey() + "' too). Give each role once.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            JsonElement roleValue = entry.getValue();
            Boolean state = AdjustableBooleanSupport.isDefaultToken(roleValue) ? null
                : AdjustableBooleanSupport.booleanValue(roleValue);
            if (state == null && !AdjustableBooleanSupport.isDefaultToken(roleValue))
            {
                return ToolResult.error("'" + name + "'.roles['" + entry.getKey() //$NON-NLS-1$ //$NON-NLS-2$
                    + "'] must be true, false or 'default' (drops the role's value), got " + roleValue //$NON-NLS-1$
                    + ".").toJson(); //$NON-NLS-1$
            }
            roles.put(role, state);
        }
        return null;
    }
}
