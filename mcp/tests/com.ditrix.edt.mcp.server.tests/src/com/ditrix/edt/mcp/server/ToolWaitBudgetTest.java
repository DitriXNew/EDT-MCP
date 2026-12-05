/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.preferences.PreferenceConstants;
import com.ditrix.edt.mcp.server.protocol.ToolArgumentValidator;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.impl.DebugPauseTool;
import com.ditrix.edt.mcp.server.tools.impl.StepTool;
import com.ditrix.edt.mcp.server.tools.impl.WaitForBreakTool;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.tools.base.WriteExportBarrier;
import com.google.gson.JsonParser;

/** Guards explicit waits against the transport deadline, including a full admission wait. */
public class ToolWaitBudgetTest
{
    @Test
    public void maximumWaitFitsAfterQueueingWithThirtySecondsToFinish()
    {
        assertTrue(McpServer.MAX_TOOL_WAIT_SECONDS > 0);
        long queuedWaitMs = McpServer.TOOL_QUEUE_WAIT_MS + McpServer.MAX_TOOL_WAIT_SECONDS * 1000L;
        assertTrue(queuedWaitMs + 30_000L <= McpServer.DEFERRED_RESPONSE_DEADLINE_MS);
    }

    @Test
    public void consentFitsAfterApplicationAndSharedDatabasePreflightAndUiProbe()
    {
        long preflightMs = 3 * ApplicationSupport.LOOKUP_TIMEOUT_MS;
        long totalMs = McpServer.TOOL_QUEUE_WAIT_MS + preflightMs
            + DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS
            + PreferenceConstants.MAX_DESTRUCTIVE_CONSENT_WAIT_SECONDS * 1000L;
        assertTrue(PreferenceConstants.MAX_DESTRUCTIVE_CONSENT_WAIT_SECONDS
            >= PreferenceConstants.DEFAULT_DESTRUCTIVE_CONSENT_WAIT_SECONDS);
        assertTrue(totalMs + 30_000L <= McpServer.DEFERRED_RESPONSE_DEADLINE_MS);
    }

    @Test
    public void cascadeFitsAfterSeparatePreflightWithThirtySecondsToFinish()
    {
        long totalMs = McpServer.TOOL_QUEUE_WAIT_MS + MetadataCascadeBudget.PREFLIGHT_TIMEOUT_MS
            + ConsentOperationBudget.maximumWaitAfterPreflightMs(MetadataCascadeBudget.MAX_TIMEOUT_SECONDS * 1000L,
                true, HostKind.WINDOWED);
        assertTrue(MetadataCascadeBudget.MAX_TIMEOUT_SECONDS > 301);
        assertTrue(totalMs + 30_000L <= McpServer.DEFERRED_RESPONSE_DEADLINE_MS);
    }

    @Test
    public void deleteFitsWithPreflightAndBothPostMutationExportWaits()
    {
        long totalMs = McpServer.TOOL_QUEUE_WAIT_MS + MetadataCascadeBudget.PREFLIGHT_TIMEOUT_MS
            + MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS * 1000L
            + MetadataCascadeBudget.DELETE_EXPORT_TIMEOUT_MS;
        assertTrue(MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS > 301);
        assertTrue(totalMs + 30_000L <= McpServer.DEFERRED_RESPONSE_DEADLINE_MS);
    }

    @Test
    public void windowedDeleteFitsWithConsentAndItsSingleExportWait()
    {
        long totalMs = McpServer.TOOL_QUEUE_WAIT_MS + MetadataCascadeBudget.PREFLIGHT_TIMEOUT_MS
            + ConsentOperationBudget.maximumWaitAfterPreflightMs(
                MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS * 1000L, true, HostKind.WINDOWED)
            + WriteExportBarrier.DEADLINE_MS;
        assertTrue(totalMs + 30_000L <= McpServer.DEFERRED_RESPONSE_DEADLINE_MS);
    }

    @Test
    public void legacyConsentPreferenceCannotConsumeTheOperationBudget()
    {
        for (String tool : new String[] {"delete_metadata", "rename_metadata_object", "infobase_extensions"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertEquals(45, ConsentOperationBudget.promptWaitSeconds(tool, 45));
            assertEquals(55, ConsentOperationBudget.promptWaitSeconds(tool, 415));
            assertTrue(ConsentOperationBudget.promptWaitSeconds(tool, 415) * 1000L
                + DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS <= ConsentOperationBudget.CONSENT_WAIT_MS);
        }
        assertEquals(415, ConsentOperationBudget.promptWaitSeconds("delete_project", 415)); //$NON-NLS-1$
    }

    @Test
    public void debugSchemasRefuseOversizedWaitsAtTheArgumentBoundary()
    {
        for (IMcpTool tool : new IMcpTool[] {new StepTool(), new WaitForBreakTool(), new DebugPauseTool()})
        {
            String schema = tool.getInputSchema();
            int max = McpServer.MAX_TOOL_WAIT_SECONDS;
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
}
