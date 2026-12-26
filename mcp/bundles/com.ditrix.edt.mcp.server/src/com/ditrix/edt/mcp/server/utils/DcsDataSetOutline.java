/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsOutlineText.emptyIfNull;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineText.enumLiteral;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineText.nameOrUnnamed;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineText.nonEmpty;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineValues.presentationText;
import static com.ditrix.edt.mcp.server.utils.DcsStructureReader.COLUMN_DATA_PATH;
import static com.ditrix.edt.mcp.server.utils.DcsStructureReader.COLUMN_TITLE;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.dt.dcs.model.common.DataCompositionDataSetFieldRole;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetObject;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSource;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Renders data sources, nested data sets and their field roles. */
final class DcsDataSetOutline
{
    private DcsDataSetOutline() { }

    // ==================== Data sources ====================

    static void renderDataSources(StringBuilder sb, DataCompositionSchema schema)
    {
        EList<DataCompositionSchemaDataSource> sources = schema.getDataSources();
        if (sources.isEmpty())
        {
            return;
        }
        sb.append("## Data sources\n\n"); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableHeader("Name", "Type", "Connection string")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (DataCompositionSchemaDataSource source : sources)
        {
            sb.append(MarkdownUtils.tableRow(source.getName(), source.getDataSourceType(),
                source.getConnectionString()));
        }
        sb.append('\n');
    }

    // ==================== Data sets ====================

    static void renderDataSets(StringBuilder sb, DataCompositionSchema schema, String language, String fqn)
    {
        EList<DataSet> dataSets = schema.getDataSets();
        if (dataSets.isEmpty())
        {
            return;
        }
        sb.append("## Data sets\n\n"); //$NON-NLS-1$
        String address = DcsReadFeatures.child(fqn, DcsWriter.KEY_DATA_SETS);
        for (var node : DcsReadSelectors.nodeRefs(address, schema, DcsWriter.KEY_DATA_SETS, dataSets))
        {
            renderDataSet(sb, (DataSet)node.value, language, node.address);
        }
    }

    private static void renderDataSet(StringBuilder sb, DataSet dataSet, String language, String address)
    {
        sb.append("### ").append(nameOrUnnamed(dataSet.getName())) //$NON-NLS-1$
            .append(" (").append(dataSetKind(dataSet)).append(")\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (dataSet instanceof DataCompositionSchemaDataSetQuery)
        {
            renderQueryDataSet(sb, (DataCompositionSchemaDataSetQuery)dataSet);
        }
        else if (dataSet instanceof DataCompositionSchemaDataSetObject)
        {
            renderObjectDataSet(sb, (DataCompositionSchemaDataSetObject)dataSet);
        }
        else if (dataSet instanceof DataCompositionSchemaDataSetUnion)
        {
            renderUnionDataSet(sb, (DataCompositionSchemaDataSetUnion)dataSet, address);
        }
        renderDataSetFields(sb, dataSet.getFields(), language);
    }

    private static void renderQueryDataSet(StringBuilder sb, DataCompositionSchemaDataSetQuery query)
    {
        if (nonEmpty(query.getDataSource()))
        {
            sb.append("**Data source:** ").append(query.getDataSource()).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append("**Auto-fill fields:** ").append(query.isAutoFillAvailableFields()) //$NON-NLS-1$
            .append("\n\n"); //$NON-NLS-1$
        String queryText = query.getQuery();
        if (nonEmpty(queryText))
        {
            // The FULL query text goes in a fenced block (issue #267), never a table cell: it is
            // long, multi-line, bilingual free-form 1C query-language text that a table would mangle.
            sb.append("```sql\n").append(queryText).append("\n```\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static void renderObjectDataSet(StringBuilder sb, DataCompositionSchemaDataSetObject objectSet)
    {
        sb.append("**Object:** ").append(emptyIfNull(objectSet.getObjectName())).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (nonEmpty(objectSet.getDataSource()))
        {
            sb.append("**Data source:** ").append(objectSet.getDataSource()).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    static void renderUnionDataSet(StringBuilder sb, DataCompositionSchemaDataSetUnion union, String address)
    {
        List<String> names = new ArrayList<>();
        for (DataSet nested : union.getItems())
        {
            names.add(nameOrUnnamed(nested.getName()));
        }
        if (!names.isEmpty())
        {
            sb.append("**Union of:** ").append(String.join(", ", names)).append("\n\n");
            String items = DcsReadFeatures.child(address, DcsReadFeatures.FEATURE_ITEMS);
            sb.append(MarkdownUtils.tableHeader("Part", "Data set address", "Query address"));
            for (var part : DcsReadSelectors.nodeRefs(items, union, DcsReadFeatures.FEATURE_ITEMS, union.getItems()))
            {
                DataSet dataSet = (DataSet)part.value;
                String query = dataSet instanceof DataCompositionSchemaDataSetQuery q && nonEmpty(q.getQuery())
                    ? DcsReadFeatures.child(part.address, DcsReadFeatures.FEATURE_QUERY) : "-";
                sb.append(MarkdownUtils.tableRow(nameOrUnnamed(dataSet.getName()), part.address, query));
            }
            sb.append('\n'); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    private static void renderDataSetFields(StringBuilder sb, EList<DataSetField> fields, String language)
    {
        if (fields.isEmpty())
        {
            return;
        }
        sb.append("**Fields:**\n\n"); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableHeader(COLUMN_DATA_PATH, "Field", COLUMN_TITLE, "Role")); //$NON-NLS-1$ //$NON-NLS-2$
        for (DataSetField field : fields)
        {
            if (field instanceof DataCompositionSchemaDataSetField)
            {
                DataCompositionSchemaDataSetField f = (DataCompositionSchemaDataSetField)field;
                sb.append(MarkdownUtils.tableRow(f.getDataPath(), f.getField(),
                    presentationText(f.getTitle(), language), roleSummary(f.getRole())));
            }
            else if (field instanceof DataCompositionSchemaDataSetFieldFolder)
            {
                DataCompositionSchemaDataSetFieldFolder folder = (DataCompositionSchemaDataSetFieldFolder)field;
                sb.append(MarkdownUtils.tableRow(folder.getDataPath(), "", //$NON-NLS-1$
                    presentationText(folder.getTitle(), language), "(folder)")); //$NON-NLS-1$
            }
            else
            {
                sb.append(MarkdownUtils.tableRow("", "", "", field.eClass().getName())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
        }
        sb.append('\n');
    }

    private static String dataSetKind(DataSet dataSet)
    {
        if (dataSet instanceof DataCompositionSchemaDataSetQuery)
        {
            return "query"; //$NON-NLS-1$
        }
        if (dataSet instanceof DataCompositionSchemaDataSetObject)
        {
            return "object"; //$NON-NLS-1$
        }
        if (dataSet instanceof DataCompositionSchemaDataSetUnion)
        {
            return "union"; //$NON-NLS-1$
        }
        return dataSet.eClass().getName();
    }

    /** Summarizes a field's role as a comma-joined list of its SET boolean flags plus an optional period type. */
    private static String roleSummary(DataCompositionDataSetFieldRole role)
    {
        if (role == null)
        {
            return ""; //$NON-NLS-1$
        }
        List<String> flags = new ArrayList<>();
        appendDimensionFlags(role, flags);
        if (role.isAccount())
        {
            flags.add("account"); //$NON-NLS-1$
        }
        if (role.isBalance())
        {
            flags.add("balance"); //$NON-NLS-1$
        }
        if (role.getPeriodType() != null)
        {
            flags.add("periodType=" + enumLiteral(role.getPeriodType())); //$NON-NLS-1$
        }
        return String.join(", ", flags); //$NON-NLS-1$
    }

    private static void appendDimensionFlags(DataCompositionDataSetFieldRole role, List<String> flags)
    {
        if (role.isDimension())
        {
            flags.add("dimension"); //$NON-NLS-1$
        }
        if (role.isMain())
        {
            flags.add("main"); //$NON-NLS-1$
        }
        if (role.isRequired())
        {
            flags.add("required"); //$NON-NLS-1$
        }
        if (role.isIgnoreNullValues())
        {
            flags.add("ignoreNullValues"); //$NON-NLS-1$
        }
        if (role.isDimensionAttribute())
        {
            flags.add("dimensionAttribute"); //$NON-NLS-1$
        }
    }
}
