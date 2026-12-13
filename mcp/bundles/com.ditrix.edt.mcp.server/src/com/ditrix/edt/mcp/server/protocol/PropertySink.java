/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.LinkedHashMap;
import java.util.Map;

/** Destination for a complete JSON Schema property definition, in declaration order. */
interface PropertySink<B>
{
    B addProperty(String name, Map<String, Object> definition, boolean required);

    default B scalar(String name, String description, String type, boolean required)
    {
        return addProperty(name, definition(type, description), required);
    }

    static Map<String, Object> definition(String type, String description)
    {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("type", type);
        property.put("description", description);
        return property;
    }
}
