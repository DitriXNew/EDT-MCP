/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.Locale;

/**
 * The texts for an agent that are built of {@link McpConstants}' words with an argument: the one form of each, for
 * the stdio bridge and the plugin alike. Not in {@code McpConstants}: the bridge's runtime jar does not carry that
 * class (its initializer reads OSGi), and a method of it would have to load it. This class takes only its
 * compile-time constants, which the compiler inlines, and the runtime jar carries it.
 */
public final class AgentTexts
{
    private AgentTexts()
    {
        // Static helpers only
    }

    /**
     * @param seconds the wait
     * @return {@link McpConstants#RETRY_SAME_CALL_IN} of it
     */
    public static String retrySameCallIn(long seconds)
    {
        return String.format(Locale.ROOT, McpConstants.RETRY_SAME_CALL_IN, seconds);
    }

    /**
     * @param seconds the wait before checking whether the uncertain launch produced an EDT
     * @return {@link McpConstants#EDT_STARTUP_UNCERTAIN} of it
     */
    public static String uncertainEdtStartup(long seconds)
    {
        return String.format(Locale.ROOT, McpConstants.EDT_STARTUP_UNCERTAIN, seconds);
    }

    /**
     * @param what what the user is asked to do: a clause without its capital and its final period
     * @return {@link McpConstants#ASK_USER_THEN_RETRY} of it
     */
    public static String askUserThenRetry(String what)
    {
        return String.format(Locale.ROOT, McpConstants.ASK_USER_THEN_RETRY, what);
    }

    /**
     * What a request that was sent and got no answer is told of its outcome, after a sentence that says what happened.
     * A {@code tools/call} is told what its tool may have done and where to look; a request of another method runs
     * no tool, so it is told only that its outcome is unknown - nothing of a tool that writes, and no call for
     * {@link McpConstants#TOOL_GET_MCP_HISTORY} to show.
     *
     * @param toolCall whether the request is a {@code tools/call}
     * @return {@link McpConstants#OUTCOME_UNKNOWN_SEE_HISTORY} or {@link McpConstants#OUTCOME_UNKNOWN_NO_TOOL}
     */
    public static String outcomeUnknown(boolean toolCall)
    {
        return toolCall ? McpConstants.OUTCOME_UNKNOWN_SEE_HISTORY : McpConstants.OUTCOME_UNKNOWN_NO_TOOL;
    }
}
