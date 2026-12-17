/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import java.util.List;

import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccounts;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.PredefinedTree;

/** Renders the predefined item lists for object details. */
final class PredefinedRows
{
    private static final String DESCRIPTION = "Description"; //$NON-NLS-1$
    private static final String FOLDER = "Folder"; //$NON-NLS-1$
    private static final String PARENT = "Parent"; //$NON-NLS-1$

    private PredefinedRows()
    {
    }

    /**
     * Renders the owner's "Predefined items" section: one row per item (recursively, items + content),
     * with a per-owner-kind column set. A Catalog / ChartOfCharacteristicTypes keeps the Phase-1 table
     * (Name / Code / Description / Type / Folder / Parent) byte-unchanged; a ChartOfAccounts /
     * ChartOfCalculationTypes gets its own owner-specific columns (issue #296 Phase 2/3). A no-op (no
     * section at all) when the owner has no predefined content yet.
     */
    static void appendPredefinedItems(StringBuilder sb, MdObject mdObject)
    {
        List<PredefinedTree.ItemRow> rows = PredefinedTree.listAll(mdObject);
        if (rows.isEmpty())
        {
            return;
        }
        sb.append("\n### Predefined items\n\n"); //$NON-NLS-1$
        if (mdObject instanceof ChartOfAccounts)
        {
            appendChartOfAccountsPredefinedRows(sb, rows);
        }
        else if (mdObject instanceof ChartOfCalculationTypes)
        {
            appendChartOfCalculationTypesPredefinedRows(sb, rows);
        }
        else
        {
            appendCatalogLikePredefinedRows(sb, rows);
        }
    }

    /**
     * The Phase-1 Catalog / ChartOfCharacteristicTypes predefined listing (byte-unchanged): the Parent
     * column shows nesting (top-level items carry {@link PropertyText#DASH}); the Type column is populated only for a
     * ChartOfCharacteristicTypes item's value type (issue #296 P2, dash for a Catalog item / an unset
     * type).
     */
    private static void appendCatalogLikePredefinedRows(StringBuilder sb,
        List<PredefinedTree.ItemRow> rows)
    {
        sb.append(MarkdownUtils.tableHeader("Name", "Code", DESCRIPTION, "Type", FOLDER, PARENT)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (PredefinedTree.ItemRow row : rows)
        {
            sb.append(MarkdownUtils.tableRow(row.name, PropertyText.valueOrDash(row.code), PropertyText.valueOrDash(row.description),
                PropertyText.valueOrDash(row.valueType), PropertyText.yesNo(row.isFolder), PropertyText.valueOrDash(row.parentName)));
        }
    }

    /**
     * The ChartOfAccounts predefined listing (issue #296 Phase 3): the account's Code / Description plus
     * Account type / Off-balance / Order and the joined reference lists (Accounting flags, Ext dimension
     * types), each dash-when-N/A. Folder is always a dash (a chart of accounts nests via childItems, not
     * the isFolder flag); Parent names the containing account (the childItems hierarchy that
     * {@link PredefinedTree#listAll} recurses).
     */
    private static void appendChartOfAccountsPredefinedRows(StringBuilder sb,
        List<PredefinedTree.ItemRow> rows)
    {
        sb.append(MarkdownUtils.tableHeader("Name", "Code", DESCRIPTION, "Account type", "Off-balance", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "Order", "Accounting flags", "Ext dimension types", FOLDER, PARENT)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (PredefinedTree.ItemRow row : rows)
        {
            sb.append(MarkdownUtils.tableRow(row.name, PropertyText.valueOrDash(row.code), PropertyText.valueOrDash(row.description),
                PropertyText.valueOrDash(row.accountType), PropertyText.nullableYesNo(row.offBalance), PropertyText.valueOrDash(row.order),
                PropertyText.valueOrDash(row.accountingFlags), PropertyText.valueOrDash(row.extDimensionTypes), PropertyText.DASH,
                PropertyText.valueOrDash(row.parentName)));
        }
    }

    /**
     * The ChartOfCalculationTypes predefined listing (issue #296 Phase 2): the calc type's Code /
     * Description plus the joined Base / Displaced / Leading sibling lists and Action period is base,
     * each dash-when-N/A. Folder and Parent are always a dash - a chart of calculation types is flat (no
     * folders, no nesting).
     */
    private static void appendChartOfCalculationTypesPredefinedRows(StringBuilder sb,
        List<PredefinedTree.ItemRow> rows)
    {
        sb.append(MarkdownUtils.tableHeader("Name", "Code", DESCRIPTION, "Base", "Displaced", "Leading", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "Action period is base", FOLDER, PARENT)); //$NON-NLS-1$
        for (PredefinedTree.ItemRow row : rows)
        {
            sb.append(MarkdownUtils.tableRow(row.name, PropertyText.valueOrDash(row.code), PropertyText.valueOrDash(row.description),
                PropertyText.valueOrDash(row.base), PropertyText.valueOrDash(row.displaced), PropertyText.valueOrDash(row.leading),
                PropertyText.nullableYesNo(row.actionPeriodIsBase), PropertyText.DASH, PropertyText.valueOrDash(row.parentName)));
        }
    }
}
