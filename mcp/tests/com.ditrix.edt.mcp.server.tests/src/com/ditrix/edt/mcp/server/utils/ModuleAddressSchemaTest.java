/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.InputSchemaCompactor;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.ToolArgumentValidator;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress.Kind;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** One schema of the module address, the same in every tool, and kept on the wire by the compactor. */
public class ModuleAddressSchemaTest
{
    @Test
    public void theKindEnumIsTheTenCanonicalTokens()
    {
        List<String> tokens = new ArrayList<>();
        for (Kind kind : Kind.values())
        {
            tokens.add(kind.token());
        }
        assertEquals(tokens, List.of(ModuleAddressSchema.moduleTypes()));
        assertEquals(10, tokens.size());
    }

    /** The kind is bilingual on input, so it is a plain string whose text names the canonical kinds. */
    @Test
    public void theInputPairIsTwoStrings()
    {
        JsonObject schema = parse(ModuleAddressSchema.addModule(JsonSchemaBuilder.object(), true).build());
        JsonObject properties = schema.getAsJsonObject("properties"); //$NON-NLS-1$
        assertEquals("{\"type\":\"string\",\"description\":\"" + ModuleAddressSchema.FQN_DESCRIPTION + "\"}", //$NON-NLS-1$ //$NON-NLS-2$
            properties.get("fqn").toString()); //$NON-NLS-1$
        assertEquals("{\"type\":\"string\",\"description\":\"" + ModuleAddressSchema.MODULE_TYPE_DESCRIPTION + "\"}", //$NON-NLS-1$ //$NON-NLS-2$
            properties.get("moduleType").toString()); //$NON-NLS-1$
        assertEquals("One of Module, ObjectModule, ManagerModule, RecordSetModule, ValueManagerModule, CommandModule, " //$NON-NLS-1$
            + "ManagedApplicationModule, OrdinaryApplicationModule, SessionModule, ExternalConnectionModule; " //$NON-NLS-1$
            + "Russian names accepted. Omit when the object has only one module.", //$NON-NLS-1$
            ModuleAddressSchema.MODULE_TYPE_DESCRIPTION);
        assertEquals("[\"fqn\"]", schema.get("required").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("[]", parse(ModuleAddressSchema.addModule(JsonSchemaBuilder.object(), false).build()) //$NON-NLS-1$
            .get("required").toString()); //$NON-NLS-1$
    }

    @Test
    public void theCopySourceAndTheListUseTheSameKinds()
    {
        JsonObject properties = parse(ModuleAddressSchema.addModuleList(
            ModuleAddressSchema.addCopySource(JsonSchemaBuilder.object()), true).build()).getAsJsonObject("properties"); //$NON-NLS-1$
        assertEquals(ModuleAddressSchema.FROM_FQN_DESCRIPTION,
            properties.getAsJsonObject("fromFqn").get("description").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("{\"type\":\"string\",\"description\":\"" + ModuleAddressSchema.FROM_MODULE_TYPE_DESCRIPTION + "\"}", //$NON-NLS-1$ //$NON-NLS-2$
            properties.get("fromModuleType").toString()); //$NON-NLS-1$
        JsonObject list = properties.getAsJsonObject("modules"); //$NON-NLS-1$
        assertEquals("array", list.get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(list.get("description").getAsString().contains("ExternalConnectionModule; Russian names accepted.")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject item = list.getAsJsonObject("items"); //$NON-NLS-1$
        assertEquals("[\"fqn\"]", item.get("required").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("{\"type\":\"string\"}", item.getAsJsonObject("properties").get("moduleType").toString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** The validator runs before the reader: a Russian kind must pass it everywhere the shared schema declares one. */
    @Test
    public void theArgumentValidatorAcceptsEveryKindInBothLanguages()
    {
        String schema = ModuleAddressSchema.addModuleList(ModuleAddressSchema.addCopySource(
            ModuleAddressSchema.addModule(JsonSchemaBuilder.object(), false)), false).build();
        for (Kind kind : Kind.values())
        {
            for (String token : new String[] { kind.token(), kind.russianToken(),
                kind.russianToken().toLowerCase(Locale.ROOT) })
            {
                Map<String, Object> arguments = Map.of("fqn", "Catalog.X", "moduleType", token, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "fromFqn", "Catalog.Y", "fromModuleType", token, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "modules", List.of(Map.of("fqn", "Catalog.X", "moduleType", token))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                assertNull(token, ToolArgumentValidator.validate("t", schema, arguments)); //$NON-NLS-1$
                assertEquals(token, kind, Kind.ofToken(token));
            }
        }
        assertEquals(Kind.OBJECT_MODULE, Kind.ofToken("\u041c\u043e\u0434\u0443\u043b\u044c\u041e\u0431\u044a\u0435\u043a\u0442\u0430")); //$NON-NLS-1$
        // The shape is still checked: a kind is text, an item needs its fqn.
        assertNotNull(ToolArgumentValidator.validate("t", schema, //$NON-NLS-1$
            Map.of("modules", List.of(Map.of("moduleType", "ObjectModule"))))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Answers are canonical English: the output kind stays a closed enum. */
    @Test
    public void theAnswerFieldsCoverBothCases()
    {
        JsonObject properties = parse(ModuleAddressSchema.addAnswerFields(JsonSchemaBuilder.object()).build())
            .getAsJsonObject("properties"); //$NON-NLS-1$
        assertEquals(List.of("fqn", "moduleType", "file", "outsideMetadata"), new ArrayList<>(properties.keySet())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(enumOf(), properties.getAsJsonObject("moduleType").getAsJsonArray("enum")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("boolean", properties.getAsJsonObject("outsideMetadata").get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("object", ModuleAddressSchema.answerItemSchema().get("type")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The descriptions are the only statement of the value shape and of the optional kind, so they survive. */
    @Test
    public void theCompactorKeepsTheAddressTextsOnlyWhereThePairIsDeclared()
    {
        String full = ModuleAddressSchema.addModuleList(ModuleAddressSchema.addCopySource(
            ModuleAddressSchema.addModule(JsonSchemaBuilder.object().stringProperty("other", "Dropped."), true)), false) //$NON-NLS-1$ //$NON-NLS-2$
            .build();
        JsonObject kept = InputSchemaCompactor.compact("any_tool", JsonParser.parseString(full)) //$NON-NLS-1$
            .getAsJsonObject().getAsJsonObject("properties"); //$NON-NLS-1$
        assertEquals(ModuleAddressSchema.FQN_DESCRIPTION, description(kept, "fqn")); //$NON-NLS-1$
        assertEquals(ModuleAddressSchema.MODULE_TYPE_DESCRIPTION, description(kept, "moduleType")); //$NON-NLS-1$
        assertEquals(ModuleAddressSchema.FROM_FQN_DESCRIPTION, description(kept, "fromFqn")); //$NON-NLS-1$
        assertEquals(ModuleAddressSchema.FROM_MODULE_TYPE_DESCRIPTION, description(kept, "fromModuleType")); //$NON-NLS-1$
        assertEquals(ModuleAddressSchema.MODULES_DESCRIPTION, description(kept, "modules")); //$NON-NLS-1$
        assertFalse(kept.getAsJsonObject("other").has("description")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a list item never keeps prose", kept.getAsJsonObject("modules").getAsJsonObject("items") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .toString().contains("description")); //$NON-NLS-1$

        // A metadata tool's fqn alone is compacted as before; a modules string is not the address list.
        String metadata = JsonSchemaBuilder.object().stringProperty("fqn", "Object FQN.", true) //$NON-NLS-1$ //$NON-NLS-2$
            .enumProperty("moduleType", "Kind.", "A", "B").stringProperty("modules", "Names.").build(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        JsonObject alone = InputSchemaCompactor.compact("any_tool", JsonParser.parseString( //$NON-NLS-1$
            JsonSchemaBuilder.object().stringProperty("fqn", "Object FQN.", true).build())) //$NON-NLS-1$ //$NON-NLS-2$
            .getAsJsonObject().getAsJsonObject("properties"); //$NON-NLS-1$
        assertFalse(alone.getAsJsonObject("fqn").has("description")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject strings = InputSchemaCompactor.compact("any_tool", JsonParser.parseString(metadata)) //$NON-NLS-1$
            .getAsJsonObject().getAsJsonObject("properties"); //$NON-NLS-1$
        assertFalse("a plain modules string is not the address list", //$NON-NLS-1$
            strings.getAsJsonObject("modules").has("description")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(strings.getAsJsonObject("fqn").has("description")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String description(JsonObject properties, String name)
    {
        JsonElement value = properties.getAsJsonObject(name).get("description"); //$NON-NLS-1$
        return value == null ? null : value.getAsString();
    }

    private static JsonArray enumOf()
    {
        JsonArray tokens = new JsonArray();
        for (String token : ModuleAddressSchema.moduleTypes())
        {
            tokens.add(token);
        }
        return tokens;
    }

    private static JsonObject parse(String json)
    {
        return JsonParser.parseString(json).getAsJsonObject();
    }
}
