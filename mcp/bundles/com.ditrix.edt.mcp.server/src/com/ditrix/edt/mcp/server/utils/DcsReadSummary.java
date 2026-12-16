/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_ITEMS;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_QUERY_TEXT;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_VARIANTS;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.MODEL_FEATURE_VARIANTS;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.asEObject;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.asSettings;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.child;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.featureValue;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.size;
import static com.ditrix.edt.mcp.server.utils.DcsReadPointers.NodeRef;
import static com.ditrix.edt.mcp.server.utils.DcsSummaryPages.SummarySection;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetLink;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;

/** Builds aggregate sections for schema and dynamic-list root summaries. */
final class DcsReadSummary
{
    private static final String ADDRESS = "Address"; //$NON-NLS-1$
    private static final String DATA_SOURCES = "dataSources"; //$NON-NLS-1$
    private static final String DATA_SETS = "dataSets"; //$NON-NLS-1$
    private static final String DATA_SET_LINKS = "dataSetLinks"; //$NON-NLS-1$
    private static final String CALCULATED_FIELDS = "Calculated fields"; //$NON-NLS-1$
    private static final String CALCULATED_FIELDS_2 = "calculatedFields"; //$NON-NLS-1$
    private static final String TOTAL_FIELDS = "totalFields"; //$NON-NLS-1$
    private static final String PARAMETERS = "Parameters"; //$NON-NLS-1$
    private static final String PARAMETERS_2 = "parameters"; //$NON-NLS-1$
    private static final String MAIN_TABLE = "mainTable"; //$NON-NLS-1$
    private static final String FIELDS = "fields"; //$NON-NLS-1$
    private static final String LIST_SETTINGS = "listSettings"; //$NON-NLS-1$

    private DcsReadSummary() {}

    static String renderSchemaSummary(String rootFqn, DataCompositionSchema schema,
        String language, int limit, int offset, int maxPageChars)
    {
        StringBuilder result = summaryHeader("Data Composition Schema", rootFqn); //$NON-NLS-1$
        result.append("## Counts\n\n"); //$NON-NLS-1$
        result.append(MarkdownUtils.tableHeader("Section", "Count", ADDRESS)); //$NON-NLS-1$ //$NON-NLS-2$
        appendCount(result, "Data sources", size(schema, DATA_SOURCES), child(rootFqn, DATA_SOURCES)); //$NON-NLS-1$
        appendCount(result, "Data sets", size(schema, DATA_SETS), child(rootFqn, DATA_SETS)); //$NON-NLS-1$
        appendCount(result, "Data set links", size(schema, DATA_SET_LINKS), //$NON-NLS-1$
            child(rootFqn, DATA_SET_LINKS));
        appendCount(result, CALCULATED_FIELDS, size(schema, CALCULATED_FIELDS_2),
            child(rootFqn, CALCULATED_FIELDS_2));
        appendCount(result, "Total fields", size(schema, TOTAL_FIELDS), child(rootFqn, TOTAL_FIELDS)); //$NON-NLS-1$
        appendCount(result, PARAMETERS, size(schema, PARAMETERS_2), child(rootFqn, PARAMETERS_2));
        appendCount(result, "Templates", size(schema, DcsTemplateProjection.TEMPLATES), //$NON-NLS-1$
            child(rootFqn, DcsTemplateProjection.TEMPLATES));
        appendCount(result, "Group templates", size(schema, DcsTemplateProjection.GROUP_TEMPLATES), //$NON-NLS-1$
            child(rootFqn, DcsTemplateProjection.GROUP_TEMPLATES));
        appendCount(result, "Group header templates", //$NON-NLS-1$
            size(schema, DcsTemplateProjection.GROUP_HEADER_TEMPLATES),
            child(rootFqn, DcsTemplateProjection.GROUP_HEADER_TEMPLATES));
        DataCompositionSettings settings = schema == null ? null : schema.getDefaultSettings();
        appendCount(result, "Default settings", settings == null ? 0 : 1, child(rootFqn, "defaultSettings")); //$NON-NLS-1$ //$NON-NLS-2$
        appendSettingsCounts(result, settings, child(rootFqn, "defaultSettings")); //$NON-NLS-1$
        appendCount(result, "Variants", size(schema, MODEL_FEATURE_VARIANTS), child(rootFqn, FEATURE_VARIANTS)); //$NON-NLS-1$
        result.append('\n');

        List<SummarySection> sections = new ArrayList<>();
        if (schema != null)
        {
            addNameSection(sections, "Data sources", DcsSettingsCollections.directItems(rootFqn, schema, DATA_SOURCES), language); //$NON-NLS-1$
            addNameSection(sections, "Data sets", DcsSettingsCollections.directItems(rootFqn, schema, DATA_SETS), language); //$NON-NLS-1$
            addDataSetLinksSection(sections, rootFqn, schema);
            addNameSection(sections, CALCULATED_FIELDS,
                DcsSettingsCollections.directItems(rootFqn, schema, CALCULATED_FIELDS_2), language);
            addNameSection(sections, "Total fields", DcsSettingsCollections.directItems(rootFqn, schema, TOTAL_FIELDS), language); //$NON-NLS-1$
            addNameSection(sections, PARAMETERS, DcsSettingsCollections.directItems(rootFqn, schema, PARAMETERS_2), language);
            addRowsSection(sections, "Templates", MarkdownUtils.tableHeader("Name", "Summary", ADDRESS), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                DcsTemplateProjection.templateRows(schema, rootFqn));
            addRowsSection(sections, "Group templates", MarkdownUtils.tableHeader(ADDRESS, "Binding"), //$NON-NLS-1$ //$NON-NLS-2$
                DcsTemplateProjection.bindingRows(schema, rootFqn, DcsTemplateProjection.GROUP_TEMPLATES));
            addRowsSection(sections, "Group header templates", MarkdownUtils.tableHeader(ADDRESS, "Binding"), //$NON-NLS-1$ //$NON-NLS-2$
                DcsTemplateProjection.bindingRows(schema, rootFqn,
                    DcsTemplateProjection.GROUP_HEADER_TEMPLATES));
            addNameSection(sections, "Variants", DcsSettingsCollections.directItems(rootFqn, schema, MODEL_FEATURE_VARIANTS), language); //$NON-NLS-1$
        }
        return DcsSummaryPages.renderSummaryPage(result.toString(), sections,
            "_Query text and recursive settings are omitted from this summary. Drill down with an address._\n", //$NON-NLS-1$
            limit, offset, maxPageChars);
    }

    static String renderDynamicListSummary(String rootFqn, EObject root, String language,
        int limit, int offset, int maxPageChars)
    {
        StringBuilder result = summaryHeader("Dynamic List", rootFqn); //$NON-NLS-1$
        List<SummarySection> sections = new ArrayList<>();
        List<String> properties = new ArrayList<>();
        if (root != null)
        {
            for (EAttribute attribute : root.eClass().getEAllAttributes())
            {
                Object value = root.eGet(attribute);
                if (FEATURE_QUERY_TEXT.equals(attribute.getName()))
                {
                    String query = value == null ? "" : value.toString(); //$NON-NLS-1$
                    value = query.length() + " characters (omitted from summary; read at `" //$NON-NLS-1$
                        + child(rootFqn, FEATURE_QUERY_TEXT) + "`)"; //$NON-NLS-1$
                }
                String address = child(rootFqn, attribute.getName());
                properties.add(MarkdownUtils.tableRow(attribute.getName(),
                    DcsCollectionPages.boundedTableCell(DcsReadPresentation.displayValue(value, language), address)));
            }
            EStructuralFeature mainTable = root.eClass().getEStructuralFeature(MAIN_TABLE);
            if (mainTable != null)
            {
                properties.add(MarkdownUtils.tableRow(MAIN_TABLE,
                    DcsCollectionPages.boundedTableCell(DcsReadPresentation.displayValue(root.eGet(mainTable), language),
                        child(rootFqn, MAIN_TABLE))));
            }
        }
        if (!properties.isEmpty())
        {
            sections.add(new SummarySection("Properties", //$NON-NLS-1$
                MarkdownUtils.tableHeader("Property", "Value"), properties)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        result.append("## Counts\n\n"); //$NON-NLS-1$
        result.append(MarkdownUtils.tableHeader("Section", "Count", ADDRESS)); //$NON-NLS-1$ //$NON-NLS-2$
        appendCount(result, "Fields", size(root, FIELDS), child(rootFqn, FIELDS)); //$NON-NLS-1$
        appendCount(result, CALCULATED_FIELDS, size(root, CALCULATED_FIELDS_2),
            child(rootFqn, CALCULATED_FIELDS_2));
        appendCount(result, PARAMETERS, size(root, PARAMETERS_2), child(rootFqn, PARAMETERS_2));
        DataCompositionSettings settings = asSettings(featureValue(root, LIST_SETTINGS));
        appendCount(result, "List settings", settings == null ? 0 : 1, child(rootFqn, LIST_SETTINGS)); //$NON-NLS-1$
        appendSettingsCounts(result, settings, child(rootFqn, LIST_SETTINGS));
        result.append('\n');
        addNameSection(sections, "Fields", DcsSettingsCollections.directItems(rootFqn, root, FIELDS), language); //$NON-NLS-1$
        addNameSection(sections, CALCULATED_FIELDS,
            DcsSettingsCollections.directItems(rootFqn, root, CALCULATED_FIELDS_2), language);
        addNameSection(sections, PARAMETERS, DcsSettingsCollections.directItems(rootFqn, root, PARAMETERS_2), language);
        return DcsSummaryPages.renderSummaryPage(result.toString(), sections,
            "_Query text and recursive list settings are omitted from this summary. Drill down with an address._\n", //$NON-NLS-1$
            limit, offset, maxPageChars);
    }

    private static StringBuilder summaryHeader(String label, String rootFqn)
    {
        return new StringBuilder("# ").append(label).append(": ").append(rootFqn).append("\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Address:** `").append(rootFqn).append("`\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static void appendSettingsCounts(StringBuilder result, DataCompositionSettings settings,
        String settingsAddress)
    {
        if (settings == null)
        {
            return;
        }
        appendCount(result, "Structure items", size(settings, FEATURE_ITEMS), //$NON-NLS-1$
            child(settingsAddress, FEATURE_ITEMS));
        appendHolderCount(result, settings, settingsAddress, "Selection", "selection"); //$NON-NLS-1$ //$NON-NLS-2$
        appendHolderCount(result, settings, settingsAddress, "Filter", "filter"); //$NON-NLS-1$ //$NON-NLS-2$
        appendHolderCount(result, settings, settingsAddress, "Data parameters", "dataParameters"); //$NON-NLS-1$ //$NON-NLS-2$
        appendHolderCount(result, settings, settingsAddress, "Order", "order"); //$NON-NLS-1$ //$NON-NLS-2$
        appendHolderCount(result, settings, settingsAddress, "Conditional appearance", //$NON-NLS-1$
            "conditionalAppearance"); //$NON-NLS-1$
        appendHolderCount(result, settings, settingsAddress, "Output parameters", "outputParameters"); //$NON-NLS-1$ //$NON-NLS-2$
        appendHolderCount(result, settings, settingsAddress, "User fields", "userFields"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static void appendHolderCount(StringBuilder result, EObject settings,
        String settingsAddress, String label, String featureName)
    {
        EObject holder = asEObject(featureValue(settings, featureName));
        int count = holder == null ? 0 : size(holder, FEATURE_ITEMS);
        String holderAddress = child(settingsAddress, featureName);
        appendCount(result, label, count, child(holderAddress, FEATURE_ITEMS));
    }

    private static void appendCount(StringBuilder result, String label, int count, String address)
    {
        result.append(MarkdownUtils.tableRow(label, Integer.toString(count), address));
    }

    private static void addNameSection(List<SummarySection> sections, String title,
        List<NodeRef> items, String language)
    {
        if (items.isEmpty())
        {
            return;
        }
        List<String> rows = new ArrayList<>();
        for (NodeRef item : items)
        {
            rows.add(MarkdownUtils.tableRow(
                DcsCollectionPages.boundedTableCell(DcsReadPresentation.itemName(item.value, language), item.address),
                DcsReadPresentation.itemKind(item.value), item.address));
        }
        sections.add(new SummarySection(title,
            MarkdownUtils.tableHeader("Name", "Kind", ADDRESS), rows)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static void addRowsSection(List<SummarySection> sections, String title, String header,
        List<String> rows)
    {
        if (!rows.isEmpty())
        {
            sections.add(new SummarySection(title, header, rows));
        }
    }

    private static void addDataSetLinksSection(List<SummarySection> sections, String rootFqn,
        DataCompositionSchema schema)
    {
        if (schema.getDataSetLinks().isEmpty())
        {
            return;
        }
        List<String> rows = new ArrayList<>();
        String collectionAddress = child(rootFqn, DATA_SET_LINKS);
        for (int i = 0; i < schema.getDataSetLinks().size(); i++)
        {
            DataCompositionSchemaDataSetLink link = schema.getDataSetLinks().get(i);
            String address = child(collectionAddress, Integer.toString(i));
            rows.add(MarkdownUtils.tableRow(address, DcsCollectionPages.boundedTableCell(
                endpoint(link.getSourceDataSet()) + " → " + endpoint(link.getDestinationDataSet()), //$NON-NLS-1$
                address)));
        }
        sections.add(new SummarySection("Data set links", //$NON-NLS-1$
            MarkdownUtils.tableHeader(ADDRESS, "Link"), rows)); //$NON-NLS-1$
    }

    private static String endpoint(String dataSetName)
    {
        return dataSetName == null || dataSetName.isEmpty() ? "(unset)" : dataSetName; //$NON-NLS-1$
    }
}
