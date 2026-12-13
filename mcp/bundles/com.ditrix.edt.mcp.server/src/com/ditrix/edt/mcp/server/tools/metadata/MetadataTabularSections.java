/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.BasicTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.DbObjectTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.HierarchicalDbObjectTabularSection;
import com.ditrix.edt.mcp.server.host.Log;

/** Formats tabular section settings and their attributes. */
final class MetadataTabularSections
{
    private final UniversalMetadataFormatter formatter;

    MetadataTabularSections(UniversalMetadataFormatter formatter)
    {
        this.formatter = formatter;
    }

    /**
     * Format tabular sections with extended details.
     * For each tabular section:
     * 1. Section header with TS name
     * 2. Properties of the TS itself (Name, Synonym, Use, Fill Checking, etc.)
     * 3. Table of TS attributes
     */
    void formatTabularSectionsExtended(StringBuilder sb, String name, Collection<?> items, boolean full, String language)
    {
        MetadataTable.addSectionHeader(sb, name);

        for (Object item : items)
        {
            if (item instanceof BasicTabularSection)
            {
                formatTabularSection(sb, (BasicTabularSection) item, full, language);
            }
        }
    }

    /**
     * Renders a single tabular section: its sub-header, the properties table (Name, Synonym, Comment,
     * Tool Tip, Fill Checking, and the reflective Use / Line Number Length rows) and its attributes.
     */
    private void formatTabularSection(StringBuilder sb, BasicTabularSection ts, boolean full, String language)
    {
        // Sub-header for this tabular section
        sb.append("\n#### ").append(ts.getName()).append("\n\n");

        // Properties table for the TS itself
        MetadataTable.startTable(sb, "Property", UniversalMetadataFormatter.VALUE_TOKEN);
        MetadataTable.addPropertyRow(sb, "Name", ts.getName());
        MetadataTable.addPropertyRow(sb, UniversalMetadataFormatter.SYNONYM_TOKEN, MetadataScalarValues.getSynonym(ts.getSynonym(), language));

        String comment = ts.getComment();
        if (comment != null && !comment.isEmpty())
        {
            MetadataTable.addPropertyRow(sb, "Comment", comment);
        }

        // Tool Tip
        String toolTip = MetadataScalarValues.getSynonym(ts.getToolTip(), language);
        if (toolTip != null && !toolTip.isEmpty())
        {
            MetadataTable.addPropertyRow(sb, "Tool Tip", toolTip);
        }

        // Fill Checking
        MetadataTable.addPropertyRow(sb, "Fill Checking", MetadataScalarValues.formatEnum(ts.getFillChecking()));

        formatTabularSectionUse(sb, ts);
        formatTabularSectionLineNumberLength(sb, ts);
        formatTabularSectionAttributes(sb, ts, full, language);
    }

    /** Renders the hierarchical tabular section use policy. */
    private void formatTabularSectionUse(StringBuilder sb, BasicTabularSection ts)
    {
        if (ts instanceof HierarchicalDbObjectTabularSection section && section.getUse() != null)
        {
            MetadataTable.addPropertyRow(sb, "Use", MetadataScalarValues.formatEnum(section.getUse()));
        }
    }

    /** Renders the database tabular section line number length. */
    private void formatTabularSectionLineNumberLength(StringBuilder sb, BasicTabularSection ts)
    {
        if (ts instanceof DbObjectTabularSection section)
        {
            MetadataTable.addPropertyRow(sb, "Line Number Length", Integer.toString(section.getLineNumberLength()));
        }
    }

    /**
     * Renders the attributes of a tabular section, obtained via EMF reflection on the
     * {@code attributes} feature. No-op when the feature is absent or its collection is empty.
     */
    private void formatTabularSectionAttributes(StringBuilder sb, BasicTabularSection ts, boolean full, String language)
    {
        // Get attributes collection via EMF reflection
        try
        {
            EObject eObj = (EObject) ts;
            EStructuralFeature attrFeature = eObj.eClass().getEStructuralFeature("attributes");
            if (attrFeature != null)
            {
                Object attrValue = eObj.eGet(attrFeature);
                if (attrValue instanceof Collection && !((Collection<?>) attrValue).isEmpty())
                {
                    Collection<?> attributes = (Collection<?>) attrValue;

                    // Format attributes of this tabular section
                    sb.append("\n**Attributes:**\n\n");
                    new MetadataAttributes(formatter).formatAttributesCollection(sb, "", attributes, full, language);
                }
            }
        }
        catch (Exception e)
        {
            // Error getting attributes - skip
            Log.error("Error formatting tabular section attributes", e); //$NON-NLS-1$
        }
    }
}
