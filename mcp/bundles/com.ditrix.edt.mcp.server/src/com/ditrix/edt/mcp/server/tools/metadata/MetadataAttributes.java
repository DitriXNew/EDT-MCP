/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;

import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.BasicFeature;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;

/** Renders attribute types, flags and origin in compact or detailed tables. */
final class MetadataAttributes
{
    private static final String INDEXING = "indexing"; //$NON-NLS-1$
    private static final String FULL_TEXT_SEARCH = "fullTextSearch"; //$NON-NLS-1$

    private final UniversalMetadataFormatter formatter;

    MetadataAttributes(UniversalMetadataFormatter formatter)
    {
        this.formatter = formatter;
    }

    /**
     * Format a collection of attributes (BasicFeature objects like CatalogAttribute, DocumentAttribute, etc.)
     * If full=true: shows extended properties (10 columns)
     * If full=false: shows compact format (Name, Synonym, Type)
     */
    void formatAttributesCollection(StringBuilder sb, String name, Collection<?> items, boolean full, String language)
    {
        // Only add section header if name is not empty
        if (name != null && !name.isEmpty())
        {
            MetadataTable.addSectionHeader(sb, name);
        }

        // An Origin column is added only when at least one attribute is ADOPTED (an extension's
        // adopted object whose attribute(s) override the base) - marking which attribute is
        // overridden (core (adopted)) vs the extension's own (extension). A base configuration
        // never holds adopted attributes, so its output keeps the original columns.
        boolean showOrigin = MetadataFormsAndCommands.anyAdopted(items);
        if (full)
        {
            formatAttributesExtended(sb, items, showOrigin, language);
        }
        else
        {
            formatAttributesCompact(sb, items, showOrigin, language);
        }
    }

    /**
     * Renders the extended (full=true) attribute table: a 10-column layout (plus an Origin column
     * when {@code showOrigin}). Header and per-row rendering match the original inline code exactly.
     */
    private void formatAttributesExtended(StringBuilder sb, Collection<?> items, boolean showOrigin, String language)
    {
        // Extended format with 10 columns (+ Origin when adopted attributes are present)
        java.util.List<String> headers = new java.util.ArrayList<>(java.util.Arrays.asList(
            "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Type", "Indexing", "Fill Checking", "Full Text Search", "Password Mode", "Multi Line", "Quick Choice", "Create On Input")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
        if (showOrigin)
        {
            headers.add(UniversalMetadataFormatter.ORIGIN_TOKEN);
        }
        MetadataTable.startTable(sb, headers.toArray(new String[0]));

        for (Object item : items)
        {
            if (item instanceof BasicFeature)
            {
                BasicFeature attr = (BasicFeature) item;

                String indexing = enumFeature(attr, INDEXING);

                String passwordMode = MetadataScalarValues.formatBoolean(attr.isPasswordMode()); //$NON-NLS-1$
                String multiLine = MetadataScalarValues.formatBoolean(attr.isMultiLine()); //$NON-NLS-1$

                String fullTextSearch = enumFeature(attr, FULL_TEXT_SEARCH);

                java.util.List<String> cells = new java.util.ArrayList<>(java.util.Arrays.asList(
                    attr.getName(),
                    MetadataScalarValues.getSynonym(attr.getSynonym(), language),
                    formatter.typeFeatureCell(attr, MdClassPackage.Literals.BASIC_FEATURE__TYPE),
                    indexing,
                    MetadataScalarValues.formatEnum(attr.getFillChecking()),
                    fullTextSearch,
                    passwordMode,
                    multiLine,
                    MetadataScalarValues.formatEnum(attr.getQuickChoice()),
                    MetadataScalarValues.formatEnum(attr.getCreateOnInput())));
                if (showOrigin)
                {
                    cells.add(MetadataFormsAndCommands.originCell(attr));
                }
                MetadataTable.addTableRow(sb, cells.toArray(new String[0]));
            }
        }
    }

/**
     * The value of an enum feature the member may declare, or a dash when it has none. Not only an object's
     * attribute ({@code DbObjectAttribute}) declares {@code indexing} and {@code fullTextSearch}: a tabular
     * section's attribute, a register's dimension and attribute and an addressing attribute declare their own.
     */
    private static String enumFeature(BasicFeature attr, String featureName)
    {
        EStructuralFeature feature = attr.eClass().getEStructuralFeature(featureName);
        return feature == null ? AbstractMetadataFormatter.DASH : MetadataScalarValues.formatEnum(attr.eGet(feature));
    }

    /**
     * Renders the compact (full=false) attribute table: Name, Synonym, Type (plus an Origin column
     * when {@code showOrigin}). Output matches the original inline code exactly.
     */
    private void formatAttributesCompact(StringBuilder sb, Collection<?> items, boolean showOrigin, String language)
    {
        // Compact format - Name, Synonym, Type (+ Origin when adopted attributes are present)
        if (showOrigin)
        {
            MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Type", UniversalMetadataFormatter.ORIGIN_TOKEN); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Type"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        for (Object item : items)
        {
            if (item instanceof BasicFeature)
            {
                BasicFeature attr = (BasicFeature) item;
                if (showOrigin)
                {
                    MetadataTable.addTableRow(sb,
                        attr.getName(),
                        MetadataScalarValues.getSynonym(attr.getSynonym(), language),
                        formatter.typeFeatureCell(attr, MdClassPackage.Literals.BASIC_FEATURE__TYPE),
                        MetadataFormsAndCommands.originCell(attr));
                }
                else
                {
                    MetadataTable.addTableRow(sb,
                        attr.getName(),
                        MetadataScalarValues.getSynonym(attr.getSynonym(), language),
                        formatter.typeFeatureCell(attr, MdClassPackage.Literals.BASIC_FEATURE__TYPE));
                }
            }
        }
    }
}
