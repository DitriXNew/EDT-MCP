/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.BmActivity.GateCounters;
import com.ditrix.edt.mcp.server.utils.BmActivity.ServiceWaiter;
import com.ditrix.edt.mcp.server.utils.BmActivity.Snapshot;
import com.ditrix.edt.mcp.server.utils.BmActivity.ThreadFacts;
import com.ditrix.edt.mcp.server.utils.BmActivity.Transaction;
import com.ditrix.edt.mcp.server.utils.BmActivityVerdict;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Contract, bounds and rendering tests for {@link GetBmActivityTool}; the BM platform is a fake snapshot. */
public class GetBmActivityToolTest
{
    private static final String BEGIN_TX = "x.SynchronizedPlatformOrchestrator.beginTransaction:1";
    private static final String SYNC_EXEC = "org.eclipse.swt.widgets.Display.syncExec:1";

    private static GetBmActivityTool tool(Snapshot snapshot, AtomicInteger sampleMs)
    {
        return new GetBmActivityTool(ms ->
        {
            sampleMs.set(ms);
            return snapshot;
        });
    }

    private static Snapshot idle()
    {
        return new Snapshot(new GateCounters(0, false, 0, 0, "RUNNING", null, 1), null, List.of(), List.of(),
            List.of(), null, List.of(), List.of(), Map.of(), Map.of());
    }

    private static ThreadFacts thread(long id, String name, String state, String... frames)
    {
        return new ThreadFacts(id, name, state, List.of(frames), null, null, null, null, 0L, Boolean.FALSE, "Job");
    }

    private static JsonObject run(GetBmActivityTool tool, Map<String, String> params)
    {
        return JsonParser.parseString(tool.execute(params)).getAsJsonObject();
    }

    @Test
    public void contract()
    {
        GetBmActivityTool tool = new GetBmActivityTool();
        assertEquals("get_bm_activity", tool.getName());
        assertEquals(GetBmActivityTool.NAME, tool.getName());
        assertEquals(ResponseType.JSON, tool.getResponseType());
        assertTrue(tool.getDescription().contains("get_tool_guide('get_bm_activity')"));
        JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
        JsonObject properties = schema.getAsJsonObject("properties");
        assertTrue(properties.has("sampleMs"));
        assertTrue(properties.has("maxFrames"));
        assertTrue(schema.getAsJsonArray("required") == null || schema.getAsJsonArray("required").isEmpty());
        assertTrue(properties.getAsJsonObject("sampleMs").get("description").getAsString().contains("2000"));
        assertTrue(properties.getAsJsonObject("maxFrames").get("description").getAsString().contains("40"));
    }

    @Test
    public void outputSchemaDeclaresTheVerdictValuesAndRequiresOnlySuccess()
    {
        JsonObject schema = JsonParser.parseString(new GetBmActivityTool().getOutputSchema()).getAsJsonObject();
        JsonObject properties = schema.getAsJsonObject("properties");
        for (String key : new String[] { "verdict", "verdictReason", "advice", "gate", "transactions",
            "waitingServiceOperations", "blockedOnGate", "uiThread", "startingProjects" })
        {
            assertTrue(key, properties.has(key));
        }
        assertEquals(BmActivityVerdict.VALUES.size(), properties.getAsJsonObject("verdict").getAsJsonArray("enum").size());
        assertEquals(1, schema.getAsJsonArray("required").size());
        assertEquals("success", schema.getAsJsonArray("required").get(0).getAsString());
    }

    @Test
    public void defaultsAndBoundsAreApplied()
    {
        AtomicInteger sample = new AtomicInteger(-1);
        GetBmActivityTool tool = tool(idle(), sample);
        assertEquals("idle", run(tool, Map.of()).get("verdict").getAsString());
        assertEquals(GetBmActivityTool.DEFAULT_SAMPLE_MS, sample.get());
        run(tool, Map.of("sampleMs", "0"));
        assertEquals(0, sample.get());
        run(tool, Map.of("sampleMs", "2000"));
        assertEquals(2000, sample.get());
        run(tool, Map.of("sampleMs", "250.0"));
        assertEquals(250, sample.get());
    }

    @Test
    public void invalidParametersNameTheParameterAndNeverReadTheGate()
    {
        AtomicInteger reads = new AtomicInteger();
        GetBmActivityTool tool = new GetBmActivityTool(ms ->
        {
            reads.incrementAndGet();
            return idle();
        });
        String[][] cases = { { "sampleMs", "-1" }, { "sampleMs", "2001" }, { "sampleMs", "5000" }, { "sampleMs", "60000" }, { "sampleMs", "abc" },
            { "sampleMs", "1.5" }, { "maxFrames", "0" }, { "maxFrames", "41" }, { "maxFrames", "x" } };
        for (String[] pair : cases)
        {
            JsonObject result = run(tool, Map.of(pair[0], pair[1]));
            assertFalse(pair[0] + "=" + pair[1], result.get("success").getAsBoolean());
            assertTrue(result.get("error").getAsString(), result.get("error").getAsString().contains(pair[0]));
        }
        assertEquals(0, reads.get());
    }

    @Test
    public void spuriousArgumentsAreTolerated()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "Anything");
        assertEquals("idle", run(tool(idle(), new AtomicInteger()), params).get("verdict").getAsString());
    }

    @Test
    public void aReaderFailureBecomesAnActionableError()
    {
        GetBmActivityTool tool = new GetBmActivityTool(ms ->
        {
            throw new IllegalStateException("boom");
        });
        JsonObject result = run(tool, Map.of());
        assertFalse(result.get("success").getAsBoolean());
        assertTrue(result.get("error").getAsString().contains("get_server_status"));
    }

    @Test
    public void unknownGateRendersWithoutNullsOrCounters()
    {
        Snapshot unknown = new Snapshot(GateCounters.UNKNOWN, null, List.of(), List.of(), List.of(), null, List.of(),
            List.of(), Map.of(), Map.of());
        String json = tool(unknown, new AtomicInteger()).execute(Map.of());
        JsonObject result = JsonParser.parseString(json).getAsJsonObject();
        assertEquals("unknown", result.get("verdict").getAsString());
        assertTrue(result.getAsJsonObject("gate").keySet().isEmpty());
        assertFalse(result.has("uiThread"));
        assertFalse(json.contains("null"));
    }

    @Test
    public void rendersTheGateCycleWithFramesTruncatedAndNullsLeftOut()
    {
        ThreadFacts owner = thread(10, "Worker-10", "WAITING", "java.lang.Object.wait", SYNC_EXEC, "a.B.c",
            "com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.execute:5", "d.E.f");
        ThreadFacts ui = thread(1, "main", "WAITING", "java.lang.Object.wait", BEGIN_TX);
        ThreadFacts waiter = thread(20, "Worker-20", "WAITING", "java.lang.Object.wait",
            "x.SynchronizedPlatformOrchestrator.beginServiceOperation:1", "x.BmPlatformImpl.createNamespaceDataStore:2");
        Snapshot snapshot = new Snapshot(new GateCounters(1, false, 1, 0, "RUNNING", null, 9), null,
            List.of(new Transaction(owner, false, List.of("A"), null, null, true, Boolean.TRUE)),
            List.of(new ServiceWaiter(waiter, "createNamespaceDataStore", Long.valueOf(7000))), List.of(ui), ui,
            List.of(), List.of("A"), Map.of(), Map.of());
        JsonObject result = run(tool(snapshot, new AtomicInteger()), Map.of("maxFrames", "2"));
        assertEquals("deadlocked", result.get("verdict").getAsString());
        assertFalse(result.get("verdictReason").getAsString().isEmpty());
        assertFalse(result.get("advice").getAsString().isEmpty());
        JsonObject gate = result.getAsJsonObject("gate");
        assertEquals(1, gate.get("activeTransactions").getAsInt());
        assertEquals(1, gate.get("waitingServiceOperations").getAsInt());
        JsonObject transaction = result.getAsJsonArray("transactions").get(0).getAsJsonObject();
        assertFalse("observedForMs is absent on the first sight", transaction.has("observedForMs"));
        assertTrue(transaction.get("ownerIsMcpTool").getAsBoolean());
        assertFalse(transaction.get("readOnly").getAsBoolean());
        JsonObject ownerThread = transaction.getAsJsonObject("thread");
        assertEquals(2, ownerThread.getAsJsonArray("topFrames").size());
        assertEquals("UI thread (syncExec)", ownerThread.get("waitingOn").getAsString());
        assertEquals("Job", ownerThread.get("job").getAsString());
        JsonObject waiting = result.getAsJsonArray("waitingServiceOperations").get(0).getAsJsonObject();
        assertEquals("createNamespaceDataStore", waiting.get("operation").getAsString());
        assertEquals(7000, waiting.get("observedForMs").getAsLong());
        assertEquals("BM gate", result.getAsJsonObject("uiThread").get("waitingOn").getAsString());
        assertEquals(1, result.getAsJsonArray("blockedOnGate").size());
        assertEquals("A", result.getAsJsonArray("startingProjects").get(0).getAsString());
        assertNotNull(result.get("sampleMs"));
    }

    @Test
    public void anOwnerWhoseFullStackIsUnreadableHasNoOwnerIsMcpTool()
    {
        ThreadFacts owner = thread(10, "Worker-10", "RUNNABLE", "a.B.c");
        Snapshot snapshot = new Snapshot(new GateCounters(1, false, 0, 0, "RUNNING", null, 9), null,
            List.of(new Transaction(owner, false, List.of("A"), null, null, true, null)), List.of(), List.of(), null,
            List.of(), List.of(), Map.of(), Map.of());
        String json = tool(snapshot, new AtomicInteger()).execute(Map.of());
        JsonObject transaction = JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("transactions").get(0)
            .getAsJsonObject();
        assertFalse(transaction.has("ownerIsMcpTool"));
    }
}
