/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadPages.ITEM_BOUNDARIES;
import static com.ditrix.edt.mcp.server.utils.DcsReadPages.PageStop;
import static com.ditrix.edt.mcp.server.utils.DcsReadPointers.NodeRef;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;

/** Renders item pages with bounded headings, names and template descriptions. */
final class DcsCollectionPages
{
    private DcsCollectionPages() {}

    // Aggregate rows are item-paged and cannot split one cell across item offsets. Keep a very long
    // presentation bounded and point at its exact node, whose character pager carries the full value.
    private static final int MAX_TABLE_CELL_CHARS = 4096;
    static String renderCollectionPage(String address, String type, List<NodeRef> all,
        String language, int limit, int offset, int maxPageChars)
    {
        int total = all.size();
        int from = Math.min(offset, total);
        int requestedEnd = Math.min(from + limit, total);
        return DcsReadPages.fitBoundedPage(from, requestedEnd, total, maxPageChars, ITEM_BOUNDARIES,
            (end, stoppedBy) -> renderCollectionCandidate(address, type, all, language,
                from, end, stoppedBy));
    }

    private static String renderCollectionCandidate(String address, String type,
        List<NodeRef> all, String language, int from, int to, PageStop stoppedBy)
    {
        int total = all.size();
        List<NodeRef> page = all.subList(from, to);
        StringBuilder result = new StringBuilder("# DCS collection: ").append(type).append("\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Address:** `").append(address).append("`\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Items:** ").append(total)
            .append(Pagination.truncationNotice(page.size(), total)).append("\n\n") //$NON-NLS-1$
            .append("**Page items:** ").append(page.size()).append("\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Offset:** ").append(from).append("\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Next offset:** ").append(to < total ? Integer.toString(to) : "none").append("\n\n") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .append("**Stopped by:** ").append(stoppedBy.label).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (page.isEmpty())
        {
            result.append("_(no items on this page)_\n"); //$NON-NLS-1$
            return result.toString();
        }
        result.append(MarkdownUtils.tableHeader("Name", "Kind", "Address", "Note")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (NodeRef item : page)
        {
            String note = collectionNote(item, language);
            result.append(MarkdownUtils.tableRow(
                boundedTableCell(DcsReadPresentation.itemName(item.value, language), item.address),
                DcsReadPresentation.itemKind(item.value), item.address, boundedTableCell(note, item.address)));
        }
        return result.toString();
    }

    private static String collectionNote(NodeRef item, String language)
    {
        String note = DcsReadFeatures.isNestedDataSet(item.value)
            ? "Read-only existing nested data set; nested-data-set authoring is unsupported." //$NON-NLS-1$
            : ""; //$NON-NLS-1$
        if (item.value instanceof DataCompositionSchemaTemplateDescription)
        {
            note = DcsTemplateProjection.summary((EObject)item.value);
        }
        else if (item.value instanceof DataCompositionSchemaGroupTemplate)
        {
            note = DcsTemplateProjection.binding((DataCompositionSchemaGroupTemplate)item.value);
        }
        if (item.value instanceof EObject
            && "SettingsVariant".equals(((EObject)item.value).eClass().getName())) //$NON-NLS-1$
        {
            String presentation = DcsReadPresentation.presentationFeature((EObject)item.value, "presentation", //$NON-NLS-1$
                language);
            if (!presentation.isEmpty())
            {
                note = "Presentation: " + presentation; //$NON-NLS-1$
            }
        }
        return note;
    }

    static String boundedTableCell(String value, String address)
    {
        if (value == null || value.length() <= MAX_TABLE_CELL_CHARS)
        {
            return value;
        }
        String suffix = "… (" + value.length() + " characters; read `" + address + "`)"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        int end = DcsXmlCodec.safeEndAtOrBefore(value, 0,
            Math.max(0, MAX_TABLE_CELL_CHARS - suffix.length()));
        return value.substring(0, end) + suffix;
    }
}
