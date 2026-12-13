/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.ControlledMetadataProperties;
import com.ditrix.edt.mcp.server.utils.ExtensionServices;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.PersistedContents;

/** Compares adopted properties and pages the differences. */
public final class ControlledMismatches
{
    private ControlledMismatches()
    {
    }

    public record MismatchPage(int limit, int offset) { }

    private static record ControlledRow(String fqn, ControlledMetadataProperties.Row comparison) { }

    public static String renderControlledMismatches(MetadataScope scope, List<String> fqns, MismatchPage page,
        Function<MdObject, List<ControlledMetadataProperties.Row>> compare)
    {
        Set<MdObject> visited = new LinkedHashSet<>();
        List<ControlledRow> rows = new ArrayList<>();
        for (String fqn : fqns)
        {
            // The extension's root (issue #1063) lists the state of each of its controlled properties; it is
            // read on its own, never with the descendants - those are every top object of the configuration.
            ConfigurationRoot.Resolution root = ConfigurationRoot.resolve(scope, fqn);
            if (root != null)
            {
                if (root.error != null)
                {
                    return ToolResult.error(root.error).toJson();
                }
                collectControlledRows((MdObject)root.node.object, compare, visited, rows);
                continue;
            }
            MdObject target = MetadataNodeResolver.resolveAddress(scope, fqn, true);
            if (target == null || target instanceof Configuration)
            {
                return ToolResult.error("Cannot check controlled properties for '" + fqn
                    + "'. Use get_metadata_objects to list valid extension object FQNs.").toJson();
            }
            collectControlledRows(target, compare, visited, rows);
            for (EObject child : PersistedContents.descendants(target))
            {
                if (child instanceof MdObject member)
                {
                    collectControlledRows(member, compare, visited, rows);
                }
            }
        }
        return renderPage(page, rows, visited.size());
    }

    private static String renderPage(MismatchPage page, List<ControlledRow> rows, int visitedCount)
    {
        int start = Math.min(page.offset(), rows.size());
        int end = Math.min(start + page.limit(), rows.size());
        long mismatches = rows.stream().filter(row -> row.comparison.status()
            == ControlledMetadataProperties.Status.MISMATCH).count();
        StringBuilder result = new StringBuilder("## Controlled property mismatches\n\n")
            .append("**Mismatches:** ").append(mismatches)
            .append(" · **Unavailable:** ").append(rows.stream().filter(row -> row.comparison.status()
                == ControlledMetadataProperties.Status.UNAVAILABLE).count())
            .append(" · **Adopted objects scanned:** ").append(visitedCount)
            .append(start == end && !rows.isEmpty() ? " (no rows at offset " + page.offset() + ")"
                : Pagination.pageNotice(start, end - start, rows.size())).append("\n\n");
        if (start < end)
        {
            result.append(MarkdownUtils.tableHeader("Object", "Property", "Controlled", "Base", "Status"));
            for (ControlledRow row : rows.subList(start, end))
            {
                var comparison = row.comparison;
                result.append(MarkdownUtils.tableRow(row.fqn, comparison.property(), comparison.controlled(),
                    comparison.base(), comparison.status().toString()));
            }
        }
        return result.toString();
    }

    private static void collectControlledRows(MdObject object,
        Function<MdObject, List<ControlledMetadataProperties.Row>> compare, Set<MdObject> visited, List<ControlledRow> rows)
    {
        if (ExtensionServices.isAdopted(object) && visited.add(object))
        {
            for (var row : compare.apply(object))
            {
                rows.add(new ControlledRow(object instanceof Configuration ? ConfigurationRoot.FQN
                    : MetadataNodeResolver.addressOf(object), row));
            }
        }
    }
}
