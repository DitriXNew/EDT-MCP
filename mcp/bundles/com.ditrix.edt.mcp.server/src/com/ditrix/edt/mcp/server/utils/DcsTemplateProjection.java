/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateAddresses.bindings;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.UNSET;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.count;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.groupFields;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.nameOf;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.orUnset;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.Body;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;

/**
 * Projection of a schema's area templates ({@code templates}) and the grouping bindings that point
 * at them ({@code groupTemplates}, {@code groupHeaderTemplates}) for {@link DcsReadProjection} (#662).
 *
 * <p>They are read under {@code type='schema'}, as data-set links are, and written the same way
 * through {@link DcsTemplateWriter}. A template is addressed by its {@code name} when that name is
 * unique and not numeric, otherwise by its index (see {@link #templateSelector}); a binding by its
 * zero-based index. A template page summarises the area body and prints it as the JSON body the
 * writer accepts ({@link DcsTemplateBody#restate}), because its rows, cells and appearance have no
 * addressable read type of their own.
 */
public final class DcsTemplateProjection
{
    static final String TEMPLATES = "templates"; //$NON-NLS-1$
    static final String GROUP_TEMPLATES = "groupTemplates"; //$NON-NLS-1$
    static final String GROUP_HEADER_TEMPLATES = "groupHeaderTemplates"; //$NON-NLS-1$

    private DcsTemplateProjection()
    {
        // utility class
    }

    /** @return whether {@code collection} is one of the schema's template collections */
    static boolean isCollection(String collection)
    {
        return TEMPLATES.equals(collection) || GROUP_TEMPLATES.equals(collection)
            || GROUP_HEADER_TEMPLATES.equals(collection);
    }

    /** @return whether {@code value} is a template description or a grouping binding */
    static boolean isNode(Object value)
    {
        return value instanceof DataCompositionSchemaTemplateDescription
            || value instanceof DataCompositionSchemaGroupTemplate;
    }

    /** @return whether the address's root is a DataCompositionSchema (only a schema has templates) */
    static boolean isSchemaRoot(DcsAddress address)
    {
        DcsTargetResolver.RootClassification root = DcsTargetResolver.classifyRoot(address);
        return root.isSuccess() && (root.kind == DcsTargetResolver.TargetKind.REPORT_MAIN_DCS
            || root.kind == DcsTargetResolver.TargetKind.COMMON_TEMPLATE
            || root.kind == DcsTargetResolver.TargetKind.OWNED_TEMPLATE);
    }

    /**
     * A template's selector, the same name-else-index shape the other named DCS collections use,
     * but made unique: a template is addressed by its name only when that name is non-empty, no
     * sibling shares it, and it does not read as an index. Every other template is addressed by its
     * index. Name selectors are then distinct and never numeric, index selectors are distinct and
     * always numeric, so every printed address resolves to the one template it names.
     */
    static String templateSelector(DataCompositionSchema schema, EObject template, int index)
    {
        String name = template instanceof DataCompositionSchemaTemplateDescription
            ? ((DataCompositionSchemaTemplateDescription)template).getName() : null;
        return name == null || name.isEmpty() || DcsAddress.isZeroBasedIndex(name)
            || namedCount(schema, name) != 1 ? Integer.toString(index) : name;
    }

    static int namedCount(DataCompositionSchema schema, String name)
    {
        if (schema == null) return 1;
        int count = 0;
        for (DataCompositionSchemaTemplateDescription template : schema.getTemplates())
        {
            if (name.equals(template.getName())) count++;
        }
        return count;
    }

    /** Summary-table rows {@code Name | Summary | Address} for the schema's templates. */
    static List<String> templateRows(DataCompositionSchema schema, String schemaAddress)
    {
        List<String> rows = new ArrayList<>();
        String collection = DcsReadFeatures.child(schemaAddress, TEMPLATES);
        for (int i = 0; i < schema.getTemplates().size(); i++)
        {
            DataCompositionSchemaTemplateDescription template = schema.getTemplates().get(i);
            String address = DcsReadFeatures.child(collection, templateSelector(schema, template, i));
            rows.add(MarkdownUtils.tableRow(
                DcsCollectionPages.boundedTableCell(nameOf(template), address), summary(template),
                address));
        }
        return rows;
    }

    /** Summary-table rows {@code Address | Binding} for one binding collection. */
    static List<String> bindingRows(DataCompositionSchema schema, String schemaAddress,
        String collectionName)
    {
        List<DataCompositionSchemaGroupTemplate> bindings = bindings(schema, collectionName);
        List<String> rows = new ArrayList<>();
        String collection = DcsReadFeatures.child(schemaAddress, collectionName);
        for (int i = 0; i < bindings.size(); i++)
        {
            String address = DcsReadFeatures.child(collection, Integer.toString(i));
            rows.add(MarkdownUtils.tableRow(address,
                DcsCollectionPages.boundedTableCell(binding(bindings.get(i)), address)));
        }
        return rows;
    }

    /** One-line body summary, for example {@code 1 row, 2 cells, 1 parameter}. */
    static String summary(EObject template)
    {
        Body body = Body.of(template);
        return count(body.rows, "row") + ", " + count(body.cells, "cell") + ", " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + count(body.parameters.size(), "parameter"); //$NON-NLS-1$
    }

    /** One-line binding, for example {@code Totals · Header → TotalRow}. */
    static String binding(DataCompositionSchemaGroupTemplate binding)
    {
        String grouping = binding.getGroupName();
        if (grouping == null || grouping.isEmpty())
        {
            String fields = groupFields(binding);
            grouping = fields.isEmpty() ? UNSET : "fields " + fields; //$NON-NLS-1$
        }
        return grouping + " · " + (binding.getTemplateType() == null ? UNSET //$NON-NLS-1$
            : binding.getTemplateType().getLiteral()) + " → " + orUnset(binding.getTemplate()); //$NON-NLS-1$
    }
}
