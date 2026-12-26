/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;

import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;

/** Formats typed metadata rows and template details. */
final class MetadataObjectRows
{
    private final UniversalMetadataFormatter formatter;

    MetadataObjectRows(UniversalMetadataFormatter formatter)
    {
        this.formatter = formatter;
    }

    /**
     * List the owner's template metadata without opening or materializing the template document.
     * In full mode callers get the canonical member address, not a name they must reconstruct.
     */
    void formatTemplatesCollection(StringBuilder sb, String name, Collection<?> items, String language)
    {
        MetadataTable.addSectionHeader(sb, name);
        MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Type", "FQN"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (Object item : items)
        {
            if (item instanceof BasicTemplate template)
            {
                MetadataTable.addTableRow(sb, template.getName(), MetadataScalarValues.getSynonym(template.getSynonym(), language),
                    getTypeFromMdObject(template), MetadataNodeResolver.addressOf(template));
            }
        }
    }

    /**
     * Format a collection of MdObjects (attributes, tabular sections, dimensions, etc.)
     */
    void formatMdObjectCollection(StringBuilder sb, String name, Collection<?> items,
            boolean full, String language)
    {
        MetadataTable.addSectionHeader(sb, name);

        boolean first = true;
        for (Object item : items)
        {
            if (!(item instanceof MdObject mdObj))
            {
                continue;
            }
            if (first)
            {
                // Build table headers based on first item
                if (full)
                {
                    MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Type"); //$NON-NLS-1$ //$NON-NLS-2$
                }
                else
                {
                    MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN); //$NON-NLS-1$
                }
                first = false;
            }

            String typeName = getTypeFromMdObject(mdObj);
            if (full)
            {
                MetadataTable.addTableRow(sb, mdObj.getName(), MetadataScalarValues.getSynonym(mdObj.getSynonym(), language), typeName);
            }
            else
            {
                MetadataTable.addTableRow(sb, mdObj.getName(), MetadataScalarValues.getSynonym(mdObj.getSynonym(), language));
            }
        }
    }

    /**
     * Try to get type information from an MdObject (e.g., for attributes).
     */
    private String getTypeFromMdObject(MdObject mdObj)
    {
        // A template has no value type; its Type is the content type (issue #919: a DCS template read as '-').
        if (mdObj instanceof BasicTemplate)
        {
            TemplateType templateType = ((BasicTemplate) mdObj).getTemplateType();
            return templateType == null ? AbstractMetadataFormatter.DASH : templateType.getLiteral();
        }
        // Try to find a "type" feature
        EStructuralFeature typeFeature = mdObj.eClass().getEStructuralFeature("type"); //$NON-NLS-1$
        if (typeFeature != null)
        {
            Object typeValue = mdObj.eGet(typeFeature);
            if (typeValue instanceof com._1c.g5.v8.dt.mcore.TypeDescription)
            {
                return formatter.typeFeatureCell(mdObj, typeFeature);
            }
        }
        return AbstractMetadataFormatter.DASH;
    }

    static void formatJournalColumns(StringBuilder sb, String name, Collection<?> items, String language)
    {
        MetadataTable.addSectionHeader(sb, name);
        MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "References");
        for (Object item : items)
        {
            if (item instanceof com._1c.g5.v8.dt.metadata.mdclass.Column column)
            {
                MetadataTable.addTableRow(sb, column.getName(),
                    MetadataScalarValues.getSynonym(column.getSynonym(), language),
                    String.join(", ", column.getReferences().stream().map(EObjectReferenceText::formatReference).toList()));
            }
        }
    }
}
