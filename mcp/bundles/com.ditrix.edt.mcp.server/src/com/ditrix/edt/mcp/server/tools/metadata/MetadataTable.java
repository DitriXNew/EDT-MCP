/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import com.ditrix.edt.mcp.server.utils.MarkdownUtils;

/** Writes escaped Markdown table cells, headings and truncation notices. */
final class MetadataTable
{
    private MetadataTable()
    {
    }

    /**
     * Escapes special markdown characters in table cells.
     */
    static String escapeTableCell(String value)
    {
        if (value == null)
        {
            return AbstractMetadataFormatter.DASH;
        }
        return MarkdownUtils.escapeForTable(value);
    }

    /**
     * Starts a markdown table with given headers.
     */
    static void startTable(StringBuilder sb, String... headers)
    {
        sb.append("| "); //$NON-NLS-1$
        for (int i = 0; i < headers.length; i++)
        {
            if (i > 0)
            {
                sb.append(" | "); //$NON-NLS-1$
            }
            sb.append(headers[i]);
        }
        sb.append(" |\n"); //$NON-NLS-1$

        sb.append("|"); //$NON-NLS-1$
        for (int i = 0; i < headers.length; i++)
        {
            sb.append("---|"); //$NON-NLS-1$
        }
        sb.append("\n"); //$NON-NLS-1$
    }

    /**
     * Adds a row to markdown table.
     */
    static void addTableRow(StringBuilder sb, String... values)
    {
        sb.append("| "); //$NON-NLS-1$
        for (int i = 0; i < values.length; i++)
        {
            if (i > 0)
            {
                sb.append(" | "); //$NON-NLS-1$
            }
            sb.append(escapeTableCell(values[i]));
        }
        sb.append(" |\n"); //$NON-NLS-1$
    }

    /**
     * Adds a property row (Property | Value format).
     */
    static void addPropertyRow(StringBuilder sb, String property, String value)
    {
        addTableRow(sb, property, value != null ? value : AbstractMetadataFormatter.DASH);
    }

    /**
     * Adds a property row with boolean value.
     */
    static void addPropertyRow(StringBuilder sb, String property, boolean value)
    {
        addTableRow(sb, property, MetadataScalarValues.formatBoolean(value));
    }

    /**
     * Adds a property row with integer value.
     */
    static void addPropertyRow(StringBuilder sb, String property, int value)
    {
        addTableRow(sb, property, String.valueOf(value));
    }

    /**
     * Creates a section header.
     */
    static void addSectionHeader(StringBuilder sb, String title)
    {
        sb.append("\n### ").append(title).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Creates main object header.
     */
    static void addMainHeader(StringBuilder sb, String type, String name)
    {
        sb.append("## ").append(type).append(": ").append(name).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Appends a single section-truncation notice row to a two-column table. Emitted
     * only when a reflection dump exceeded {@link AbstractMetadataFormatter#MAX_DYNAMIC_ROWS}; it tells the
     * agent how many rows were omitted and how to see more. Both cells go through
     * the shared row escaping (via {@link #addTableRow}), so the notice can never
     * break the table.
     *
     * @param sb the table being built
     * @param omitted the number of rows omitted (must be positive to be meaningful)
     * @param unit the plural noun describing the omitted rows (e.g. "properties")
     */
    static void appendTruncatedRow(StringBuilder sb, int omitted, String unit)
    {
        addTableRow(sb, "[truncated]", //$NON-NLS-1$
            omitted + " more " + unit + " omitted (section capped at " //$NON-NLS-1$ //$NON-NLS-2$
                + AbstractMetadataFormatter.MAX_DYNAMIC_ROWS + "; query a more specific fqn for the rest)"); //$NON-NLS-1$
    }
}
