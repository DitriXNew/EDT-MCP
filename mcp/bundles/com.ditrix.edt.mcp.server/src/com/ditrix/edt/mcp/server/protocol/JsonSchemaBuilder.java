/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builder for JSON Schema objects.
 * Used to build inputSchema for MCP tools in a type-safe way.
 */
public class JsonSchemaBuilder implements ScalarProperties<JsonSchemaBuilder>, ArrayProperties<JsonSchemaBuilder>
{
    /** JSON Schema {@code "object"} type token. */
    private static final String TYPE_OBJECT = "object"; //$NON-NLS-1$

    /** JSON Schema {@code "description"} key. */
    private static final String KEY_DESCRIPTION = "description"; //$NON-NLS-1$

    private final Map<String, Object> schema = new LinkedHashMap<>();
    private final Map<String, Object> properties = new LinkedHashMap<>();
    private final List<String> required = new ArrayList<>();

    /**
     * Creates a new schema builder with type "object".
     * 
     * @return new builder
     */
    public static JsonSchemaBuilder object()
    {
        JsonSchemaBuilder builder = new JsonSchemaBuilder();
        builder.schema.put("type", TYPE_OBJECT); //$NON-NLS-1$
        return builder;
    }
    
    @Override
    public JsonSchemaBuilder addProperty(String name, Map<String, Object> definition, boolean required)
    {
        properties.put(name, definition);
        if (required)
        {
            this.required.add(name);
        }
        return this;
    }

    /**
     * Adds an object property to the schema. The nested object's inner shape is left
     * unconstrained ({@code {"type":"object"}}) on purpose: an {@code outputSchema}
     * must stay permissive so a conformant client never rejects a valid payload whose
     * nested fields are conditional. Use for a {@code Map}/nested-object field.
     *
     * @param name property name
     * @param description property description
     * @return this builder
     */
    public JsonSchemaBuilder objectProperty(String name, String description)
    {
        return objectProperty(name, description, false);
    }

    /**
     * Adds an object property to the schema (inner shape unconstrained).
     *
     * @param name property name
     * @param description property description
     * @param required whether property is required
     * @return this builder
     */
    public JsonSchemaBuilder objectProperty(String name, String description, boolean required)
    {
        return scalar(name, description, TYPE_OBJECT, required);
    }

    /**
     * Adds a nested object whose properties and required members are declared by another builder.
     *
     * @param name property name
     * @param description property description
     * @param nested the nested object schema
     * @param required whether this property is required in its parent
     * @return this builder
     */
    public JsonSchemaBuilder objectProperty(String name, String description, JsonSchemaBuilder nested,
        boolean required)
    {
        Map<String, Object> prop = nested.buildMap();
        prop.put(KEY_DESCRIPTION, description);
        return addProperty(name, prop, required);
    }

    /**
     * Adds a property described by a composed or otherwise custom JSON Schema.
     *
     * @param name property name
     * @param description property description
     * @param propertySchema the property's schema, copied before adding the description
     * @return this builder
     */
    public JsonSchemaBuilder property(String name, String description, Map<String, Object> propertySchema)
    {
        Map<String, Object> prop = new LinkedHashMap<>(propertySchema);
        prop.put(KEY_DESCRIPTION, description);
        properties.put(name, prop);
        return this;
    }

    /**
     * Adds a property whose schema is given as compact JSON text, e.g. an array whose item members
     * are declared. Numbers keep their written form ({@code 0}, not {@code 0.0}).
     *
     * @param name property name
     * @param description property description
     * @param schemaJson the property's schema as a JSON object text
     * @return this builder
     */
    public JsonSchemaBuilder property(String name, String description, String schemaJson)
    {
        com.google.gson.JsonObject prop = com.google.gson.JsonParser.parseString(schemaJson).getAsJsonObject();
        prop.addProperty(KEY_DESCRIPTION, description);
        properties.put(name, prop);
        return this;
    }

    /**
     * Builds the schema as a JSON string.
     *
     * @return JSON schema string
     */
    public String build()
    {
        schema.put("properties", properties); //$NON-NLS-1$
        schema.put("required", required); //$NON-NLS-1$
        return GsonProvider.toJson(schema);
    }
    
    /**
     * Builds the schema as a Map for direct use.
     * 
     * @return schema as map
     */
    public Map<String, Object> buildMap()
    {
        Map<String, Object> result = new LinkedHashMap<>(schema);
        result.put("properties", new LinkedHashMap<>(properties)); //$NON-NLS-1$
        result.put("required", new ArrayList<>(required)); //$NON-NLS-1$
        return result;
    }
}
