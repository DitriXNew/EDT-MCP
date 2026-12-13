/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateAddresses.ambiguity;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateAddresses.bindings;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateAddresses.templateAddress;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateProjection.GROUP_HEADER_TEMPLATES;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateProjection.GROUP_TEMPLATES;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateProjection.binding;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateProjection.namedCount;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.asEObject;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.groupFields;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.orUnset;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.parameterExpression;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.string;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.Body;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;

/** Renders template parameters, grouping bindings and authoring bodies. */
final class DcsTemplateDetails
{
    private DcsTemplateDetails() { }

    /**
     * Appends the template or binding page sections after the node's property table.
     *
     * @param result the node page being rendered
     * @param node a template description or a grouping binding
     * @param nodeAddress the node's canonical address
     * @param schemaAddress the canonical address of the schema that contains it
     */
    static void appendNode(StringBuilder result, EObject node, String nodeAddress,
        String schemaAddress)
    {
        EObject owner = node.eContainer();
        DataCompositionSchema schema = owner instanceof DataCompositionSchema
            ? (DataCompositionSchema)owner : null;
        if (node instanceof DataCompositionSchemaTemplateDescription)
        {
            appendTemplate(result, (DataCompositionSchemaTemplateDescription)node, schema,
                nodeAddress, schemaAddress);
        }
        else if (node instanceof DataCompositionSchemaGroupTemplate)
        {
            appendBinding(result, (DataCompositionSchemaGroupTemplate)node, schema, nodeAddress,
                schemaAddress);
        }
    }

    private static void appendTemplate(StringBuilder result,
        DataCompositionSchemaTemplateDescription template, DataCompositionSchema schema,
        String nodeAddress, String schemaAddress)
    {
        Body body = Body.of(template);
        result.append("## Template\n\n") //$NON-NLS-1$
            .append("The area body (rows, cells, their items and appearance) is summarised here and ") //$NON-NLS-1$
            .append("printed under Body; the stored XML is read with format='xml' on the bare schema ") //$NON-NLS-1$
            .append("root `").append(schemaAddress).append("`.\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append(MarkdownUtils.tableHeader("Property", "Value")) //$NON-NLS-1$ //$NON-NLS-2$
            .append(MarkdownUtils.tableRow("Body", //$NON-NLS-1$
                body.node == null ? "(none)" : body.node.eClass().getName())) //$NON-NLS-1$
            .append(MarkdownUtils.tableRow("Rows", Integer.toString(body.rows))) //$NON-NLS-1$
            .append(MarkdownUtils.tableRow("Cells", Integer.toString(body.cells))) //$NON-NLS-1$
            .append(MarkdownUtils.tableRow("Parameters", Integer.toString(body.parameters.size()))) //$NON-NLS-1$
            .append('\n');

        appendParameters(result, body, nodeAddress);
        appendBody(result, template);
        appendBindings(result, template.getName(), schema, schemaAddress);
    }

    private static void appendParameters(StringBuilder result, Body body, String nodeAddress)
    {
        result.append("## Template parameters\n\n"); //$NON-NLS-1$
        if (body.parameters.isEmpty())
        {
            result.append("_(no parameters)_\n\n"); //$NON-NLS-1$
        }
        else
        {
            result.append(MarkdownUtils.tableHeader("Name", "Kind", "Expression")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            for (Object item : body.parameters)
            {
                EObject parameter = asEObject(item);
                if (parameter == null) continue;
                result.append(MarkdownUtils.tableRow(
                    DcsCollectionPages.boundedTableCell(orUnset(string(parameter, "name")), nodeAddress), //$NON-NLS-1$
                    parameter.eClass().getName(),
                    DcsCollectionPages.boundedTableCell(parameterExpression(parameter), nodeAddress)));
            }
            result.append('\n');
        }

    }

    private static void appendBindings(StringBuilder result, String name,
        DataCompositionSchema schema, String schemaAddress)
    {
        result.append("## Grouping bindings\n\n"); //$NON-NLS-1$
        List<String> bound = new ArrayList<>();
        if (schema != null && name != null && !name.isEmpty())
        {
            for (String collectionName : List.of(GROUP_TEMPLATES, GROUP_HEADER_TEMPLATES))
            {
                collectBindings(bound, schema, name, schemaAddress, collectionName);
            }
        }
        if (bound.isEmpty())
        {
            result.append("_(no grouping binds this template)_\n"); //$NON-NLS-1$
            return;
        }
        int namesakes = namedCount(schema, name);
        if (namesakes > 1)
        {
            // A binding names its template, so it cannot tell same-named templates apart.
            result.append(MarkdownUtils.escapeMarkdown(ambiguity(namesakes, name)))
                .append(", so these bindings do not tell them apart.\n\n"); //$NON-NLS-1$
        }
        result.append(MarkdownUtils.tableHeader("Address", "Binding")); //$NON-NLS-1$ //$NON-NLS-2$
        bound.forEach(result::append);
    }

    private static void collectBindings(List<String> bound, DataCompositionSchema schema, String name,
        String schemaAddress, String collectionName)
    {
        List<DataCompositionSchemaGroupTemplate> bindings = bindings(schema, collectionName);
        String collection = DcsReadFeatures.child(schemaAddress, collectionName);
        for (int i = 0; i < bindings.size(); i++)
        {
            DataCompositionSchemaGroupTemplate binding = bindings.get(i);
            if (name.equals(binding.getTemplate()))
            {
                String address = DcsReadFeatures.child(collection, Integer.toString(i));
                bound.add(MarkdownUtils.tableRow(address,
                    DcsCollectionPages.boundedTableCell(binding(binding), address)));
            }
        }
    }

    /**
     * The node's body as the writer accepts it: what {@code replace} restates and what
     * {@code rows}/{@code parameters} replace. A member with no body form is shown as
     * {@code {"unsupported": ...}}; the write that would discard it is refused.
     */
    private static void appendBody(StringBuilder result, EObject node)
    {
        DcsTemplateBody.Restatement restated = DcsTemplateBody.restate(node);
        String json = DcsTemplateBody.json(restated.body);
        String fence = fence(json);
        result.append("## Body\n\n") //$NON-NLS-1$
            .append("The body action='replace' accepts here, and the form rows/parameters take in ") //$NON-NLS-1$
            .append("an update. A value shown as {\"unsupported\": ...} has no body form.\n\n") //$NON-NLS-1$
            .append(fence).append("json\n").append(json).append('\n').append(fence).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A code fence longer than any backtick run inside {@code text}. */
    private static String fence(String text)
    {
        int longest = 0;
        int run = 0;
        for (int i = 0; i < text.length(); i++)
        {
            run = text.charAt(i) == '`' ? run + 1 : 0;
            longest = Math.max(longest, run);
        }
        return "`".repeat(Math.max(3, longest + 1)); //$NON-NLS-1$
    }

    private static void appendBinding(StringBuilder result,
        DataCompositionSchemaGroupTemplate binding, DataCompositionSchema schema,
        String nodeAddress, String schemaAddress)
    {
        String fields = groupFields(binding);
        result.append("## Grouping binding\n\n") //$NON-NLS-1$
            .append(MarkdownUtils.tableHeader("Property", "Value")) //$NON-NLS-1$ //$NON-NLS-2$
            .append(MarkdownUtils.tableRow("Group fields", //$NON-NLS-1$
                DcsCollectionPages.boundedTableCell(fields.isEmpty() ? "(none)" : fields, nodeAddress))) //$NON-NLS-1$
            .append(MarkdownUtils.tableRow("Template address", //$NON-NLS-1$
                DcsCollectionPages.boundedTableCell(templateAddress(binding.getTemplate(), schema,
                    schemaAddress), nodeAddress)))
            .append('\n');
        appendBody(result, binding);
    }
}
