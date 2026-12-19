/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashMap;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpKeys;

/**
 * The one schema of a module address in a tool's input ({@code fqn} + {@code moduleType}, the copy source
 * {@code fromFqn} + {@code fromModuleType}, the {@code modules} list) and in its answer ({@code fqn},
 * {@code moduleType}, {@code file} + {@code outsideMetadata}). The texts are the same in every tool;
 * {@code InputSchemaCompactor} keeps them on the wire because the value shape and the optional kind are stated
 * nowhere else. Read the arguments with {@link ModuleAddressArguments}, print answers with
 * {@link ModuleAddressAnswer}.
 */
public final class ModuleAddressSchema
{
    /** The {@code fqn} text: the value shape. */
    public static final String FQN_DESCRIPTION = "Object that owns the module, e.g. 'CommonModule.Calc', " //$NON-NLS-1$
        + "'Catalog.Goods', 'Catalog.Goods.Form.ItemForm', 'Configuration'."; //$NON-NLS-1$

    /**
     * The module kind vocabulary of the input. A bilingual vocabulary is a plain string, as {@code ScalarProperties}
     * prescribes: an enum would make the argument validator refuse a Russian token the reader accepts.
     */
    private static final String MODULE_TYPE_VALUES = "One of " + String.join(", ", moduleTypes()) //$NON-NLS-1$ //$NON-NLS-2$
        + "; Russian names accepted."; //$NON-NLS-1$

    /** The {@code moduleType} text: the kinds, and when it may be left out. */
    public static final String MODULE_TYPE_DESCRIPTION = MODULE_TYPE_VALUES
        + " Omit when the object has only one module."; //$NON-NLS-1$

    /** The {@code fromFqn} text. */
    public static final String FROM_FQN_DESCRIPTION = "Copy source: the object that owns the module, as fqn."; //$NON-NLS-1$

    /** The {@code fromModuleType} text. */
    public static final String FROM_MODULE_TYPE_DESCRIPTION = "Copy source module, as moduleType; omit when its " //$NON-NLS-1$
        + "object has only one."; //$NON-NLS-1$

    /** The {@code modules} text: the item members carry no prose on the wire, so the kinds are named here. */
    public static final String MODULES_DESCRIPTION = "Modules as {fqn, moduleType} items; omit moduleType when the " //$NON-NLS-1$
        + "object has only one module. moduleType: " + MODULE_TYPE_VALUES; //$NON-NLS-1$

    /** The answer key of an outside-metadata resource's project-relative file name. */
    public static final String KEY_FILE = "file"; //$NON-NLS-1$

    private static final String TYPE = "type"; //$NON-NLS-1$
    private static final String STRING = "string"; //$NON-NLS-1$
    private static final String DESCRIPTION = "description"; //$NON-NLS-1$

    private ModuleAddressSchema()
    {
    }

    /** @return the ten module kinds' canonical tokens, in {@link BslModuleAddress.Kind} order */
    public static String[] moduleTypes()
    {
        BslModuleAddress.Kind[] kinds = BslModuleAddress.Kind.values();
        String[] tokens = new String[kinds.length];
        for (int i = 0; i < kinds.length; i++)
        {
            tokens[i] = kinds[i].token();
        }
        return tokens;
    }

    // ==================== input ====================

    /**
     * Adds {@code fqn} and the optional {@code moduleType}.
     *
     * @param schema the tool's input schema
     * @param required whether the module is required
     * @return the schema
     */
    public static JsonSchemaBuilder addModule(JsonSchemaBuilder schema, boolean required)
    {
        return schema.stringProperty(McpKeys.FQN, FQN_DESCRIPTION, required)
            .stringProperty(McpKeys.MODULE_TYPE, MODULE_TYPE_DESCRIPTION);
    }

    /**
     * Adds the optional copy source {@code fromFqn} and {@code fromModuleType}.
     *
     * @param schema the tool's input schema
     * @return the schema
     */
    public static JsonSchemaBuilder addCopySource(JsonSchemaBuilder schema)
    {
        return schema.stringProperty(McpKeys.FROM_FQN, FROM_FQN_DESCRIPTION)
            .stringProperty(McpKeys.FROM_MODULE_TYPE, FROM_MODULE_TYPE_DESCRIPTION);
    }

    /**
     * Adds the {@code modules} list of {fqn, moduleType} items.
     *
     * @param schema the tool's input schema
     * @param required whether the list is required
     * @return the schema
     */
    public static JsonSchemaBuilder addModuleList(JsonSchemaBuilder schema, boolean required)
    {
        Map<String, Object> item = JsonSchemaBuilder.object()
            .addProperty(McpKeys.FQN, Map.of(TYPE, STRING), true)
            .addProperty(McpKeys.MODULE_TYPE, Map.of(TYPE, STRING), false)
            .buildMap();
        Map<String, Object> list = new LinkedHashMap<>();
        list.put(TYPE, "array"); //$NON-NLS-1$
        list.put("items", item); //$NON-NLS-1$
        list.put(DESCRIPTION, MODULES_DESCRIPTION);
        return schema.addProperty(McpKeys.MODULES, list, required);
    }

    // ==================== output ====================

    /**
     * Adds the answer fields of one module reference to an output schema: {@code fqn} + {@code moduleType}, or
     * {@code file} + {@code outsideMetadata} for a resource outside the metadata tree.
     *
     * @param schema an output schema, or the item schema of an answer's rows
     * @return the schema
     */
    public static JsonSchemaBuilder addAnswerFields(JsonSchemaBuilder schema)
    {
        return schema.stringProperty(McpKeys.FQN, "Object that owns the module.") //$NON-NLS-1$
            .enumProperty(McpKeys.MODULE_TYPE, "The module of that object.", moduleTypes()) //$NON-NLS-1$
            .stringProperty(KEY_FILE, "Project-relative file name; only with outsideMetadata.") //$NON-NLS-1$
            .booleanProperty(McpKeys.OUTSIDE_METADATA,
                "true for a resource outside the metadata tree; it has no fqn and is not an input."); //$NON-NLS-1$
    }

    /**
     * The item schema of an answer's list of module references, for an array property of an output schema.
     *
     * @return the object schema
     */
    public static Map<String, Object> answerItemSchema()
    {
        return addAnswerFields(JsonSchemaBuilder.object()).buildMap();
    }
}
