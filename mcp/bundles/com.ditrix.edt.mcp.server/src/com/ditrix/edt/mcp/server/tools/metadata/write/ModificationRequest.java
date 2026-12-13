/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public final class ModificationRequest
{
    private ModificationRequest() { }

    /**
     * The parsed + validated arguments of one modify_metadata call (built by
     * {@link ModifyMetadataService#parseModifyArgs}): the addressed project / FQN, the generic 'properties' list, the
     * payload surfaces (role / membership content) with their presence flags, and
     * the yo-normalization report. When {@link #error} is non-null (a ready JSON error), the other
     * fields must not be used.
     */
    static final class ModifyArgs
    {
        /** A ready {@link ToolResult#error} JSON when parsing / validation failed, else {@code null}. */
        String error;
        String projectName;
        String fqn;
        List<JsonObject> properties;
        List<JsonObject> rolePayloadRights;
        List<JsonObject> rolePayloadTemplates;
        JsonObject roleProperties;
        boolean hasRolePayload;
        List<JsonObject> content;
        boolean hasContentPayload;
        List<JsonObject> commands;
        boolean hasCommandsPayload;
        MdNameNormalizer.Report normReport;
    }

    /**
     * Parses + validates the raw request arguments into a {@link ModifyArgs} bundle: the addressed
     * project / FQN, the generic 'properties' list, the Role payload ('rights' / 'templates' /
     * 'roleProperties'), the membership 'content' payload and the yo-normalization report. {@link ModifyArgs#error} is
     * non-null (a ready JSON error) when a required argument is missing, a payload argument is
     * malformed, or no payload at all was supplied. Extracted verbatim from
     * {@link ModifyMetadataService#executeOnUiThread}.
     */
    static ModifyArgs parse(Map<String, String> params)
    {
        ModifyArgs args = new ModifyArgs();
        args.error = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, "fqn"); //$NON-NLS-1$
        if (args.error != null)
        {
            return args;
        }
        args.projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        args.fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        boolean normalizeYo = JsonUtils.extractBooleanArgument(params, "normalizeYo", true); //$NON-NLS-1$
        // A 'properties' of another shape is refused, never read as "no properties": that read answered
        // "properties is required" for an object, and dropped it silently beside another payload (#930).
        String propertiesShape = JsonArrayArguments.objectArrayShapeError(params, "properties"); //$NON-NLS-1$
        if (propertiesShape != null)
        {
            args.error = ToolResult.error(propertiesShape + ModificationTarget.NOTHING_CHANGED).toJson();
            return args;
        }
        args.properties = JsonArrayArguments.extractObjectArray(params, "properties"); //$NON-NLS-1$

        // Role payload (rights[] / templates[] / roleProperties): dispatched when the resolved FQN is a
        // Role. When present, 'properties' is optional (a role is modified through the rights surface,
        // not the generic property bag).
        args.rolePayloadRights = JsonArrayArguments.extractObjectArray(params, ModifyMetadataService.KEY_RIGHTS);
        args.rolePayloadTemplates = JsonArrayArguments.extractObjectArray(params, ModifyMetadataService.KEY_TEMPLATES);
        args.roleProperties = parseRolePropertiesArg(params);
        args.hasRolePayload = !args.rolePayloadRights.isEmpty()
            || !args.rolePayloadTemplates.isEmpty() || args.roleProperties != null;

        // Membership content payload (content[]): one generic list dispatched by the resolved FQN's
        // kind (a CommonAttribute's / a Catalog's owners, an ExchangePlan's content objects, a
        // Document's register records). When present, 'properties' is optional (the membership list is
        // edited through its own surface, not the generic property bag) - mirrors the Role rights[]
        // precedent.
        args.content = JsonArrayArguments.extractObjectArray(params, ModifyMetadataService.KEY_CONTENT);
        args.hasContentPayload = !args.content.isEmpty();

        // Command-interface payload (commands[]): only for a section's command interface FQN.
        args.commands = new ArrayList<>();
        String commandsError = parseCommandsArg(params, args.commands);
        if (commandsError != null)
        {
            args.error = commandsError;
            return args;
        }
        args.hasCommandsPayload = !args.commands.isEmpty();

        if (args.properties.isEmpty() && !args.hasRolePayload && !args.hasContentPayload
            && !args.hasCommandsPayload)
        {
            args.error = ToolResult.error("properties is required: provide at least one {name, value} to " //$NON-NLS-1$
                + "set, e.g. [{name: 'comment', value: 'Goods'}]. For a Role FQN, provide 'rights', " //$NON-NLS-1$
                + "'templates' or 'roleProperties' instead; for a CommonAttribute / ExchangePlan / " //$NON-NLS-1$
                + "Catalog / Document / Subsystem FQN, provide 'content' instead; " //$NON-NLS-1$
                + "for a command interface FQN " //$NON-NLS-1$
                + "('Subsystem.<Name>.CommandInterface'), provide 'commands' instead.").toJson(); //$NON-NLS-1$
            return args;
        }

        // 'ё'->'е' normalization is applied at the parse step to every localized-string / free-text
        // value being set (synonym / comment / title / ...), matching mdo-ru-name-unallowed-letter.
        // Rename is out of scope here, so there is no Name to normalize.
        args.normReport = new MdNameNormalizer.Report(normalizeYo);
        return args;
    }

    /**
     * Reads the 'commands' payload strictly: a skipped entry would apply part of a batch that is
     * validated as a whole.
     *
     * @param params the tool parameters
     * @param into receives the entries
     * @return a ready JSON error, or {@code null}
     */
    public static String parseCommandsArg(Map<String, String> params, List<JsonObject> into)
    {
        String raw = params.get(ModifyMetadataService.KEY_COMMANDS);
        if (raw == null || raw.trim().isEmpty())
        {
            return null;
        }
        JsonElement parsed;
        try
        {
            parsed = JsonParser.parseString(raw.trim());
        }
        catch (RuntimeException e)
        {
            parsed = null;
        }
        if (parsed != null && parsed.isJsonNull())
        {
            return null;
        }
        if (parsed == null || !parsed.isJsonArray())
        {
            return ToolResult.error("'commands' must be an array of {command, visible?, roles?, group?, " //$NON-NLS-1$
                + "after? | before?} objects, e.g. [{command:'Report.Sales.StandardCommand.Open', " //$NON-NLS-1$
                + "visible:false}].").toJson(); //$NON-NLS-1$
        }
        return collectCommands(parsed.getAsJsonArray(), into);
    }

    private static String collectCommands(JsonArray array, List<JsonObject> into)
    {
        for (int i = 0; i < array.size(); i++)
        {
            JsonElement entry = array.get(i);
            if (!entry.isJsonObject())
            {
                return ToolResult.error("commands[" + i + "] must be an object {command, visible?, roles?, " //$NON-NLS-1$ //$NON-NLS-2$
                    + "group?, after? | before?}, got " + entry + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            String invalid = CommandInterfaceSection.validateMainSectionEntry(entry.getAsJsonObject(),
                "commands[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (invalid != null)
            {
                return ToolResult.error(invalid).toJson();
            }
            into.add(entry.getAsJsonObject());
        }
        return null;
    }

    /**
     * Parses the optional {@code roleProperties} argument (a single JSON object) from the raw params.
     * Returns {@code null} when the argument is absent or is not a JSON object (an invalid shape is
     * surfaced later by {@link RoleRightsWriter}'s validation). Kept separate from the array parsing
     * because {@link JsonUtils} has no single-object extractor.
     */
    private static JsonObject parseRolePropertiesArg(Map<String, String> params)
    {
        String raw = params.get(ModifyMetadataService.KEY_ROLE_PROPERTIES);
        if (raw == null || raw.trim().isEmpty())
        {
            return null;
        }
        try
        {
            JsonElement element = JsonParser.parseString(raw.trim());
            return element.isJsonObject() ? element.getAsJsonObject() : null;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }
}
