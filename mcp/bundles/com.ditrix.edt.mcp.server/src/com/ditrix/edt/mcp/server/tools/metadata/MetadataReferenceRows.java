/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;

/** Writes bounded reference tables and inline references. */
final class MetadataReferenceRows
{
    private MetadataReferenceRows()
    {
    }

    /**
     * Format a collection of references.
     */
    static void formatReferenceCollection(StringBuilder sb, String name, Collection<?> collection, String language)
    {
        // Check if this is an EMap collection (contains Map.Entry items)
        Object firstItem = collection.iterator().next();
        if (firstItem instanceof java.util.Map.Entry)
        {
            formatEntryCollection(sb, name, collection);
            return;
        }

        MetadataTable.addSectionHeader(sb, MetadataScalarValues.formatFeatureName(name) + " (" + collection.size() + ")"); //$NON-NLS-1$ //$NON-NLS-2$

        boolean first = appendReferences(sb, collection, language);
        if (!first && !(collection.iterator().next() instanceof MdObject))
        {
            sb.append("\n\n"); //$NON-NLS-1$
        }
    }

    static boolean appendReferences(StringBuilder sb, Collection<?> collection, String language)
    {
        boolean first = true;
        // Bound the MdObject reference rows: a heavily-referenced object can list
        // an arbitrary number of referencing objects here. At most AbstractMetadataFormatter.MAX_DYNAMIC_ROWS
        // FQN rows are emitted, then a single notice row records how many were
        // omitted. Below the cap the output is byte-for-byte identical.
        int mdRendered = 0;
        int mdOmitted = 0;
        for (Object item : collection)
        {
            if (item instanceof MdObject)
            {
                if (first)
                {
                    MetadataTable.startTable(sb, "FQN", AbstractMetadataFormatter.SYNONYM); //$NON-NLS-1$
                    first = false;
                }
                if (mdRendered >= AbstractMetadataFormatter.MAX_DYNAMIC_ROWS)
                {
                    mdOmitted++;
                    continue;
                }
                appendMdObjectRow(sb, (MdObject) item, language);
                mdRendered++;
            }
            else if (item instanceof EObject)
            {
                appendInlineReference(sb, first, MetadataScalarValues.formatEObjectReference((EObject) item));
                first = false;
            }
            else if (item != null)
            {
                appendInlineReference(sb, first, item.toString());
                first = false;
            }
        }
        if (mdOmitted > 0)
        {
            MetadataTable.appendTruncatedRow(sb, mdOmitted, "references"); //$NON-NLS-1$
        }
        return first;
    }

    /**
     * Renders an {@code EMap}-style collection of {@link java.util.Map.Entry} items
     * (such as Synonym or ObjectPresentation) as a Language/Value table, exactly as
     * the inline EMap branch of {@link #formatReferenceCollection} did. Null keys and
     * values are rendered as {@link AbstractMetadataFormatter#DASH}.
     *
     * @param sb the buffer being built
     * @param name the raw feature name used for the section header
     * @param collection the entry collection (must be non-empty with Map.Entry items)
     */
    @SuppressWarnings("rawtypes")
    static void formatEntryCollection(StringBuilder sb, String name, Collection<?> collection)
    {
        // For EMap collections like Synonym, ObjectPresentation - format as key-value table
        MetadataTable.addSectionHeader(sb, MetadataScalarValues.formatFeatureName(name) + " (" + collection.size() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        MetadataTable.startTable(sb, "Language", AbstractMetadataFormatter.VALUE); //$NON-NLS-1$
        for (Object item : collection)
        {
            java.util.Map.Entry entry = (java.util.Map.Entry) item;
            String key = entry.getKey() != null ? entry.getKey().toString() : AbstractMetadataFormatter.DASH;
            String value = entry.getValue() != null ? entry.getValue().toString() : AbstractMetadataFormatter.DASH;
            MetadataTable.addTableRow(sb, key, value);
        }
    }

    /**
     * Appends a single FQN/Synonym table row for a referencing {@link MdObject}, using
     * its {@code Type.Name} fully-qualified name (e.g. {@code Catalog.Products}) and
     * localized synonym. Matches the MdObject branch of
     * {@link #formatReferenceCollection}.
     *
     * @param sb the table being built
     * @param mdObj the referencing metadata object
     * @param language language for synonym rendering
     */
    static void appendMdObjectRow(StringBuilder sb, MdObject mdObj, String language)
    {
        MetadataTable.addTableRow(sb, mdObjectFqn(mdObj), MetadataScalarValues.getSynonym(mdObj.getSynonym(), language));
    }

    /**
     * The address a referenced {@link MdObject} is shown by: {@code Type.Name} (e.g.
     * {@code Catalog.Products}); a nested subsystem is shown by its whole chain
     * ({@code Subsystem.A.Subsystem.B}), since {@code Subsystem.B} alone names a top-level one
     * (issue #1053).
     *
     * @param mdObj the referenced metadata object
     * @return the address to show
     */
    static String mdObjectFqn(MdObject mdObj)
    {
        return mdObj instanceof Subsystem ? EObjectReferenceText.formatReference(mdObj)
            : mdObj.eClass().getName() + "." + mdObj.getName(); //$NON-NLS-1$
    }

    /**
     * Appends one item to the inline, comma-separated reference list used for
     * non-{@link MdObject} entries in {@link #formatReferenceCollection}: the first
     * rendered item is prefixed with {@code "- "} and subsequent items with
     * {@code ", "}.
     *
     * @param sb the buffer being built
     * @param first {@code true} if no inline item has been emitted yet
     * @param text the already-formatted item text to append
     */
    static void appendInlineReference(StringBuilder sb, boolean first, String text)
    {
        if (first)
        {
            sb.append("- "); //$NON-NLS-1$
        }
        else
        {
            sb.append(", "); //$NON-NLS-1$
        }
        sb.append(text);
    }
}
