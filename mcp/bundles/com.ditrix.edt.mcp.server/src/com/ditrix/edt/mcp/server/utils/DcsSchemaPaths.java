/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.List;

/** Validates addressed schema, data set and field path shapes. */
final class DcsSchemaPaths
{
    private DcsSchemaPaths() {}

    static boolean isExactNode(String type, List<String> segments)
    {
        if (isDataSetLinkPath(type, segments) || DcsTemplateWriter.isNodePath(type, segments)) return true;
        return isIdentityPath(type, segments);
    }

    static boolean isIdentityPath(String type, List<String> segments)
    {
        if (DcsSchemaIdentity.fieldType(type)) return isFieldPath(segments, true);
        if (TYPE_DATA_SET.equals(type)) return isDataSetPath(segments);
        return DcsSchemaIdentity.namedNodePath(collection(type), segments);
    }

    static boolean isDataSetLinkPath(String type, List<String> segments)
    {
        return TYPE_SCHEMA.equals(type) && segments.size() == 2
            && KEY_DATA_SET_LINKS.equals(segments.get(0));
    }

    static String collection(String type)
    {
        switch (type)
        {
            case TYPE_DATA_SOURCE:
                return "dataSources"; //$NON-NLS-1$
            case TYPE_DATA_SET:
                return "dataSets"; //$NON-NLS-1$
            case TYPE_PARAMETER:
                return "parameters"; //$NON-NLS-1$
            case TYPE_CALCULATED_FIELD:
                return "calculatedFields"; //$NON-NLS-1$
            case TYPE_TOTAL_FIELD:
                return "totalFields"; //$NON-NLS-1$
            default:
                return null;
        }
    }

    static boolean isFieldPath(List<String> path, boolean exact)
    {
        int fieldsIndex = path.indexOf(KEY_FIELDS);
        if (fieldsIndex < 2 || !isDataSetPath(path.subList(0, fieldsIndex)))
        {
            return false;
        }
        int remainder = path.size() - fieldsIndex - 1;
        if ((remainder % 2 == 1) != exact)
        {
            return false;
        }
        for (int i = fieldsIndex + 2; i < path.size(); i += 2)
        {
            if (!KEY_FIELDS.equals(path.get(i))) return false;
        }
        return true;
    }

    static boolean isDataSetPath(List<String> path)
    {
        if (path.size() < 2 || path.size() % 2 != 0
            || !"dataSets".equals(path.get(0))) //$NON-NLS-1$
        {
            return false;
        }
        for (int i = 2; i < path.size(); i += 2)
        {
            if (!KEY_ITEMS.equals(path.get(i))) return false;
        }
        return true;
    }
}
