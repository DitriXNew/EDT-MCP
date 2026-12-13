/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import java.util.List;
import java.util.Objects;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccounts;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataDetailsRead.RenderContext;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.PredefinedContainers;
import com.ditrix.edt.mcp.server.utils.PredefinedDisplay;
import com.ditrix.edt.mcp.server.utils.PredefinedLookup;
import com.ditrix.edt.mcp.server.utils.PredefinedTree;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;

/** Resolves and formats individual predefined items. */
public final class PredefinedItemView
{
    private PredefinedItemView()
    {
    }

    /**
     * Renders a single PREDEFINED item's properties (issue #293). The predefined items are plain EMF
     * containment on the already-resolved {@code Configuration} - the SAME in-resource data the owner
     * FQN's own "Predefined items" section reads ({@link PredefinedRows#appendPredefinedItems}) - NOT a
     * lazily-loaded sub-resource like a form's content or a role's rights, so it needs no BM read
     * transaction and stays inspectable even before the project's BM model is built (matching the
     * owner-section behaviour: a client must not be able to read the whole table yet be denied a
     * single row of it).
     */
    static void appendPredefinedItemView(PredefinedWriter.PredefinedRef ref, String fqn, String normFqn,
        StringBuilder sb, List<String[]> failures, RenderContext ctx)
    {
        String rendered = renderPredefinedItemViewBody(ref, fqn, normFqn, failures, ctx);
        if (rendered != null)
        {
            sb.append(rendered);
            sb.append(MetadataDetailsView.SECTION_SEPARATOR);
        }
    }

    /**
     * The body of {@link #appendPredefinedItemView}: resolves the owner
     * (yo-fallback), finds the item (recursive, exact name match) and renders a Property/Value table
     * (Name / Code / Description / Value type / Folder / Parent / nested-item count when it is a
     * folder). Returns
     * the Markdown, or {@code null} after adding a {fqn, reason} failure row when the owner TYPE is
     * unsupported, the owner does not exist, or the item is not found - never a silent wrong render.
     * Package-private: the unit tests exercise it directly against an in-memory {@code Configuration}.
     */
    public static String renderPredefinedItemViewBody(PredefinedWriter.PredefinedRef ref, String fqn, String normFqn,
        List<String[]> failures, RenderContext ctx)
    {
        String ownerTypeErr = PredefinedWriter.unsupportedOwnerTypeError(ref.ownerType);
        if (ownerTypeErr != null)
        {
            failures.add(new String[] { fqn, ownerTypeErr });
            return null;
        }
        MetadataNodeResolver.ResolvedNode ownerResolved =
            MetadataNodeResolver.resolveExistingWithYoFallback(ctx.scope, ref.ownerFqn());
        if (ownerResolved.node == null)
        {
            failures.add(new String[] { fqn, "Owner object not found: " + ref.ownerFqn() //$NON-NLS-1$
                + ". Use get_metadata_objects to list available objects." }); //$NON-NLS-1$
            return null;
        }
        PredefinedLookup.ItemLookup lookup = PredefinedLookup.lookup(ownerResolved.node.object, ref.itemName);
        if (lookup == null)
        {
            failures.add(new String[] { fqn, "Predefined item not found: '" + ref.itemName + "' on " //$NON-NLS-1$ //$NON-NLS-2$
                + ref.ownerFqn() }); //$NON-NLS-1$
            return null;
        }
        PredefinedTree.ItemRow row = findItemRow(ownerResolved.node.object, lookup);
        return formatPredefinedItem(normFqn, lookup, ownerResolved.node.object, row);
    }

    /**
     * Finds the {@link PredefinedTree.ItemRow} for {@code lookup}'s item among the owner's flattened
     * listing - the SAME pre-order items+content walk {@link PredefinedLookup#lookup} used, matched on
     * Name and parent, so it is exactly the located item's row. This lets the single-item view CONSUME
     * the widened ItemRow (its owner-specific fields) rather than re-deriving them - the same source the
     * owner-level listing renders. Returns {@code null} only on an internal inconsistency (the located
     * item somehow not enumerated), which the caller then renders as dashes.
     */
    private static PredefinedTree.ItemRow findItemRow(MdObject owner, PredefinedLookup.ItemLookup lookup)
    {
        String name = lookup.item.getName();
        for (PredefinedTree.ItemRow row : PredefinedTree.listAll(owner))
        {
            if (name != null && name.equals(row.name)
                && Objects.equals(lookup.parentName, row.parentName))
            {
                return row;
            }
        }
        return null;
    }

    /**
     * Renders one predefined item's properties as a Property/Value Markdown table. The owner-specific
     * rows (issue #296 Phase 2/3) are gated on the owner kind: a ChartOfAccounts item adds Account type
     * / Off-balance / Order / Accounting flags / Ext dimension types; a ChartOfCalculationTypes item
     * adds Base / Displaced / Leading / Action period is base; a Catalog / ChartOfCharacteristicTypes
     * item renders none of them (Phase-1 output byte-unchanged). Each new value is sourced from the
     * widened {@code row} and follows the dash-when-N/A precedent of {@code formatValueType}. The Folder
     * row shows a dash for the two new kinds - a chart of accounts nests via its childItems, a chart of
     * calculation types is flat, and neither carries the Catalog/CCT {@code isFolder} flag.
     *
     * @param row the item's widened listing row (its owner-specific fields), or {@code null} on an
     *     internal inconsistency (owner-specific values then render as dashes)
     */
    private static String formatPredefinedItem(String normFqn, PredefinedLookup.ItemLookup lookup,
        EObject owner, PredefinedTree.ItemRow row)
    {
        PredefinedItem item = lookup.item;
        boolean chartOfAccounts = owner instanceof ChartOfAccounts;
        boolean chartOfCalculationTypes = owner instanceof ChartOfCalculationTypes;
        boolean newOwnerKind = chartOfAccounts || chartOfCalculationTypes;
        StringBuilder sb = new StringBuilder();
        sb.append("## Predefined item: ").append(normFqn).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(MarkdownUtils.tableHeader("Property", "Value")); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(MarkdownUtils.tableRow("Name", item.getName())); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Code", PropertyText.valueOrDash(PredefinedDisplay.displayCode(item)))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Description", PropertyText.valueOrDash(item.getDescription()))); //$NON-NLS-1$
        // Value type (issue #296 P2): meaningful only for a ChartOfCharacteristicTypes item - dash for
        // any other owner kind (a Catalog item has no such concept) or when unset.
        sb.append(MarkdownUtils.tableRow("Value type", PropertyText.valueOrDash(PredefinedDisplay.displayValueType(item)))); //$NON-NLS-1$
        if (chartOfAccounts)
        {
            appendChartOfAccountsItemRows(sb, row);
        }
        if (chartOfCalculationTypes)
        {
            appendChartOfCalculationTypesItemRows(sb, row);
        }
        // Folder: dash for the two new kinds (a chart of accounts nests via childItems, a chart of
        // calculation types is flat) - neither carries the Catalog/CCT isFolder flag; Yes/No otherwise.
        sb.append(MarkdownUtils.tableRow("Folder", //$NON-NLS-1$
            newOwnerKind ? PropertyText.DASH : PropertyText.yesNo(PredefinedContainers.isFolder(item))));
        sb.append(MarkdownUtils.tableRow("Parent", PropertyText.valueOrDash(lookup.parentName))); //$NON-NLS-1$
        // Nested items: a Catalog/CCT folder always reports its (possibly 0) descendant count; a chart of
        // accounts reports it only when the account actually nests child accounts (a flat calc type never
        // does, so its count stays 0 and the row is skipped).
        int descendants = PredefinedTree.countDescendants(item);
        boolean showNested = newOwnerKind ? descendants > 0 : PredefinedContainers.isFolder(item);
        if (showNested)
        {
            sb.append(MarkdownUtils.tableRow("Nested items", String.valueOf(descendants))); //$NON-NLS-1$
        }
        return sb.toString();
    }

    /**
     * Appends the ChartOfAccounts-specific single-item rows (issue #296 Phase 3): Account type /
     * Off-balance / Order and the joined reference lists (Accounting flags, Ext dimension types), each
     * dash-when-N/A. Sourced from the widened {@link PredefinedTree.ItemRow} (whose joined target-name
     * strings {@link PredefinedWriter} resolves from the live in-resource EObjects); this formatter only
     * renders them. A {@code null} row (internal inconsistency) renders every value as a dash.
     */
    private static void appendChartOfAccountsItemRows(StringBuilder sb, PredefinedTree.ItemRow row)
    {
        String accountType = row != null ? row.accountType : null;
        Boolean offBalance = row != null ? row.offBalance : null;
        String order = row != null ? row.order : null;
        String accountingFlags = row != null ? row.accountingFlags : null;
        String extDimensionTypes = row != null ? row.extDimensionTypes : null;
        sb.append(MarkdownUtils.tableRow("Account type", PropertyText.valueOrDash(accountType))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Off-balance", PropertyText.nullableYesNo(offBalance))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Order", PropertyText.valueOrDash(order))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Accounting flags", PropertyText.valueOrDash(accountingFlags))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Ext dimension types", PropertyText.valueOrDash(extDimensionTypes))); //$NON-NLS-1$
    }

    /**
     * Appends the ChartOfCalculationTypes-specific single-item rows (issue #296 Phase 2): the joined
     * Base / Displaced / Leading sibling lists and Action period is base, each dash-when-N/A. Sourced
     * from the widened {@link PredefinedTree.ItemRow} (whose joined sibling-name strings
     * {@link PredefinedWriter} produces); this formatter only renders them. A {@code null} row (internal
     * inconsistency) renders every value as a dash.
     */
    private static void appendChartOfCalculationTypesItemRows(StringBuilder sb, PredefinedTree.ItemRow row)
    {
        String base = row != null ? row.base : null;
        String displaced = row != null ? row.displaced : null;
        String leading = row != null ? row.leading : null;
        Boolean actionPeriodIsBase = row != null ? row.actionPeriodIsBase : null;
        sb.append(MarkdownUtils.tableRow("Base", PropertyText.valueOrDash(base))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Displaced", PropertyText.valueOrDash(displaced))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Leading", PropertyText.valueOrDash(leading))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Action period is base", PropertyText.nullableYesNo(actionPeriodIsBase))); //$NON-NLS-1$
    }
}
