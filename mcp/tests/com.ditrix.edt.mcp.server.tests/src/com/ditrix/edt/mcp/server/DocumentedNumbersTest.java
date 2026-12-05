/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import java.util.concurrent.TimeUnit;

import org.junit.Test;

import com.ditrix.edt.mcp.server.ipc.StdioBootstrap;
import com.ditrix.edt.mcp.server.preferences.PreferenceConstants;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.WireIds;
import com.ditrix.edt.mcp.server.transport.CancellationSlots;
import com.ditrix.edt.mcp.server.transport.HttpTransport;
import com.ditrix.edt.mcp.server.transport.IpcConnection;

/**
 * The numbers the user documentation states for the plugin are its constants: each row is a phrase of a document,
 * with the constants' values in its {@code %s}, and the document must hold it (whitespace aside). A changed constant
 * fails here until its document says the new number; a number a document states and no row pins is written as the
 * constant's name instead. The multi-EDT proxy pins the numbers it documents alike, with the same check
 * ({@link DocumentedNumbers}).
 */
public class DocumentedNumbersTest
{
    private static final String CLIENTS = "docs/clients.md"; //$NON-NLS-1$
    private static final String SECURITY = "docs/security.md"; //$NON-NLS-1$
    private static final String STDIO = "docs/stdio.md"; //$NON-NLS-1$
    private static final long MIB = 1024 * 1024;

    /** Each row: the document, the phrase, the values that fill its {@code %s}. */
    private static Object[][] rows() throws ReflectiveOperationException
    {
        long attachWaitMs = (Long)DocumentedNumbers.constant("com.ditrix.edt.mcp.server.ipc.StdioBootstrap", "ATTACH_WAIT_MS"); //$NON-NLS-1$ //$NON-NLS-2$
        int longestNumber = WireIds.LONGEST_READABLE_NUMBER;
        long drainBytes = (Long)DocumentedNumbers.constant(HttpTransport.class.getName(), "DRAIN_MAX_BYTES"); //$NON-NLS-1$
        long drainMillis = (Long)DocumentedNumbers.constant(HttpTransport.class.getName(), "DRAIN_MAX_MILLIS"); //$NON-NLS-1$
        long clientStallMs = (Long)DocumentedNumbers.constant(StdioBootstrap.class.getName(), "CLIENT_STALL_MS"); //$NON-NLS-1$
        return new Object[][] {
            { CLIENTS, "Confirmation wait** — %s s by default", PreferenceConstants.DEFAULT_DESTRUCTIVE_CONSENT_WAIT_SECONDS }, //$NON-NLS-1$
            { CLIENTS, "one of more than %s characters", longestNumber }, //$NON-NLS-1$
            { CLIENTS, "is refused as an invalid request too (`%s`, `%s`)", McpConstants.ERROR_INVALID_REQUEST, //$NON-NLS-1$
                McpConstants.REFUSAL_DUPLICATE_ID },
            { CLIENTS, "as long as it follows within %s s, fewer than %s such cancellations are pending and its id is at most %s characters long", //$NON-NLS-1$
                TimeUnit.MILLISECONDS.toSeconds(CancellationSlots.MARK_TTL_MS), CancellationSlots.MARK_LIMIT,
                WireIds.MAX_MARK_ID_CHARS },
            { CLIENTS, "the first call on a cold connection waits up to %s s", TimeUnit.MILLISECONDS.toSeconds(attachWaitMs) }, //$NON-NLS-1$
            { CLIENTS, "EDT runs at most %s tool calls at once over HTTP", McpServer.EXECUTION_SLOTS }, //$NON-NLS-1$
            { CLIENTS, "Up to %s more wait for a slot", McpServer.TOOL_QUEUE_LIMIT }, //$NON-NLS-1$
            { CLIENTS, "A call that gets no slot within %s s, or finds %s calls already waiting", //$NON-NLS-1$
                TimeUnit.MILLISECONDS.toSeconds(McpServer.TOOL_QUEUE_WAIT_MS), McpServer.TOOL_QUEUE_LIMIT },
            { CLIENTS, "still occupies one of the %s while that job runs", McpServer.EXECUTION_SLOTS }, //$NON-NLS-1$
            { CLIENTS, "have %s slots of their own, with %s more calls waiting for them, so they answer even when all %s are held", //$NON-NLS-1$
                McpServer.CONTROL_SLOTS, McpServer.CONTROL_QUEUE_LIMIT, McpServer.EXECUTION_SLOTS },
            { CLIENTS, "`list_projects` has %s slots of its own, with %s more calls waiting for them", //$NON-NLS-1$
                McpServer.LIST_PROJECTS_SLOTS, McpServer.LIST_PROJECTS_QUEUE_LIMIT },
            { CLIENTS, "an EDT whose %s slots are all busy", McpServer.EXECUTION_SLOTS }, //$NON-NLS-1$
            { CLIENTS, "at most %s tool calls have an answer outstanding", McpServer.DEFERRED_EXCHANGE_LIMIT }, //$NON-NLS-1$
            { CLIENTS, "a delivery thread for each of those %s", McpServer.DEFERRED_EXCHANGE_LIMIT }, //$NON-NLS-1$
            { CLIENTS, "a call still running after %s s gets an error result", //$NON-NLS-1$
                TimeUnit.MILLISECONDS.toSeconds(McpServer.DEFERRED_RESPONSE_DEADLINE_MS) },
            { CLIENTS, "while %s of them wait for a client that does not read", IpcConnection.UNDELIVERED_OUTCOMES }, //$NON-NLS-1$
            { CLIENTS, "the bridge keeps at most %s requests of a client outstanding and refuses one more", //$NON-NLS-1$
                StdioBootstrap.MAX_OUTSTANDING },
            { CLIENTS, "took no frame for %s s", TimeUnit.MILLISECONDS.toSeconds(clientStallMs) }, //$NON-NLS-1$
            { STDIO, "waiting up to %s s for connection setup", TimeUnit.MILLISECONDS.toSeconds(attachWaitMs) }, //$NON-NLS-1$
            { STDIO, "retry the same call in about %s seconds", //$NON-NLS-1$
                DocumentedNumbers.constant("com.ditrix.edt.mcp.server.ipc.StartupCoordinator", "START_RETRY_SECONDS") }, //$NON-NLS-1$ //$NON-NLS-2$
            { STDIO, "does not fit the %s frame limit", McpConstants.FRAME_LIMIT }, //$NON-NLS-1$
            { SECURITY, "A `/mcp` request body larger than %s MiB is refused with `413`", HttpTransport.MAX_BODY_BYTES / MIB }, //$NON-NLS-1$
            { SECURITY, "(up to %s MiB or %s s)", drainBytes / MIB, TimeUnit.MILLISECONDS.toSeconds(drainMillis) }, //$NON-NLS-1$
            { SECURITY, "**%s seconds** by default, %s–%s s", PreferenceConstants.DEFAULT_DESTRUCTIVE_CONSENT_WAIT_SECONDS, //$NON-NLS-1$
                PreferenceConstants.MIN_DESTRUCTIVE_CONSENT_WAIT_SECONDS, PreferenceConstants.MAX_DESTRUCTIVE_CONSENT_WAIT_SECONDS },
        };
    }

    @Test
    public void everyNumberTheDocumentsStateIsTheConstants() throws Exception
    {
        DocumentedNumbers.assertStated(SourceTree.root(), rows());
    }
}
