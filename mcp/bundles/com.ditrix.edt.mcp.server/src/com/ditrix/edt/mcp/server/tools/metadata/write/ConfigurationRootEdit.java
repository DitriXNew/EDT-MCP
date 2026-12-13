/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyValues.asString;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

/** Validates writes to the configuration root and reports extension-specific consequences. */
final class ConfigurationRootEdit
{
    private ConfigurationRootEdit() { }

    /**
     * The warnings a write of an extension root's own settings deserves (issue #1062): what EDT does NOT do
     * when {@code namePrefix} changes or {@code keepMappingToExtendedConfigurationObjectsByIDs} is turned off.
     * Package-visible for tests.
     *
     * @param properties the 'properties' entries of the call
     * @return the warnings, empty when none applies
     */
    static List<String> rootWarnings(List<JsonObject> properties)
    {
        List<String> warnings = new ArrayList<>();
        if (properties == null)
        {
            return warnings;
        }
        for (JsonObject entry : properties)
        {
            JsonElement name = entry.get("name"); //$NON-NLS-1$
            if (name == null || !name.isJsonPrimitive())
            {
                continue;
            }
            String property = name.getAsString();
            if ("namePrefix".equalsIgnoreCase(property)) //$NON-NLS-1$
            {
                warnings.add("namePrefix was changed, but EDT renames nothing: the objects the extension already " //$NON-NLS-1$
                    + "has keep their names and no longer match the new prefix"); //$NON-NLS-1$
            }
            else if ("keepMappingToExtendedConfigurationObjectsByIDs".equalsIgnoreCase(property)) //$NON-NLS-1$
            {
                addMappingWarning(warnings, entry);
            }
        }
        return warnings;
    }

    private static void addMappingWarning(List<String> warnings, JsonObject entry)
    {
        JsonElement value = entry.get("value"); //$NON-NLS-1$
        if (value != null && value.isJsonPrimitive() && "false".equalsIgnoreCase(value.getAsString())) //$NON-NLS-1$
        {
            warnings.add("keepMappingToExtendedConfigurationObjectsByIDs is now false: objects adopted " //$NON-NLS-1$
                + "while it is off carry no extendedConfigurationObject UUID and stay without one after it " //$NON-NLS-1$
                + "is turned on again"); //$NON-NLS-1$
        }
        else if (value != null && value.isJsonPrimitive() && "true".equalsIgnoreCase(value.getAsString())) //$NON-NLS-1$
        {
            warnings.add("keepMappingToExtendedConfigurationObjectsByIDs is now true: EDT does not " //$NON-NLS-1$
                + "backfill extendedConfigurationObject for objects adopted while mapping was off, so those " //$NON-NLS-1$
                + "objects stay without a UUID"); //$NON-NLS-1$
        }
    }

    /** Appends {@link #rootWarnings} to the confirmation message of a successful root write. */
    static String withRootWarnings(String result, List<JsonObject> properties, IProject project)
    {
        List<String> warnings = rootWarnings(properties);
        if (result == null)
        {
            return result;
        }
        try
        {
            JsonObject json = JsonParser.parseString(result).getAsJsonObject();
            JsonElement message = json.get(McpKeys.MESSAGE);
            if (message == null || !message.isJsonPrimitive() || !json.has(PropertyWriteOutcome.KEY_APPLIED))
            {
                return result;
            }
            JsonElement applied = json.get(PropertyWriteOutcome.KEY_APPLIED);
            if (applied.isJsonArray() && applied.getAsJsonArray().contains(
                new JsonPrimitive(MdClassPackage.Literals.CONFIGURATION__COMPATIBILITY_MODE.getName())))
            {
                warnings.addAll(ConfigurationRoot.compatibilityWarnings(project));
            }
            if (warnings.isEmpty())
            {
                return result;
            }
            json.addProperty(McpKeys.MESSAGE, message.getAsString() + "; " + String.join("; ", warnings)); //$NON-NLS-1$ //$NON-NLS-2$
            return json.toString();
        }
        catch (RuntimeException e)
        {
            return result;
        }
    }

    /**
     * The refusal of a payload other than 'properties' on the configuration root (a 'commands' payload is
     * refused by the command-interface dispatch before this). Package-visible for tests.
     *
     * @param rolePayload whether a role payload was sent
     * @param contentPayload whether a 'content' payload was sent
     * @return the refusal naming the payload, or {@code null} when none was sent
     */
    static String configurationRootPayloadError(boolean rolePayload, boolean contentPayload)
    {
        String payload;
        if (rolePayload)
        {
            payload = "a role payload ('rights' / 'templates' / 'roleProperties')"; //$NON-NLS-1$
        }
        else if (contentPayload)
        {
            payload = "'content'"; //$NON-NLS-1$
        }
        else
        {
            return null;
        }
        return "'" + ConfigurationRoot.FQN + "' (the configuration root) accepts only 'properties'; " //$NON-NLS-1$ //$NON-NLS-2$
            + payload + " is not taken there. Set its properties as properties=[{name, value, language?}]."; //$NON-NLS-1$
    }

    static String configurationRootPropertiesError(List<JsonObject> properties, boolean extension,
        boolean mobileOnly)
    {
        if (properties == null)
        {
            return null;
        }
        for (JsonObject prop : properties)
        {
            String name = asString(prop.get("name")); //$NON-NLS-1$
            if (name == null || name.isEmpty())
            {
                return "Each entry in 'properties' needs a non-empty 'name'."; //$NON-NLS-1$
            }
            if (!ConfigurationRoot.isSettable(name, extension, mobileOnly))
            {
                return ConfigurationRoot.notSettableMessage(name, extension, mobileOnly);
            }
        }
        return null;
    }
}
