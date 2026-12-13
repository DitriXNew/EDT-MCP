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

import com.ditrix.edt.mcp.server.utils.ToolPreferences;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolArgumentValidator;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.impl.DebugPauseTool;
import com.ditrix.edt.mcp.server.tools.impl.StepTool;
import com.ditrix.edt.mcp.server.tools.impl.WaitForBreakTool;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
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
}
