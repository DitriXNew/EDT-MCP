/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ToolPreferences;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolArgumentValidator;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.tools.impl.DebugPauseTool;
import com.ditrix.edt.mcp.server.tools.impl.StepTool;
import com.ditrix.edt.mcp.server.tools.impl.WaitForBreakTool;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Guards explicit waits against the transport deadline, including a full admission wait. */
public class ToolWaitBudgetTest
{
    @Test
    public void maximumWaitFitsAfterQueueingWithThirtySecondsToFinish()
    {
        assertTrue(McpServer.MAX_TOOL_WAIT_SECONDS > 0);
        assertTrue(MetadataCascadeBudget.RESERVES_MS + McpServer.MAX_TOOL_WAIT_SECONDS * 1000L
            <= McpServer.DEFERRED_RESPONSE_DEADLINE_MS);
    }

    /** I1: every path, every accepted T, both hosts fit; each derived cap is tight (one more second fails). */
    @Test
    public void everyPathAcceptedTimeoutAndHostFitsTheRegistry()
    {
        for (MetadataCascadeBudget.Path path : MetadataCascadeBudget.Path.values())
        {
            int max = path == MetadataCascadeBudget.Path.RENAME_PREVIEW_POLL
                ? MetadataCascadeBudget.MAX_TIMEOUT_SECONDS : path.maxSeconds();
            assertTrue(path + " max " + max, max >= path.minSeconds); //$NON-NLS-1$
            for (HostKind host : new HostKind[] {HostKind.HEADLESS, HostKind.WINDOWED})
                for (int t = path.minSeconds; t <= max; t++)
                {
                    long total = path.totalMs(t * 1000L, host);
                    assertTrue(path + " " + host + " T=" + t + ": " + total, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        total <= McpServer.DEFERRED_RESPONSE_DEADLINE_MS);
                }
            if (path != MetadataCascadeBudget.Path.RENAME_PREVIEW_POLL)
            {
                long over = Math.max(path.totalMs((max + 1) * 1000L, HostKind.WINDOWED),
                    path.totalMs((max + 1) * 1000L, HostKind.HEADLESS));
                assertTrue(path + " cap is not tight", over > McpServer.DEFERRED_RESPONSE_DEADLINE_MS); //$NON-NLS-1$
            }
        }
    }

    /** I2: every phase we time keeps PHASE_SLACK_MS after its inner waits; the operation is T itself. */
    @Test
    public void everyEnvelopedPhaseKeepsSlackAfterItsInnerWaits()
    {
        assertTrue(ToolWaitBudget.PHASE_SLACK_MS > 0L);
        for (MetadataCascadeBudget.Path path : MetadataCascadeBudget.Path.values())
            for (HostKind host : new HostKind[] {HostKind.HEADLESS, HostKind.WINDOWED})
                for (long t : new long[] {path.minSeconds * 1000L, 300_000L})
                    for (MetadataCascadeBudget.Phase phase : path.phases(t, host))
                    {
                        String where = path + " " + host + " " + phase; //$NON-NLS-1$ //$NON-NLS-2$
                        assertTrue(where, phase.innerMs() > 0L);
                        if (phase.kind() == MetadataCascadeBudget.Kind.ENVELOPE)
                            assertTrue(where, phase.slackMs() >= ToolWaitBudget.PHASE_SLACK_MS);
                        else
                            assertEquals(where, 0L, phase.slackMs());
                    }
    }

    /** The constants the tools and preferences publish are the registry's, not separate arithmetic. */
    @Test
    public void publishedCapsAreTheRegistryCaps()
    {
        assertEquals(MetadataCascadeBudget.Path.DELETE_CONFIRM.maxSeconds(),
            MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS);
        assertEquals(MetadataCascadeBudget.Path.RENAME_CONFIRM.maxSeconds(), MetadataCascadeBudget.MAX_TIMEOUT_SECONDS);
        assertEquals(MetadataCascadeBudget.Path.EXTENSIONS_CONFIRM.maxSeconds(),
            MetadataCascadeBudget.MAX_EXTENSION_TIMEOUT_SECONDS);
        assertEquals(MetadataCascadeBudget.Path.DEBUG.maxSeconds(), ToolWaitBudget.MAX_DEBUG_WAIT_SECONDS);
        assertEquals(MetadataCascadeBudget.Path.CONSENT_STANDALONE.maxSeconds(),
            ToolPreferences.MAX_DESTRUCTIVE_CONSENT_WAIT_SECONDS);
        assertTrue(ToolPreferences.MAX_DESTRUCTIVE_CONSENT_WAIT_SECONDS
            >= ToolPreferences.DEFAULT_DESTRUCTIVE_CONSENT_WAIT_SECONDS);
        assertTrue(MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS > 301);
        assertTrue(MetadataCascadeBudget.MAX_TIMEOUT_SECONDS > 301);
        // Read-only/preview variants are never longer than the confirm path that bounds the shared parameter.
        assertTrue(MetadataCascadeBudget.Path.DELETE_PREVIEW.maxSeconds()
            >= MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS);
        assertTrue(MetadataCascadeBudget.Path.EXTENSIONS_READ.maxSeconds()
            >= MetadataCascadeBudget.MAX_EXTENSION_TIMEOUT_SECONDS);
    }

    @Test
    public void legacyConsentPreferenceCannotConsumeTheOperationBudget()
    {
        for (String tool : new String[] {"delete_metadata", "rename_metadata_object", "infobase_extensions"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertEquals(45, ConsentOperationBudget.promptWaitSeconds(tool, 45));
            assertEquals(55, ConsentOperationBudget.promptWaitSeconds(tool, 415));
            assertTrue(ConsentOperationBudget.promptWaitSeconds(tool, 415) * 1000L
                + DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS + ToolWaitBudget.PHASE_SLACK_MS
                <= ConsentOperationBudget.CONSENT_WAIT_MS);
        }
        assertEquals(411, ConsentOperationBudget.promptWaitSeconds("delete_project", 411)); //$NON-NLS-1$
    }

    @Test
    public void debugSchemasRefuseOversizedWaitsAtTheArgumentBoundary()
    {
        for (IMcpTool tool : new IMcpTool[] {new StepTool(), new WaitForBreakTool(), new DebugPauseTool()})
        {
            String schema = tool.getInputSchema();
            int max = ToolWaitBudget.MAX_DEBUG_WAIT_SECONDS;
            assertEquals(max, JsonParser.parseString(schema).getAsJsonObject()
                .getAsJsonObject("properties").getAsJsonObject("timeout").get("maximum").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            for (int accepted : new int[] {0, max - 1, max})
            {
                assertNull(ToolArgumentValidator.validate(tool.getName(), schema,
                    Map.of("timeout", accepted))); //$NON-NLS-1$
            }
            for (int refused : new int[] {max + 1, 590, 600, Integer.MAX_VALUE})
            {
                String error = ToolArgumentValidator.validate(tool.getName(), schema,
                    Map.of("timeout", refused)); //$NON-NLS-1$
                assertNotNull(error);
                assertTrue(error, error.contains("timeout")); //$NON-NLS-1$
                assertTrue(error, error.contains("must be at most " + max)); //$NON-NLS-1$
                assertTrue(error, error.contains(Integer.toString(refused)));
            }
        }
    }
    /**
     * Every waitSeconds declares 0..max in tools/list, and that max is the one its tool enforces: one second
     * more is refused by the tool, the max itself is not.
     */
    @Test
    public void everyWaitSecondsDeclaresTheRangeItsToolEnforces()
    {
        McpToolRegistry registry = McpToolRegistry.getInstance();
        new McpServer().registerTools();
        try
        {
            int checked = 0;
            List<String> problems = new ArrayList<>();
            for (IMcpTool tool : registry.getAllTools())
            {
                JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
                JsonObject properties = schema.getAsJsonObject("properties"); //$NON-NLS-1$
                JsonObject wait = properties == null ? null : properties.getAsJsonObject(WAIT); 
                if (wait == null)
                {
                    continue;
                }
                assertEquals(tool.getName(), 0, wait.get("minimum").getAsInt()); //$NON-NLS-1$
                int max = wait.get("maximum").getAsInt(); //$NON-NLS-1$
                String range = "from 0 to " + max; //$NON-NLS-1$
                String over = tool.execute(waitArguments(tool.getName(), schema, max + 1));
                if (!over.contains(range))
                {
                    problems.add(tool.getName() + " over the max: " + over); //$NON-NLS-1$
                }
                String at = tool.execute(waitArguments(tool.getName(), schema, max));
                if (at.contains(WAIT + " must be")) //$NON-NLS-1$
                {
                    problems.add(tool.getName() + " at the max: " + at); //$NON-NLS-1$
                }
                checked++;
            }
            assertTrue(String.join("\n", problems), problems.isEmpty()); //$NON-NLS-1$
            assertTrue("waitSeconds tools found: " + checked, checked >= 16); //$NON-NLS-1$
        }
        finally
        {
            registry.clear();
        }
    }

    /** Arguments a tool checks before its wait. */
    private static final Map<String, Map<String, String>> REACH_THE_WAIT_CHECK = Map.of(
        "get_comparison_node", Map.of("objectFqn", "Catalog.Absent")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static final String WAIT = "waitSeconds"; //$NON-NLS-1$

    /** The wait plus a placeholder for each required argument; a wait that needs a readiness wait gets one. */
    private static Map<String, String> waitArguments(String tool, JsonObject schema, int seconds)
    {
        Map<String, String> arguments = new HashMap<>(REACH_THE_WAIT_CHECK.getOrDefault(tool, Map.of()));
        JsonArray required = schema.getAsJsonArray("required"); //$NON-NLS-1$
        if (required != null)
        {
            required.forEach(name -> arguments.putIfAbsent(name.getAsString(), "Absent")); //$NON-NLS-1$
        }
        if (schema.getAsJsonObject("properties").has(WriteReadinessWait.KEY)) //$NON-NLS-1$
        {
            arguments.put(WriteReadinessWait.KEY, "1"); //$NON-NLS-1$
        }
        arguments.put(WAIT, Integer.toString(seconds));
        return arguments;
    }
}
