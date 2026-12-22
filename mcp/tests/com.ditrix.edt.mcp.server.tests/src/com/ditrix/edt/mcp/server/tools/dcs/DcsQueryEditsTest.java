/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind.REPORT_MAIN_DCS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DcsFactory;
import com.ditrix.edt.mcp.server.utils.BslBlockEdits;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsHash;
import com.ditrix.edt.mcp.server.utils.DcsReadProjection;
import com.ditrix.edt.mcp.server.utils.QueryWriteValidation;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The read boundary prepares an ordinary query update without changing the schema. */
public class DcsQueryEditsTest
{
    private static final String ROOT = "Report.Sales";
    private static final String NODE = ROOT + "#/dataSets/Retail";
    private final DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
    private final DataCompositionSchemaDataSetQuery query = DcsFactory.eINSTANCE.createDataCompositionSchemaDataSetQuery();

    public DcsQueryEditsTest()
    {
        query.setName("Retail");
        query.setQuery("SELECT 1 AS Amount");
        schema.getDataSets().add(query);
    }

    @Test
    public void exactEditKeepsOtherMembersAndSuppliesTheWholeQueryToValidation()
    {
        JsonObject body = body(edit(" 1 ", " 23 "));
        body.addProperty("autoFillFields", false);
        assertNull(prepare(NODE, body, DcsHash.compute(schema)));
        assertEquals(JsonParser.parseString("{\"query\":\"SELECT 23 AS Amount\",\"autoFillFields\":false}"), body);
        assertEquals(List.of(new QueryWriteValidation.Query("body/query", "SELECT 23 AS Amount", true)),
            QueryWriteValidation.dcs("dataSet", body, null));
    }

    @Test
    public void longQueryUsesTheHashCheckedSnapshotAfterTheReadEnds()
    {
        String prefix = "SELECT\r\n" + "\t// preserved  \r\n".repeat(1400);
        String suffix = "\r\nFROM Catalog.Catalog AS C\r\n";
        query.setQuery(prefix + "\tC.Ref" + suffix);
        JsonObject body = body(edit("\tC.Ref", "\tC.Ref,\n\t1 AS Amount"));
        var mutation = new DcsWriteServices.Mutation(DcsAddress.parse(NODE).address(), "update", "dataSet",
            body, DcsHash.compute(schema), null, null);
        var source = DcsWriteRequest.readBeforeWrite(mutation, schema, ROOT, REPORT_MAIN_DCS);
        query.setQuery("SELECT 2");
        assertNull(source.expand(mutation.address(), body));
        assertEquals(prefix + "\tC.Ref,\r\n\t1 AS Amount" + suffix, body.get("query").getAsString());
        assertEquals("SELECT 2", query.getQuery());
    }

    @Test
    public void adjacentEditsUseTheOriginalTextInEitherOrder()
    {
        JsonObject first = edit("1", "21");
        JsonObject second = edit(" AS", "");
        for (JsonObject body : List.of(body(first, second), body(second, first)))
        {
            assertNull(prepare(NODE, body, DcsHash.compute(schema)));
            assertEquals("SELECT 21 Amount", body.get("query").getAsString());
        }
        JsonObject swap = body(edit("SELECT", "Amount"), edit("Amount", "SELECT"));
        assertNull(prepare(NODE, swap, DcsHash.compute(schema)));
        assertEquals("Amount 1 AS SELECT", swap.get("query").getAsString());
    }

    @Test
    public void scalarGetKeepsCrlfAndEditsCopyUntouchedMixedEndingsVerbatim()
    {
        String text = "ВЫБРАТЬ\r\n\t1,\r\n\t2,\r\n\t3  ";
        query.setQuery(text);
        var page = DcsReadProjection.render(ROOT, REPORT_MAIN_DCS, schema,
            new DcsReadProjection.ReadRequest(DcsAddress.parse(NODE + "/query").address(), "dataSet", "en"), null, 0);
        assertTrue(page.error(), page.isSuccess());
        assertTrue(page.markdown(), page.markdown().contains("**Page characters:** " + text.length() + "\n"));
        assertTrue(page.markdown(), page.markdown().contains("```sql\n" + text + "\n```"));
        JsonObject body = body(edit("1,\n\t2", "4,\n\t5"), edit("3", "6"));
        assertNull(prepare(NODE, body, DcsHash.compute(schema)));
        assertEquals("ВЫБРАТЬ\r\n\t4,\r\n\t5,\r\n\t6  ", body.get("query").getAsString());

        query.setQuery("a\nb\r\nc\r\nd\n");
        body = body(edit("b\nc", "B\r\nC"));
        assertNull(prepare(NODE, body, DcsHash.compute(schema)));
        assertEquals("a\nB\nC\r\nd\n", body.get("query").getAsString());
    }

    @Test
    public void matchCountsIncludeSelfOverlapAndRefusalsAreAtomic()
    {
        query.setQuery("SELECT aaa AS PrivateMarker");
        for (String missing : List.of("select", "SELECT  aaa", "changed"))
        {
            refused(body(edit("aaa", "changed"), edit(missing, "x")), "queryEdits[1]", "matched 0 times",
                "action='get'", NODE + "/query");
        }
        refused(body(edit("aa", "x")), "queryEdits[0]", "matched 2 times", NODE + "/query");
        refused(body(edit("aaa AS", "x"), edit("SELECT a", "y")), "queryEdits[0]", "queryEdits[1]", "overlap");
    }

    @Test
    public void malformedEntriesAndOversizeBatchesAreRefused()
    {
        for (String value : List.of("null", "[]", "{}", "[1]", "[{}]", "[{\"oldText\":\"1\"}]",
            "[{\"oldText\":1,\"newText\":\"2\"}]", "[{\"oldText\":\"1\",\"newText\":false}]"))
        {
            refused(JsonParser.parseString("{\"queryEdits\":" + value + "}").getAsJsonObject(), "queryEdits");
        }
        refused(body(edit("", "x")), "queryEdits[0]", "non-empty oldText");
        JsonObject extra = edit("1", "x");
        extra.addProperty("replaceAll", true);
        refused(body(extra), "queryEdits[0]", "replaceAll", "Remove");
        JsonObject many = body();
        for (int i = 0; i <= BslBlockEdits.MAX_EDITS; i++) many.getAsJsonArray("queryEdits").add(edit("1", "2"));
        refused(many, "queryEdits", "1 to " + BslBlockEdits.MAX_EDITS);

        String limit = "x".repeat(BslBlockEdits.MAX_OLD_SOURCE_LENGTH - 1) + "\r\n";
        query.setQuery(limit + "y");
        refused(body(edit(limit + "y", "")), "oldText", "at most " + BslBlockEdits.MAX_OLD_SOURCE_LENGTH);
        JsonObject allowed = body(edit(limit, ""));
        assertNull(prepare(NODE, allowed, DcsHash.compute(schema)));
        assertEquals("y", allowed.get("query").getAsString());
    }

    @Test
    public void missingAndStaleHashWinOverFragmentErrors()
    {
        String hash = DcsHash.compute(schema);
        JsonObject body = body(edit("missing", "2"));
        DcsAddress address = DcsAddress.parse(NODE).address();
        assertEquals(DcsHashChecks.readFirstError(hash, "update", address, ROOT, REPORT_MAIN_DCS),
            prepare(NODE, body, null));
        String stale = DcsHash.compute(null);
        assertEquals(DcsHashChecks.expectedHashError(stale, hash, address), prepare(NODE, body, stale));
        assertEquals(body(edit("missing", "2")), body);
    }

    @Test
    public void missingSchemaAndIndexFallbackCannotCreateADataSet()
    {
        JsonObject body = body(edit("1", "2"));
        var mutation = new DcsWriteServices.Mutation(DcsAddress.parse(NODE).address(), "update", "dataSet",
            body, DcsHash.compute(null), null, null);
        var absent = DcsWriteRequest.readBeforeWrite(mutation, null, ROOT, REPORT_MAIN_DCS);
        assertTrue(absent.error(), absent.error().contains("body.queryEdits needs an existing query data set"));
        String error = prepare(ROOT + "#/dataSets/0", body, DcsHash.compute(schema));
        assertNotNull(error);
        assertTrue(error, error.contains("queryEdits") && error.contains("data set name"));
        assertEquals(body(edit("1", "2")), body);
    }

    @Test
    public void onlyAnExistingQueryCanSupplyTheTextIncludingInsideAUnion()
    {
        var union = DcsFactory.eINSTANCE.createDataCompositionSchemaDataSetUnion();
        union.setName("All");
        union.getItems().add(query);
        schema.getDataSets().add(union);
        var object = DcsFactory.eINSTANCE.createDataCompositionSchemaDataSetObject();
        object.setName("Other");
        schema.getDataSets().add(object);
        String hash = DcsHash.compute(schema);
        for (String name : List.of("All", "Other", "Absent"))
        {
            String error = prepare(ROOT + "#/dataSets/" + name, body(edit("1", "2")), hash);
            assertNotNull(error);
            assertTrue(error, error.contains("queryEdits") && error.contains(name) && error.contains("get"));
        }
        JsonObject body = body(edit("1", "2"));
        assertNull(prepare(ROOT + "#/dataSets/All/items/Retail", body, hash));
        assertEquals("SELECT 2 AS Amount", body.get("query").getAsString());
    }

    private void refused(JsonObject body, String... reasons)
    {
        JsonObject original = body.deepCopy();
        String error = prepare(NODE, body, DcsHash.compute(schema));
        assertNotNull(error);
        for (String reason : reasons) assertTrue(error, error.contains(reason));
        assertFalse(error, error.contains("PrivateMarker"));
        assertEquals(original, body);
    }

    private String prepare(String node, JsonObject body, String hash)
    {
        String before = DcsHash.compute(schema);
        var mutation = new DcsWriteServices.Mutation(DcsAddress.parse(node).address(), "update", "dataSet",
            body, hash, null, null);
        var source = DcsWriteRequest.readBeforeWrite(mutation, schema, ROOT, REPORT_MAIN_DCS);
        String error = source.expand(mutation.address(), body);
        assertEquals(before, DcsHash.compute(schema));
        return error;
    }

    private static JsonObject body(JsonObject... entries)
    {
        JsonArray edits = new JsonArray();
        for (JsonObject entry : entries) edits.add(entry);
        JsonObject body = new JsonObject();
        body.add("queryEdits", edits);
        return body;
    }

    private static JsonObject edit(String oldText, String newText)
    {
        JsonObject entry = new JsonObject();
        entry.addProperty("oldText", oldText);
        entry.addProperty("newText", newText);
        return entry;
    }
}
