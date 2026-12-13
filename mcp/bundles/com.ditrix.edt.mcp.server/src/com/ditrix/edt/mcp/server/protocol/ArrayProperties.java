/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.LinkedHashMap;
import java.util.Map;

/** Fluent JSON Schema array properties for any ordered property sink. */
interface ArrayProperties<B> extends PropertySink<B>
{
    default B stringArrayProperty(String name, String description)
    {
        return array(name, description, "string", false);
    }

    default B stringArrayProperty(String name, String description, boolean required)
    {
        return array(name, description, "string", required);
    }

    default B objectArrayProperty(String name, String description)
    {
        return array(name, description, "object", false);
    }

    default B objectArrayProperty(String name, String description, boolean required)
    {
        return array(name, description, "object", required);
    }

    default B integerArrayProperty(String name, String description)
    {
        return array(name, description, "integer", false);
    }

    private B array(String name, String description, String itemType, boolean required)
    {
        Map<String, Object> items = new LinkedHashMap<>();
        items.put("type", itemType);
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("type", "array");
        property.put("items", items);
        property.put("description", description);
        return addProperty(name, property, required);
    }
}
