/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsNodeTypes.TYPE_DYNAMIC_LIST;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_QUERY;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_QUERY_TEXT;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.asEObject;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.asSettings;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.child;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.featureValue;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.parentAddress;
import static com.ditrix.edt.mcp.server.utils.DcsReadPointers.NodeRef;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChart;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;

/** Renders node details, chart references, scalar values and query text. */
final class DcsNodeDetails
{
    private DcsNodeDetails() {}

    static String renderFullNode(NodeRef node, String language)
    {
        if (!(node.value instanceof EObject))
        {
            return "# DCS value\n\n" //$NON-NLS-1$
                + MarkdownUtils.escapeMarkdown(DcsReadPresentation.displayValue(node.value, language)) + '\n';
        }
        EObject object = (EObject)node.value;
        if (DcsReadFeatures.isNestedDataSet(object))
        {
            return "# Existing DCS nested data set\n\n" //$NON-NLS-1$
                + "This nested data set is visible read-only; nested-data-set authoring is unsupported.\n"; //$NON-NLS-1$
        }
        StringBuilder result = new StringBuilder("# DCS node: ").append(DcsReadPresentation.itemKind(object)) //$NON-NLS-1$
            .append("\n\n"); //$NON-NLS-1$

        if (object instanceof DataCompositionSettings)
        {
            result.append(DcsReadProjection.renderSettingsOutline(node.address, (DataCompositionSettings)object, language));
            return result.toString();
        }
        appendScalarTable(result, object, language, FEATURE_QUERY, FEATURE_QUERY_TEXT);
        DcsFieldTables.appendExplicitEmptyStrings(result, object);
        appendQuerySummary(result, object, node.address);
        appendNodeDetails(node, language, result, object);
        if (object instanceof DataCompositionChart)
        {
            appendChartReferences(result, (DataCompositionChart)object, node.address);
        }
        DcsSettingsOutline.appendWritableValue(result, object, node.address);
        return result.toString();
    }

    private static void appendVariant(NodeRef node, String language, StringBuilder result, EObject object)
    {
        EObject presentation = asEObject(featureValue(object, DcsWriter.KEY_PRESENTATION));
        if (presentation != null)
        {
            result.append("## Presentation\n\n"); //$NON-NLS-1$
            String resolved = DcsReadPresentation.presentationFeature(object, DcsWriter.KEY_PRESENTATION, language);
            if (!resolved.isEmpty())
            {
                result.append("**Resolved value:** ") //$NON-NLS-1$
                    .append(MarkdownUtils.escapeMarkdown(resolved)).append("\n\n"); //$NON-NLS-1$
            }
            DcsSettingsOutline.appendObjectOutline(result, presentation, child(node.address, DcsWriter.KEY_PRESENTATION), 0,
                language);
            result.append('\n');
        }
        DataCompositionSettings settings = asSettings(featureValue(object, "settings")); //$NON-NLS-1$
        if (settings != null)
        {
            result.append("## Settings\n\n") //$NON-NLS-1$
                .append(DcsReadProjection.renderSettingsOutline(child(node.address, "settings"), settings, language)); //$NON-NLS-1$
        }
    }

    private static void appendNodeDetails(NodeRef node, String language, StringBuilder result, EObject object)
    {
        if (object instanceof DataSet)
        {
            if (object instanceof com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion union)
            {
                DcsDataSetOutline.renderUnionDataSet(result, union, node.address);
            }
            DcsFieldTables.appendFieldsTable(result, (DataSet)object, node.address, language);
        }
        else if (object instanceof DataCompositionSchemaDataSetFieldFolder
            && object.eContainer() instanceof DataSet)
        {
            DcsSettingsOutline.appendContainedOutline(result, object, node.address, language);
            DcsFieldTables.appendFolderFieldsTable(result, (DataSet)object.eContainer(),
                (DataCompositionSchemaDataSetFieldFolder)object, node.address, language);
        }
        else if ("SettingsVariant".equals(object.eClass().getName())) //$NON-NLS-1$
        {
            appendVariant(node, language, result, object);
        }
        else if (DcsTemplateProjection.isNode(object))
        {
            // The body has no addressable read type, so it is summarised rather than outlined.
            DcsTemplateDetails.appendNode(result, object, node.address,
                parentAddress(parentAddress(node.address)));
        }
        else
        {
            DcsSettingsOutline.appendContainedOutline(result, object, node.address, language);
        }
    }

    /** The references a chart draws from, so a read confirms what a write validated. */
    private static void appendChartReferences(StringBuilder result, DataCompositionChart chart,
        String address)
    {
        List<DcsChartReferences.Reference> references = DcsChartReferences.references(chart, address);
        result.append("\n## Chart references\n\n") //$NON-NLS-1$
            .append("Points are the categories, series split them, and selection holds the ") //$NON-NLS-1$
            .append("measures, which must be resources. Drawn is 'no' when the item, a group or ") //$NON-NLS-1$
            .append("folder holding it, the chart, or a structure group above the chart is ") //$NON-NLS-1$
            .append("switched off; such a reference is not drawn and not checked.\n\n"); //$NON-NLS-1$
        boolean chartDrawn = DcsChartReferences.isDrawn(chart);
        boolean measured = false;
        if (references.isEmpty())
        {
            result.append("_(no references)_\n"); //$NON-NLS-1$
        }
        else
        {
            result.append(MarkdownUtils.tableHeader("Role", "Field", "Address", "Drawn")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            for (DcsChartReferences.Reference reference : references)
            {
                measured |= reference.use && DcsChartReferences.ROLE_MEASURE.equals(reference.role);
                result.append(MarkdownUtils.tableRow(reference.role,
                    reference.field == null ? "(auto)" : reference.field, reference.address, //$NON-NLS-1$
                    chartDrawn && reference.use ? "yes" : "no")); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        if (chartDrawn && !measured)
        {
            // The same condition the chart guard counts as a broken chart.
            result.append("\nThe chart has no enabled measure, so it draws nothing.\n"); //$NON-NLS-1$
        }
    }

    private static void appendScalarTable(StringBuilder result, EObject object, String language,
        String... excluded)
    {
        Set<String> skip = new LinkedHashSet<>(Arrays.asList(excluded));
        List<String[]> rows = new ArrayList<>();
        for (EAttribute attribute : object.eClass().getEAllAttributes())
        {
            if (!skip.contains(attribute.getName()) && !DcsFieldTables.isExplicitEmptyString(object, attribute))
            {
                rows.add(new String[] {attribute.getName(), DcsReadPresentation.displayValue(object.eGet(attribute), language)});
            }
        }
        for (EReference reference : object.eClass().getEAllReferences())
        {
            if (!reference.isContainment() && !skip.contains(reference.getName()))
            {
                rows.add(new String[] {reference.getName(), DcsReadPresentation.displayValue(object.eGet(reference), language)});
            }
        }
        if (rows.isEmpty())
        {
            return;
        }
        result.append("## Properties\n\n").append(MarkdownUtils.tableHeader("Property", "Value")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (String[] row : rows)
        {
            result.append(MarkdownUtils.tableRow(row));
        }
        result.append('\n');
    }

    private static void appendQuerySummary(StringBuilder result, EObject object, String address)
    {
        String featureName = object instanceof DataCompositionSchemaDataSetQuery
            ? FEATURE_QUERY : FEATURE_QUERY_TEXT;
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (feature == null)
        {
            return;
        }
        Object raw = object.eGet(feature);
        String query = raw == null ? "" : raw.toString(); //$NON-NLS-1$
        String type = FEATURE_QUERY.equals(featureName) ? "dataSet" : TYPE_DYNAMIC_LIST; //$NON-NLS-1$
        result.append("## Query text\n\n") //$NON-NLS-1$
            .append("**Characters:** ").append(query.length()).append("\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Address:** `").append(child(address, featureName)).append("`\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("_Query text is omitted from this node page; read the address above with ") //$NON-NLS-1$
            .append("type='").append(type).append("' and character limit/offset._\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static void appendFenced(StringBuilder result, String text)
    {
        StringBuilder fence = new StringBuilder("```"); //$NON-NLS-1$
        while (text.contains(fence))
        {
            fence.append('`');
        }
        result.append(fence).append("sql\n").append(text); //$NON-NLS-1$
        if (!text.endsWith("\n")) //$NON-NLS-1$
        {
            result.append('\n');
        }
        result.append(fence).append("\n\n"); //$NON-NLS-1$
    }
}
