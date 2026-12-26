/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import com.ditrix.edt.mcp.server.utils.XdtoStructureReader;
import java.util.Collection;

import com._1c.g5.v8.dt.metadata.mdclass.Method;
import com._1c.g5.v8.dt.metadata.mdclass.URLTemplate;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;

/** Formats URL templates and their HTTP methods. */
final class MetadataTemplateMethods
{
    private MetadataTemplateMethods()
    {
    }

    /**
     * Lists the URL templates of an HTTP service with their template strings, followed by one flat
     * table of every template's methods (HTTP method and handler procedure), so a caller can check that
     * each method is bound to an existing handler. A template without methods is listed explicitly.
     * In full mode the canonical member addresses are added.
     */
    static void formatUrlTemplatesCollection(StringBuilder sb, String name, Collection<?> items, boolean full,
        String language)
    {
        MetadataTable.addSectionHeader(sb, name);
        if (full)
        {
            MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Template", "FQN"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        else
        {
            MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Template"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        for (Object item : items)
        {
            if (item instanceof URLTemplate urlTemplate)
            {
                String synonym = MetadataScalarValues.getSynonym(urlTemplate.getSynonym(), language);
                String template = urlTemplate.getTemplate();
                if (full)
                {
                    MetadataTable.addTableRow(sb, urlTemplate.getName(), synonym, template,
                        MetadataNodeResolver.addressOf(urlTemplate));
                }
                else
                {
                    MetadataTable.addTableRow(sb, urlTemplate.getName(), synonym, template);
                }
            }
        }

        MetadataTable.addSectionHeader(sb, "Url Template Methods"); //$NON-NLS-1$
        if (full)
        {
            MetadataTable.startTable(sb, "Url Template", "Method", "HTTP Method", "Handler", "FQN"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        }
        else
        {
            MetadataTable.startTable(sb, "Url Template", "Method", "HTTP Method", "Handler"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        for (Object item : items)
        {
            if (item instanceof URLTemplate urlTemplate)
            {
                formatUrlTemplateMethods(sb, urlTemplate, full);
            }
        }
    }

    /** One row per method of the template; a single "no methods" row when it has none. */
    private static void formatUrlTemplateMethods(StringBuilder sb, URLTemplate urlTemplate, boolean full)
    {
        if (urlTemplate.getMethods().isEmpty())
        {
            if (full)
            {
                MetadataTable.addTableRow(sb, urlTemplate.getName(), "(no methods)", AbstractMetadataFormatter.DASH, AbstractMetadataFormatter.DASH, AbstractMetadataFormatter.DASH); //$NON-NLS-1$
            }
            else
            {
                MetadataTable.addTableRow(sb, urlTemplate.getName(), "(no methods)", AbstractMetadataFormatter.DASH, AbstractMetadataFormatter.DASH); //$NON-NLS-1$
            }
            return;
        }
        for (Method method : urlTemplate.getMethods())
        {
            String httpMethod = MetadataScalarValues.formatEnum(method.getHttpMethod());
            String handler = method.getHandler();
            if (handler == null || handler.isEmpty())
            {
                handler = AbstractMetadataFormatter.DASH;
            }
            if (full)
            {
                MetadataTable.addTableRow(sb, urlTemplate.getName(), method.getName(), httpMethod, handler,
                    MetadataNodeResolver.addressOf(method));
            }
            else
            {
                MetadataTable.addTableRow(sb, urlTemplate.getName(), method.getName(), httpMethod, handler);
            }
        }
    }

    static void formatOperations(StringBuilder sb, String name, Collection<?> items, String language)
    {
        MetadataTable.addSectionHeader(sb, name);
        MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.SYNONYM_TOKEN, "Procedure", "Return type");
        for (Object item : items)
        {
            if (item instanceof com._1c.g5.v8.dt.metadata.mdclass.Operation operation)
            {
                String procedure = operation.getProcedureName();
                String type = XdtoStructureReader.describeQName(operation.getXdtoReturningValueType());
                MetadataTable.addTableRow(sb, operation.getName(),
                    MetadataScalarValues.getSynonym(operation.getSynonym(), language),
                    procedure == null || procedure.isBlank() ? "(not set)" : procedure,
                    type.isBlank() ? AbstractMetadataFormatter.DASH : type);
            }
        }
    }
}
