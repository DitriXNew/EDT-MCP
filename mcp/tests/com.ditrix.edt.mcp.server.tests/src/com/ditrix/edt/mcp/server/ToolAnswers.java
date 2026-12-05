/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.transport.InterruptibleToolExecutor;
import com.google.gson.JsonObject;

/**
 * What a test reads in a tool result, and the three answers a call can get about an operation it did not see
 * through: it did not start, it was stopped before it started, or its outcome is unknown.
 */
public final class ToolAnswers
{
    /** The response deadline of a deferred call, in the seconds a timeout answer names. */
    public static final long DEADLINE_S = TimeUnit.MILLISECONDS.toSeconds(McpServer.DEFERRED_RESPONSE_DEADLINE_MS);

    private ToolAnswers()
    {
        // Utility class
    }

    /**
     * @param result the {@code result} of a {@code tools/call} answer
     * @return the text of its first content item, the text the agent reads
     */
    public static String textOf(JsonObject result)
    {
        return result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The call was refused before its operation began: it says so, and that retrying is safe.
     *
     * @param text the text of the answer
     */
    public static void assertNotStarted(String text)
    {
        String head = McpConstants.EDT_DID_NOT_START;
        assertTrue(text, text.contains(head.substring(0, head.indexOf('%'))));
        assertTrue(text, text.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
    }

    /**
     * The call's operation could not be started: a tool error result, as every other call that did not start is
     * answered, and not a JSON-RPC error.
     *
     * @param response the whole JSON-RPC answer
     */
    public static void assertNotRun(String response)
    {
        JsonObject message = com.google.gson.JsonParser.parseString(response).getAsJsonObject();
        assertFalse("a tool result, not a JSON-RPC error: " + response, message.has("error")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject result = message.getAsJsonObject("result"); //$NON-NLS-1$
        assertTrue(response, result.get("isError").getAsBoolean()); //$NON-NLS-1$
        assertTrue(response, textOf(result).equals(InterruptibleToolExecutor.NOT_RUN));
        assertTrue(response, textOf(result).contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
    }

    /**
     * The server stopped before the call's operation began: EDT did not start it, the stop is why, and retrying is safe.
     *
     * @param text the text of the answer
     */
    public static void assertStoppedBeforeItStarted(String text)
    {
        assertNotStarted(text);
        assertTrue(text, text.contains(": " + McpConstants.SERVER_STOPPED + ". " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
    }

    /**
     * The call's operation had begun when the call ended: its outcome is unknown, and nothing invites a blind retry -
     * {@link AgentTextWordings#invitesARetry}, the rule the proxy's {@code McpTestClient.assertOutcomeUnknown} applies too.
     *
     * @param text the text of the answer
     */
    public static void assertOutcomeUnknown(String text)
    {
        assertTrue(text, text.contains(McpConstants.OUTCOME_UNKNOWN_SEE_HISTORY));
        assertFalse("nothing invites a blind retry: " + text, AgentTextWordings.invitesARetry(text)); //$NON-NLS-1$
    }

    /**
     * The server stopped while the call's operation ran: it says so, and that the outcome is unknown.
     *
     * @param text the text of the answer
     */
    public static void assertStoppedWhileItRan(String text)
    {
        assertTrue(text, text.contains(McpConstants.SERVER_STOPPED + " while"));
        assertOutcomeUnknown(text);
    }
}
