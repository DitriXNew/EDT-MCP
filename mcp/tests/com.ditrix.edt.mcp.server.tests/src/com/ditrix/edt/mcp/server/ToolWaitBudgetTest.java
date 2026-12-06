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
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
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
                true, HostKind.WINDOWED) + MetadataCascadeBudget.RENAME_REPORT_TIMEOUT_MS;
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
        assertEquals(413, ConsentOperationBudget.promptWaitSeconds("delete_project", 413)); //$NON-NLS-1$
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

    @Test
    public void everyAcceptedTimeoutAndHostFitsTheCompletePhaseLedger()
    {
        long preflight = MetadataCascadeBudget.PREFLIGHT_TIMEOUT_MS;
        for (HostKind host : new HostKind[] {HostKind.HEADLESS, HostKind.WINDOWED})
        {
            long consent = host == HostKind.WINDOWED ? ConsentOperationBudget.CONSENT_WAIT_MS : 0L;
            for (int t = 60; t <= MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS; t++)
            {
                fits("delete preview single/batch", preflight, t * 1000L, //$NON-NLS-1$
                    MetadataCascadeBudget.deletePostMs(host));
                fits("delete confirm single/batch", preflight, t * 1000L, consent, //$NON-NLS-1$
                    MetadataCascadeBudget.deletePostMs(host));
            }
            for (int t = 60; t <= MetadataCascadeBudget.MAX_TIMEOUT_SECONDS; t++)
            {
                fits("rename confirm", preflight, t * 1000L, consent, //$NON-NLS-1$
                    MetadataCascadeBudget.RENAME_REPORT_TIMEOUT_MS);
                // The worker can continue for preflight + T + its job margin; only this poll owns HTTP.
                for (int poll = 0; poll <= MetadataCascadeBudget.RENAME_PREVIEW_WAIT_SECONDS; poll++)
                    fits("rename preview HTTP", poll * 1000L); //$NON-NLS-1$
            }
            for (int t = 10; t <= MetadataCascadeBudget.MAX_EXTENSION_TIMEOUT_SECONDS; t++)
            {
                fits("extensions list/preview", preflight, t * 1000L); //$NON-NLS-1$
                fits("extensions confirm", preflight, t * 1000L, consent); //$NON-NLS-1$
            }
        }
        for (String debug : new String[] {"step", "wait_for_break", "debug_pause"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            for (int t = 1; t <= ToolWaitBudget.MAX_DEBUG_WAIT_SECONDS; t++)
                fits(debug, t * 1000L, ToolWaitBudget.DEBUG_AUXILIARY_MS);
        fits("standalone consent phase", 3 * ApplicationSupport.LOOKUP_TIMEOUT_MS, //$NON-NLS-1$
            DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS,
            PreferenceConstants.MAX_DESTRUCTIVE_CONSENT_WAIT_SECONDS * 1000L);
    }

    private static void fits(String path, long... phases)
    {
        long total = McpServer.TOOL_QUEUE_WAIT_MS + McpServer.TOOL_CANCELLATION_RESERVE_MS
            + McpServer.TOOL_DELIVERY_RESERVE_MS;
        for (long phase : phases) total += phase;
        assertTrue(path + ": " + total, total <= McpServer.DEFERRED_RESPONSE_DEADLINE_MS); //$NON-NLS-1$
    }
}
