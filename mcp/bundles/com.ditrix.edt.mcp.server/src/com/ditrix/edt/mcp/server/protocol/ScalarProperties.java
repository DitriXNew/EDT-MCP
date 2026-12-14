/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.Arrays;
import java.util.Map;

/** Fluent JSON Schema scalar properties for any ordered property sink. */
interface ScalarProperties<B> extends PropertySink<B>
{
    default B stringProperty(String name, String description)
    {
        return scalar(name, description, "string", false);
    }

    default B stringProperty(String name, String description, boolean required)
    {
        return scalar(name, description, "string", required);
    }

    default B booleanProperty(String name, String description)
    {
        return scalar(name, description, "boolean", false);
    }

    default B booleanProperty(String name, String description, boolean required)
    {
        return scalar(name, description, "boolean", required);
    }

    default B integerProperty(String name, String description)
    {
        return scalar(name, description, "integer", false);
    }

    default B integerProperty(String name, String description, boolean required)
    {
        return scalar(name, description, "integer", required);
    }

    /** An optional integer with inclusive bounds; the bounds stay on the wire when the description is stripped. */
    default B integerProperty(String name, String description, int minimum, int maximum)
    {
        Map<String, Object> property = PropertySink.definition("integer", description);
        property.put("minimum", Integer.valueOf(minimum));
        property.put("maximum", Integer.valueOf(maximum));
        return addProperty(name, property, false);
    }

    default B numberProperty(String name, String description)
    {
        return scalar(name, description, "number", false);
    }

    default B numberProperty(String name, String description, boolean required)
    {
        return scalar(name, description, "number", required);
    }

    /** Closed sets only. Bilingual or open-ended vocabularies remain unrestricted strings. */
    default B enumProperty(String name, String description, String... values)
    {
        return enumProperty(name, description, false, values);
    }

    default B enumProperty(String name, String description, boolean required, String... values)
    {
        Map<String, Object> property = PropertySink.definition("string", description);
        property.put("enum", Arrays.asList(values));
        return addProperty(name, property, required);
    }
}
