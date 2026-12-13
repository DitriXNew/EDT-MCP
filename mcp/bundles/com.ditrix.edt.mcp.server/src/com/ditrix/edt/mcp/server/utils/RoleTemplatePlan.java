// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.rights.model.RoleDescription;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.RoleRightsWriter.RoleWriteException;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Detached RLS template snapshots and preflight; never carries model objects across projects. */
final class RoleTemplatePlan
{
    record Source(String projectName, String roleFqn, String name) { }
    record Entry(String op, String name, String condition, boolean unchanged) { }

    @FunctionalInterface
    interface SourceReader
    {
        String read(Source source);
    }

    private RoleTemplatePlan() { }

    static String validate(JsonObject entry)
    {
        for (String key : List.of("name", "condition", "fromRole", "fromProject", "fromName")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            if (entry.has(key) && (text(entry, key) == null || text(entry, key).isBlank()))
            {
                return ToolResult.error("Template '" + key + "' must be a non-empty string; got " //$NON-NLS-1$ //$NON-NLS-2$
                    + entry.get(key) + ". Supply a string or omit the optional field.").toJson(); //$NON-NLS-1$
            }
        }
        if (entry.has("fromRole") && entry.has("condition")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return ToolResult.error("Template 'fromRole' and 'condition' are mutually exclusive; " //$NON-NLS-1$
                + "supply only one.").toJson(); //$NON-NLS-1$
        }
        return validateCopyOrigin(entry);
    }

    private static String validateCopyOrigin(JsonObject entry)
    {
        if ((entry.has("fromProject") || entry.has("fromName")) && !entry.has("fromRole")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            return ToolResult.error("Template 'fromProject' / 'fromName' requires 'fromRole'; " //$NON-NLS-1$
                + "supply the source Role FQN or omit the source fields.").toJson(); //$NON-NLS-1$
        }
        String op = RoleRightsWriter.templateOp(entry);
        if ("delete".equals(op)) //$NON-NLS-1$
        {
            return entry.has("fromRole") ? ToolResult.error("Template op 'delete' cannot copy fromRole; " //$NON-NLS-1$ //$NON-NLS-2$
                + "omit the source fields or use add / edit.").toJson() : null; //$NON-NLS-1$
        }
        if (!entry.has("condition") && !entry.has("fromRole")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return ToolResult.error("Template " + op + " needs 'condition' or 'fromRole'; supply exactly one.") //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }
        return null;
    }

    /** Resolve every source before entering the destination's transaction or committing any task. */
    static List<Entry> resolve(String projectName, List<JsonObject> templates, SourceReader reader)
    {
        List<Entry> result = new ArrayList<>(templates.size());
        for (JsonObject entry : templates)
        {
            String name = text(entry, "name"); //$NON-NLS-1$
            String condition = text(entry, "condition"); //$NON-NLS-1$
            if (entry.has("fromRole")) //$NON-NLS-1$
            {
                Source source = new Source(entry.has("fromProject") ? text(entry, "fromProject") : projectName, //$NON-NLS-1$ //$NON-NLS-2$
                    text(entry, "fromRole"), entry.has("fromName") ? text(entry, "fromName") : name); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                condition = reader.read(source);
            }
            result.add(new Entry(RoleRightsWriter.templateOp(entry), name, condition, false));
        }
        return result;
    }

    static String readSource(Source source)
    {
        ProjectContext context = ProjectContext.of(source.projectName());
        if (!context.exists())
        {
            throw refusal(ProjectContext.notFoundMessage(source.projectName()));
        }
        return ReadToolExecution.readOnHost(context.project(), "Read RLS template source", () -> { //$NON-NLS-1$
            var root = ProjectContext.resolveMetadataRoot(source.projectName());
            if (!root.ok())
            {
                throw new RoleWriteException(root.errorJson());
            }
            return readSource(root.scope(), source);
        });
    }

    /** Called within the source project's read boundary. Only the exact condition string escapes. */
    static String readSource(MetadataScope scope, Source source)
    {
        var resolved = MetadataNodeResolver.resolveExistingWithYoFallback(scope, source.roleFqn());
        if (resolved.node == null || !(resolved.node.object instanceof Role role))
        {
            throw refusal("Source role '" + source.roleFqn() + "' not found in project '" //$NON-NLS-1$ //$NON-NLS-2$
                + source.projectName() + "'; use get_metadata_objects to select a Role FQN by programmatic Name."); //$NON-NLS-1$
        }
        Map<String, String> templates = snapshot(role.getRights() instanceof RoleDescription description
            ? description : null);
        if (!templates.containsKey(source.name()))
        {
            throw refusal("Source template '" + source.name() + "' not found in " + source.roleFqn() //$NON-NLS-1$ //$NON-NLS-2$
                + " (project '" + source.projectName() + "'); use get_metadata_details to select fromName."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return templates.get(source.name());
    }

    /** Called inside a read boundary, before bootstrap; absent rights means an empty template set. */
    static Map<String, String> snapshot(RoleDescription description)
    {
        Map<String, String> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        var templates = description != null ? description.getTemplates() : null;
        if (templates != null)
        {
            for (var template : templates)
            {
                result.put(template.getName(), template.getCondition());
            }
        }
        return result;
    }

    /** Simulates ordered operations so a later conflict refuses before any earlier task commits. */
    static List<Entry> plan(Map<String, String> existing, List<Entry> entries)
    {
        Map<String, String> state = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        state.putAll(existing);
        List<Entry> result = new ArrayList<>(entries.size());
        for (Entry entry : entries)
        {
            boolean present = state.containsKey(entry.name());
            boolean unchanged = false;
            if ("add".equals(entry.op())) //$NON-NLS-1$
            {
                if (present && !java.util.Objects.equals(state.get(entry.name()), entry.condition()))
                {
                    throw refusal("RLS template '" + entry.name() //$NON-NLS-1$
                        + "' already exists with different text; use op 'edit' to replace it."); //$NON-NLS-1$
                }
                unchanged = present;
            }
            else if (!present)
            {
                throw refusal("RLS template '" + entry.name() //$NON-NLS-1$
                    + "' not found; use get_metadata_details to select a template or op 'add' to create it."); //$NON-NLS-1$
            }
            if ("delete".equals(entry.op())) //$NON-NLS-1$
            {
                state.remove(entry.name());
            }
            else
            {
                state.put(entry.name(), entry.condition());
            }
            result.add(new Entry(entry.op(), entry.name(), entry.condition(), unchanged));
        }
        return result;
    }

    private static String text(JsonObject object, String key)
    {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            ? value.getAsString() : null;
    }

    private static RoleWriteException refusal(String message)
    {
        return new RoleWriteException(ToolResult.error(message).toJson());
    }
}
