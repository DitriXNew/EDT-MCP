/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Locale;

import com.google.gson.JsonObject;

/**
 * What a test reads in a tool result, and the three answers a call can get about an operation it did not see
 * through: it did not start, it was stopped before it started, or its outcome is unknown.
 */
public final class ToolAnswers
{
    /** The response deadline of a deferred call, in the seconds a timeout answer names. */
    public static final long DEADLINE_S = McpServer.DEFERRED_RESPONSE_DEADLINE_MS / 1000;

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
        assertTrue(text, text.contains("did not start")); //$NON-NLS-1$
        assertTrue(text, text.contains(ActiveToolCall.NOTHING_RAN));
    }

    /**
     * The server stopped before the call's operation began: it says so, and that retrying is safe.
     *
     * @param text the text of the answer
     */
    public static void assertStoppedBeforeItStarted(String text)
    {
        assertTrue(text, text.contains("stopped before")); //$NON-NLS-1$
        assertTrue(text, text.contains(ActiveToolCall.NOTHING_RAN));
    }

    /**
     * The call's operation had begun when the call ended: its outcome is unknown, and nothing invites a blind retry.
     *
     * @param text the text of the answer
     */
    public static void assertOutcomeUnknown(String text)
    {
        assertTrue(text, text.contains(ActiveToolCall.OUTCOME_UNKNOWN));
        assertFalse("nothing invites a blind retry: " + text, text.toLowerCase(Locale.ROOT).contains("retry")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The server stopped while the call's operation ran: it says so, and that the outcome is unknown.
     *
     * @param text the text of the answer
     */
    public static void assertStoppedWhileItRan(String text)
    {
        assertTrue(text, text.contains("stopped while")); //$NON-NLS-1$
        assertOutcomeUnknown(text);
    }
}
