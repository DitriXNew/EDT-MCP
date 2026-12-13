/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class FormMemberPropsTest
{
    @Test
    public void createParserRefusesBeforeWritingAndNamesRequestedType()
    {
        for (String token : List.of("Parameter", "Attribute"))
        {
            for (String kind : List.of("Array", "Structure", "Map", "FixedArray", "FixedStructure", "FixedMap"))
            {
                JsonObject property = JsonParser.parseString("{name:'valueType',value:{types:[{kind:'"
                    + kind + "'}]}}").getAsJsonObject();
                String result = new FormMemberProps().parse( List.of(property),
                    FormElementWriter.Kind.valueOf(token.toUpperCase(java.util.Locale.ROOT)),
                    new MdNameNormalizer.Report(true));
                JsonObject json = JsonParser.parseString(result).getAsJsonObject();
                assertFalse(result, json.get("success").getAsBoolean());
                assertTrue(result, result.contains(kind));
                assertTrue(result, result.contains("without a type"));
                assertTrue(result, result.contains("arbitrary"));
            }
        }
    }
}
