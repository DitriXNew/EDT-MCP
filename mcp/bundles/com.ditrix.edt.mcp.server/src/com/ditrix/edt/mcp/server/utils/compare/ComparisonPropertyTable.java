/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.ComparisonCollectionDelta.collectionDelta;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.NOT_DETERMINED;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.NO_DIFFERENCES;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.SIDES;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.label;

import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.Request;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonProperties.PropertyDigest;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonProperties.PropertyRow;

/** Renders the ordered three-side property rows and their comparison coverage. */
final class ComparisonPropertyTable
{
    private ComparisonPropertyTable()
    {
    }

    static void appendProperties(StringBuilder sb, Request request,
        PropertyDigest properties, boolean finished)
    {
        sb.append("## Properties\n\n"); //$NON-NLS-1$
        if (!properties.read)
        {
            sb.append("_(compared objects were not read for this call)_\n\n"); //$NON-NLS-1$
            return;
        }
        if (properties.presentSides == 0)
        {
            sb.append("_(this node carries no compared model objects)_\n\n"); //$NON-NLS-1$
            return;
        }

        int total = properties.ordered.size();
        int shown = Math.min(total, request.limit);
        sb.append("**Properties:** ").append(total).append(" (").append(properties.differing.size()) //$NON-NLS-1$ //$NON-NLS-2$
            .append(" differing"); //$NON-NLS-1$
        if (!properties.undetermined.isEmpty())
        {
            sb.append(", ").append(properties.undetermined.size()).append(" not readable"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append(')').append(Pagination.truncationNotice(shown, total)).append("\n\n"); //$NON-NLS-1$

        if (total == 0)
        {
            sb.append("_(no comparable properties on this node)_\n\n"); //$NON-NLS-1$
            return;
        }

        appendRows(sb, properties, shown);
        if (properties.differing.isEmpty())
        {
            // "Nothing differs" is a claim about a COMPARISON, and one object is not a comparison:
            // with a single side present the other columns are empty because the object is absent,
            // not because the sides agree. Saying "no differences" there is the same lie the
            // unfinished guard exists to prevent, one level down.
            if (properties.presentSides < 2)
            {
                sb.append("_Only one side carries this object, so its properties have nothing to " //$NON-NLS-1$
                    + "be compared against._\n\n"); //$NON-NLS-1$
            }
            else if (!properties.undetermined.isEmpty())
            {
                // The same lie again, one step subtler: none of the rows that COULD be read
                // differ, but some could not be read at all, and "no differences" would cover
                // both with one word.
                sb.append("_No differences among the properties that could be read; ") //$NON-NLS-1$
                    .append(properties.undetermined.size())
                    .append(" could not be read on at least one side and are not claimed either " //$NON-NLS-1$
                        + "way._\n\n"); //$NON-NLS-1$
            }
            else
            {
                // NOT guarded by the scope caveat, and that is deliberate: these rows are this
                // server's own read of the matched objects through EMF, not the engine's
                // comparison, so the exclusion the engine applies to its own features never
                // reached them. The scope notice at the top of the document says so explicitly
                // rather than leaving the reader to assume this table is affected too.
                sb.append('_').append(finished ? NO_DIFFERENCES : NOT_DETERMINED)
                    .append(" in the compared properties._\n\n"); //$NON-NLS-1$
            }
        }
    }

    private static void appendRows(StringBuilder sb, PropertyDigest properties, int shown)
    {
        sb.append(MarkdownUtils.tableHeader("Property", "Main", "Other", "Ancestor")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (int i = 0; i < shown; i++)
        {
            String name = properties.ordered.get(i);
            PropertyRow row = properties.rows.get(name);
            String[] values = row.values.clone();
            if (properties.differing.contains(name))
            {
                for (int side = 0; side < SIDES.length; side++)
                {
                    values[side] = collectionDelta(row, side);
                }
            }
            sb.append(MarkdownUtils.tableRow(label(name), values[0], values[1], values[2]));
        }
        sb.append('\n');
    }
}
