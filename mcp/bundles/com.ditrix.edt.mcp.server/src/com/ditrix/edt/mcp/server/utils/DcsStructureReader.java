/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsDataSetOutline.renderDataSets;
import static com.ditrix.edt.mcp.server.utils.DcsDataSetOutline.renderDataSources;
import static com.ditrix.edt.mcp.server.utils.DcsDefaultOutline.renderDefaultSettings;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineText.enumLiteral;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineText.nonEmpty;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineValues.joinValues;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineValues.presentationText;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaParameter;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTotalField;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;

/**
 * Shared READER that renders a 1C Data Composition Schema (\u0421\u041a\u0414 / a {@code .dcs} resource) - the model
 * behind a Report's / CommonTemplate's / object-owned Template's {@link DataCompositionSchema} content -
 * to a full Markdown document: data sources, data sets (with the FULL query text in a fenced block and
 * their fields), calculated fields, total fields, parameters, and the DEFAULT settings variant's
 * structure (selection / filter / order), as far as the typed model allows. An empty section (an empty
 * list, or no default settings) is skipped entirely rather than rendered with a placeholder - issue #267.
 *
 * <p>Like {@link DcsWriter} (the DCS WRITER), this reader uses the typed DCS API directly for schema,
 * settings, core and common model objects, plus the typed {@code mcore} value hierarchy. Default
 * selection, filter and order settings are traversed through their generated settings interfaces.</p>
 *
 * <p>Pure aside from reading the supplied {@link DataCompositionSchema}, which the caller must still hold
 * inside its BM transaction when {@link #render} runs (the schema is a transient
 * {@code @ExternalProperty} whose containing resource is only valid inside that boundary).</p>
 */
public final class DcsStructureReader
{
    /** Shared Markdown table column header: the DCS {@code dataPath}. */
    static final String COLUMN_DATA_PATH = "Data path"; //$NON-NLS-1$

    /** Shared Markdown table column header: a localized presentation title. */
    static final String COLUMN_TITLE = "Title"; //$NON-NLS-1$

    private DcsStructureReader()
    {
        // utility class
    }

    /**
     * Renders the FULL schema structure to a Markdown document (data sources / data sets / calculated
     * fields / total fields / parameters / the default settings variant). Every section is skipped when
     * its underlying collection is empty, so a mostly-empty schema renders a short document rather than a
     * wall of empty headings.
     *
     * @param fqn the (normalized) template FQN, for the heading
     * @param schema the resolved schema content (must still be inside the caller's read/rollback
     *            transaction); {@code null} renders a minimal note
     * @param language the resolved title/presentation language CODE (may be {@code null})
     * @return the Markdown document
     */
    public static String render(String fqn, DataCompositionSchema schema, String language)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("# Data Composition Schema: ").append(fqn).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (schema == null)
        {
            sb.append("_(no schema content)_\n"); //$NON-NLS-1$
            return sb.toString();
        }
        renderDataSources(sb, schema);
        renderDataSets(sb, schema, language, fqn);
        renderCalculatedFields(sb, schema, language);
        renderTotalFields(sb, schema);
        renderParameters(sb, schema, language);
        renderDefaultSettings(sb, schema, language);
        return sb.toString();
    }

    // ==================== Calculated fields / Total fields ====================

    private static void renderCalculatedFields(StringBuilder sb, DataCompositionSchema schema, String language)
    {
        EList<DataCompositionSchemaCalculatedField> fields = schema.getCalculatedFields();
        if (fields.isEmpty())
        {
            return;
        }
        sb.append("## Calculated fields\n\n"); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableHeader(COLUMN_DATA_PATH, COLUMN_TITLE, "Expression")); //$NON-NLS-1$
        for (DataCompositionSchemaCalculatedField field : fields)
        {
            sb.append(MarkdownUtils.tableRow(field.getDataPath(), presentationText(field.getTitle(), language),
                field.getExpression()));
        }
        sb.append('\n');
    }

    private static void renderTotalFields(StringBuilder sb, DataCompositionSchema schema)
    {
        EList<DataCompositionSchemaTotalField> fields = schema.getTotalFields();
        if (fields.isEmpty())
        {
            return;
        }
        sb.append("## Total fields\n\n"); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableHeader(COLUMN_DATA_PATH, "Expression", "Groups")); //$NON-NLS-1$ //$NON-NLS-2$
        for (DataCompositionSchemaTotalField field : fields)
        {
            sb.append(MarkdownUtils.tableRow(field.getDataPath(), field.getExpression(),
                String.join(", ", field.getGroups()))); //$NON-NLS-1$
        }
        sb.append('\n');
    }

    // ==================== Parameters ====================

    private static void renderParameters(StringBuilder sb, DataCompositionSchema schema, String language)
    {
        EList<DataCompositionSchemaParameter> parameters = schema.getParameters();
        if (parameters.isEmpty())
        {
            return;
        }
        sb.append("## Parameters\n\n"); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableHeader("Name", COLUMN_TITLE, "Value type", "Value", "Use")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (DataCompositionSchemaParameter parameter : parameters)
        {
            sb.append(MarkdownUtils.tableRow(parameter.getName(), presentationText(parameter.getTitle(), language),
                describeType(parameter.getValueType()), joinValues(parameter.getValues()),
                enumLiteral(parameter.getUse())));
        }
        sb.append('\n');
    }

    /**
     * Describes an mcore {@link TypeDescription} as a comma-joined list of its contained type names (a
     * {@link Type}'s {@code getName()}, falling back to the type item's EClass simple name).
     *
     * @return the described type, or {@code ""} when {@code type} is {@code null} or declares no types
     */
    static String describeType(TypeDescription type)
    {
        if (type == null)
        {
            return ""; //$NON-NLS-1$
        }
        EList<TypeItem> types = type.getTypes();
        if (types.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        List<String> names = new ArrayList<>();
        for (TypeItem typeItem : types)
        {
            names.add(typeItemName(typeItem));
        }
        return String.join(", ", names); //$NON-NLS-1$
    }

    static String typeItemName(TypeItem typeItem)
    {
        if (typeItem instanceof Type)
        {
            String name = ((Type)typeItem).getName();
            if (nonEmpty(name))
            {
                return name;
            }
        }
        return typeItem.eClass().getName();
    }
}
